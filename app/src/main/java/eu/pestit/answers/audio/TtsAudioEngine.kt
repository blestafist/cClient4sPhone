package eu.pestit.answers.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

data class TtsLanguageOption(
    val tag: String,
    val displayName: String
)

interface SpeechAudioEngine {
    fun initialize()
    suspend fun availableLanguages(): List<TtsLanguageOption>
    suspend fun synthesizeToRawPcm(text: String, languageTag: String): WavPcmData
    suspend fun playPcm(
        rawPcm: WavPcmData,
        speed: Float,
        preferredDevice: AudioDeviceInfo?,
        onAudioFocusLost: (transientLoss: Boolean) -> Unit,
        onProgress: (elapsedMs: Long, totalMs: Long) -> Unit
    )
    fun pause()
    fun resume(preferredDevice: AudioDeviceInfo?)
    fun stopPlayback()
    fun updatePreferredDevice(preferredDevice: AudioDeviceInfo?)
    fun shutdown()
}

class TtsAudioEngine(private val context: Context) : SpeechAudioEngine {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val initMutex = Mutex()
    private val synthMutex = Mutex()
    private val playbackMutex = Mutex()

    private val ttsRef = AtomicReference<TextToSpeech?>(null)
    private var readyDeferred = CompletableDeferred<Boolean>()
    private val pendingUtterances = ConcurrentHashMap<String, CompletableDeferred<Unit>>()

    private class PlaybackSession(
        val track: AudioTrack,
        val stopped: AtomicBoolean = AtomicBoolean(false),
        val paused: AtomicBoolean = AtomicBoolean(false)
    )

    private val activeSession = AtomicReference<PlaybackSession?>(null)

