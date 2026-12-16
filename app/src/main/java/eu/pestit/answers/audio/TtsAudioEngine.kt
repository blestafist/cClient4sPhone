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
import kotlinx.coroutines.isActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class TtsLanguageOption(
    val tag: String,
    val displayName: String
)

class TtsAudioEngine(private val context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val readyDeferred = CompletableDeferred<Boolean>()
    private var tts: TextToSpeech? = null

    @Volatile
    private var activeTrack: AudioTrack? = null

    @Volatile
    private var paused = false

    @Volatile
    private var stopped = false

    fun initialize() {
        if (tts != null) return
        tts = TextToSpeech(context.applicationContext) { status ->
            val ok = status == TextToSpeech.SUCCESS
            if (ok) {
                tts?.setSpeechRate(1.0f)
                tts?.setPitch(1.0f)
            }
            if (!readyDeferred.isCompleted) {
                readyDeferred.complete(ok)
            }
        }
    }

    suspend fun awaitReady(): Boolean = readyDeferred.await()

    suspend fun availableLanguages(): List<TtsLanguageOption> {
        if (!awaitReady()) return emptyList()
        val locales = tts?.availableLanguages ?: emptySet()
        return locales
            .map { locale ->
                TtsLanguageOption(
                    tag = locale.toLanguageTag(),
                    displayName = "${locale.displayLanguage}${if (locale.displayCountry.isNotBlank()) " (${locale.displayCountry})" else ""}"
                )
            }
            .distinctBy { it.tag }
            .sortedBy { it.displayName }
    }

    fun applyLanguage(languageTag: String) {
        val engine = tts ?: return
        val locale = if (languageTag.isBlank()) {
            Locale.getDefault()
        } else {
            Locale.forLanguageTag(languageTag)
        }
        engine.language = locale
    }

    suspend fun synthesizeToRawPcm(
        text: String,
        languageTag: String
    ): WavPcmData = withContext(Dispatchers.IO) {
        val ready = awaitReady()
        val engine = tts ?: error("TTS engine not initialized")
        if (!ready) error("Android TTS engine failed to initialize")

        applyLanguage(languageTag)

        val outFile = File(context.cacheDir, "tts_${UUID.randomUUID()}.wav")
        try {
            val utteranceId = UUID.randomUUID().toString()
            suspendCancellableCoroutine { cont ->
                engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(id: String?) = Unit

                    override fun onDone(id: String?) {
                        if (id == utteranceId && cont.isActive) {
                            cont.resume(Unit)
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(id: String?) {
                        if (id == utteranceId && cont.isActive) {
                            cont.resumeWithException(IllegalStateException("TTS synthesis failed"))
                        }
                    }

                    override fun onError(id: String?, errorCode: Int) {
                        if (id == utteranceId && cont.isActive) {
                            cont.resumeWithException(
                                IllegalStateException("TTS synthesis error code=$errorCode")
                            )
                        }
                    }
                })

                val params = Bundle()
                val result = engine.synthesizeToFile(text, params, outFile, utteranceId)
                if (result != TextToSpeech.SUCCESS && cont.isActive) {
                    cont.resumeWithException(IllegalStateException("synthesizeToFile returned $result"))
                }

                cont.invokeOnCancellation {
                    engine.stop()
                }
            }

            WavFile.read(outFile)
        } finally {
            runCatching { outFile.delete() }
        }
    }

    suspend fun playPcm(
        rawPcm: WavPcmData,
        speed: Float,
        preferredDevice: AudioDeviceInfo?,
        onProgress: (elapsedMs: Long, totalMs: Long) -> Unit
    ) = withContext(Dispatchers.IO) {
        stopped = false
        paused = false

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
        ).coerceAtLeast(4096)

        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

        val audioFormat = AudioFormat.Builder()
            .setSampleRate(rawPcm.sampleRate)
            .setChannelMask(channelMask)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .build()

        val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
            .setAudioAttributes(audioAttributes)
            .setAcceptsDelayedFocusGain(false)
            .build()

        val focusResult = audioManager.requestAudioFocus(focusRequest)
        if (focusResult != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            error("Audio focus denied")
        }

        val track = AudioTrack.Builder()
            .setAudioAttributes(audioAttributes)
            .setAudioFormat(audioFormat)
            .setBufferSizeInBytes(minBufBytes * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        activeTrack = track
        if (preferredDevice != null) {
            track.setPreferredDevice(preferredDevice)
        }

        val totalFrames = stretchedSamples.size / rawPcm.numChannels
        val totalMs = (totalFrames * 1000L) / rawPcm.sampleRate.coerceAtLeast(1)
        val chunkShorts = 1024 * rawPcm.numChannels
        var offset = 0

        try {
            track.play()
            while (isActive && !stopped && offset < stretchedSamples.size) {
                if (paused) {
                    if (track.playState == AudioTrack.PLAYSTATE_PLAYING) {
                        track.pause()
                    }
                    Thread.sleep(60)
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
                val playedFrames = offset / rawPcm.numChannels
                val elapsedMs = (playedFrames * 1000L) / rawPcm.sampleRate.coerceAtLeast(1)
                onProgress(elapsedMs, totalMs)
            }

            if (!stopped && isActive) {
                // Allow hardware buffer to drain cleanly
                val remainingDrainMs = ((minBufBytes / (2L * rawPcm.numChannels)) * 1000L) /
                    rawPcm.sampleRate.coerceAtLeast(1)
                Thread.sleep(remainingDrainMs.coerceIn(40L, 250L))
                onProgress(totalMs, totalMs)
            }
        } catch (ce: CancellationException) {
            throw ce
        } finally {
            activeTrack = null
            runCatching {
                track.pause()
                track.flush()
                track.release()
            }
            audioManager.abandonAudioFocusRequest(focusRequest)
        }
    }

    fun pause() {
        paused = true
        runCatching { activeTrack?.pause() }
    }

    fun resume(preferredDevice: AudioDeviceInfo?) {
        if (preferredDevice != null) {
            runCatching { activeTrack?.setPreferredDevice(preferredDevice) }
        }
        paused = false
        runCatching { activeTrack?.play() }
    }

    fun stopPlayback() {
        stopped = true
        paused = false
        runCatching {
            activeTrack?.pause()
            activeTrack?.flush()
        }
    }

    fun updatePreferredDevice(preferredDevice: AudioDeviceInfo?) {
        runCatching { activeTrack?.setPreferredDevice(preferredDevice) }
    }

    fun shutdown() {
        stopPlayback()
        runCatching { tts?.shutdown() }
        tts = null
    }
}