    private val progressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) = Unit

        override fun onDone(utteranceId: String?) {
            utteranceId ?: return
            pendingUtterances.remove(utteranceId)?.complete(Unit)
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            utteranceId ?: return
            pendingUtterances.remove(utteranceId)
                ?.completeExceptionally(IllegalStateException("TTS synthesis failed"))
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            utteranceId ?: return
            pendingUtterances.remove(utteranceId)
                ?.completeExceptionally(IllegalStateException("TTS synthesis error code=$errorCode"))
        }

        override fun onStop(utteranceId: String?, interrupted: Boolean) {
            utteranceId ?: return
            pendingUtterances.remove(utteranceId)?.cancel(
                CancellationException("TTS synthesis stopped (interrupted=$interrupted)")
            )
        }
    }

    override fun initialize() {
        if (ttsRef.get() != null) return
        val deferred = CompletableDeferred<Boolean>()
        readyDeferred = deferred
        lateinit var created: TextToSpeech
        created = TextToSpeech(context.applicationContext) { status ->
            val ok = status == TextToSpeech.SUCCESS
            if (ok) {
                created.setSpeechRate(1.0f)
                created.setPitch(1.0f)
                created.setOnUtteranceProgressListener(progressListener)
                ttsRef.set(created)
            } else {
                runCatching { created.shutdown() }
            }
            if (!deferred.isCompleted) {
                deferred.complete(ok)
            }
        }
    }

    private suspend fun ensureInitialized(): TextToSpeech {
        initMutex.withLock {
            if (ttsRef.get() == null) {
                if (readyDeferred.isCompleted && !readyDeferred.await()) {
                    // Previous init failed — retry once
                    initialize()
                } else if (!readyDeferred.isCompleted) {
                    initialize()
                }
            }
        }
        val ok = readyDeferred.await()
        return ttsRef.get()?.takeIf { ok }
            ?: error("Android TTS engine failed to initialize")
    }

    override suspend fun availableLanguages(): List<TtsLanguageOption> = withContext(Dispatchers.IO) {
        val engine = runCatching { ensureInitialized() }.getOrNull() ?: return@withContext emptyList()
        val locales = runCatching { engine.availableLanguages }.getOrNull() ?: return@withContext emptyList()
        val defaultLang = Locale.getDefault().language
        locales
            .map { locale ->
                TtsLanguageOption(
                    tag = locale.toLanguageTag(),
                    displayName = "${locale.displayLanguage}${if (locale.displayCountry.isNotBlank()) " (${locale.displayCountry})" else ""}"
                )
            }
            .distinctBy { it.tag }
            .sortedWith(
                compareByDescending<TtsLanguageOption> {
                    it.tag.startsWith(defaultLang, ignoreCase = true)
                }.thenBy { it.displayName }
            )
    }

    private fun applyLanguage(engine: TextToSpeech, languageTag: String) {
        val requested = if (languageTag.isBlank()) {
            Locale.getDefault()
        } else {
            Locale.forLanguageTag(languageTag)
        }
        val status = engine.setLanguage(requested)
        if (status == TextToSpeech.LANG_MISSING_DATA || status == TextToSpeech.LANG_NOT_SUPPORTED) {
            engine.setLanguage(Locale.US)
        }
    }

    override suspend fun synthesizeToRawPcm(
        text: String,
        languageTag: String
    ): WavPcmData = synthMutex.withLock {
        withContext(Dispatchers.IO) {
            val engine = ensureInitialized()
            applyLanguage(engine, languageTag)

            val outFile = File(context.cacheDir, "tts_${UUID.randomUUID()}.wav")
            val utteranceId = UUID.randomUUID().toString()
            val completion = CompletableDeferred<Unit>()
            pendingUtterances[utteranceId] = completion

            try {
                val result = engine.synthesizeToFile(text, Bundle(), outFile, utteranceId)
                if (result != TextToSpeech.SUCCESS) {
                    pendingUtterances.remove(utteranceId)
                    error("synthesizeToFile returned $result")
                }
                completion.await()
                WavFile.read(outFile)
            } catch (ce: CancellationException) {
                pendingUtterances.remove(utteranceId)
                runCatching { engine.stop() }
                throw ce
            } finally {
                pendingUtterances.remove(utteranceId)
                runCatching { outFile.delete() }
            }
        }
    }

    override suspend fun playPcm(
        rawPcm: WavPcmData,
        speed: Float,
        preferredDevice: AudioDeviceInfo?,
        onAudioFocusLost: (transientLoss: Boolean) -> Unit,
        onProgress: (elapsedMs: Long, totalMs: Long) -> Unit
    ) = playbackMutex.withLock {
        withContext(Dispatchers.IO) {
            val stretchedSamples = SonicTimeStretcher.timeStretch(
                inputSamples = rawPcm.samples,
                sampleRate = rawPcm.sampleRate,
                numChannels = rawPcm.numChannels,
                speed = speed
            )

            val channelMask = if (rawPcm.numChannels == 1) {
                AudioFormat.CHANNEL_OUT_MONO
            } else {
                AudioFormat.CHANNEL_OUT_STEREO
            }

            val minBufBytes = AudioTrack.getMinBufferSize(
                rawPcm.sampleRate,
                channelMask,
                AudioFormat.ENCODING_PCM_16BIT
            )
            if (minBufBytes <= 0) {
                error("Invalid AudioTrack minBufferSize: $minBufBytes")
            }

            val audioAttributes = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()

            val audioFormat = AudioFormat.Builder()
                .setSampleRate(rawPcm.sampleRate)
                .setChannelMask(channelMask)
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .build()

            val focusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
                when (focusChange) {
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> onAudioFocusLost(true)
                    AudioManager.AUDIOFOCUS_LOSS -> onAudioFocusLost(false)
                }
            }

            val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(audioAttributes)
                .setOnAudioFocusChangeListener(focusListener)
                .setAcceptsDelayedFocusGain(false)
                .build()

            val focusResult = audioManager.requestAudioFocus(focusRequest)
            if (focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                onAudioFocusLost(true)
                return@withContext
            }

            val track = AudioTrack.Builder()
                .setAudioAttributes(audioAttributes)
                .setAudioFormat(audioFormat)
                .setBufferSizeInBytes(minBufBytes.coerceAtLeast(4096) * 2)
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()

            if (track.state != AudioTrack.STATE_INITIALIZED) {
                track.release()
                audioManager.abandonAudioFocusRequest(focusRequest)
                error("AudioTrack failed to initialize (state=${track.state})")
            }

            val session = PlaybackSession(track = track)
            activeSession.set(session)
            if (preferredDevice != null) {
                track.setPreferredDevice(preferredDevice)
            }

            val totalFrames = stretchedSamples.size / rawPcm.numChannels
            val totalMs = (totalFrames * 1000L) / rawPcm.sampleRate.coerceAtLeast(1)
            val chunkShorts = 1024 * rawPcm.numChannels
            var offset = 0
            var lastProgressEmitMs = 0L

            try {
                track.play()
                while (isActive && !session.stopped.get() && offset < stretchedSamples.size) {
                    if (session.paused.get()) {
                        if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                            track.pause()
                        }
                        delay(60)
                        continue
                    } else if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                        track.play()
                    }

                    val toWrite = minOf(chunkShorts, stretchedSamples.size - offset)
                    val written = track.write(stretchedSamples, offset, toWrite)
                    if (written < 0) {
                        error("AudioTrack write failed: $written")
                    }
                    offset += written

                    val now = System.currentTimeMillis()
                    if (now - lastProgressEmitMs >= 250L || offset >= stretchedSamples.size) {
                        lastProgressEmitMs = now
                        val playedFrames = offset / rawPcm.numChannels
                        val elapsedMs = (playedFrames * 1000L) / rawPcm.sampleRate.coerceAtLeast(1)
                        onProgress(elapsedMs, totalMs)
                    }
                }

                // Wait accurately for hardware buffer drain via playbackHeadPosition
                if (!session.stopped.get() && isActive) {
                    val drainDeadline = System.currentTimeMillis() + 2000L
                    while (isActive && !session.stopped.get() &&
                        System.currentTimeMillis() < drainDeadline
                    ) {
                        if (session.paused.get()) {
                            delay(60)
                            continue
                        }
                        val headFrames = track.playbackHeadPosition.toLong() and 0xFFFF_FFFFL
                        if (headFrames >= totalFrames) {
                            break
                        }
                        delay(25)
                    }
                    onProgress(totalMs, totalMs)
                }
            } finally {
                activeSession.compareAndSet(session, null)
                runCatching {
                    track.pause()
                    track.flush()
                    track.release()
                }
                audioManager.abandonAudioFocusRequest(focusRequest)
            }
        }
    }

    override fun pause() {
        val session = activeSession.get() ?: return
        session.paused.set(true)
        runCatching { session.track.pause() }
    }

    override fun resume(preferredDevice: AudioDeviceInfo?) {
        val session = activeSession.get() ?: return
        if (preferredDevice != null) {
            runCatching { session.track.setPreferredDevice(preferredDevice) }
        }
        session.paused.set(false)
        runCatching { session.track.play() }
    }

    override fun stopPlayback() {
        val session = activeSession.get() ?: return
        session.stopped.set(true)
        session.paused.set(false)
        runCatching {
            session.track.pause()
            session.track.flush()
        }
    }

    override fun updatePreferredDevice(preferredDevice: AudioDeviceInfo?) {
        val session = activeSession.get() ?: return
        runCatching { session.track.setPreferredDevice(preferredDevice) }
    }

    override fun shutdown() {
        stopPlayback()
        pendingUtterances.values.forEach { it.cancel() }
        pendingUtterances.clear()
        ttsRef.getAndSet(null)?.let { engine ->
            runCatching { engine.shutdown() }
        }
    }
}
