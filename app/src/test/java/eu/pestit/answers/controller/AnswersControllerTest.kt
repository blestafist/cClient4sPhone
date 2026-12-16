package eu.pestit.answers.controller

import android.media.AudioDeviceInfo
import eu.pestit.answers.audio.HeadphoneState
import eu.pestit.answers.audio.HeadphoneTracker
import eu.pestit.answers.audio.SpeechAudioEngine
import eu.pestit.answers.audio.TtsLanguageOption
import eu.pestit.answers.audio.WavPcmData
import eu.pestit.answers.data.model.AnswerItem
import eu.pestit.answers.data.model.AnswersResponse
import eu.pestit.answers.data.model.TestInfoResponse
import eu.pestit.answers.data.network.AnswersApi
import eu.pestit.answers.data.network.FetchAnswersResult
import eu.pestit.answers.data.network.FetchInfoResult
import eu.pestit.answers.data.settings.AppSettings
import eu.pestit.answers.data.settings.MultiUserMode
import eu.pestit.answers.data.settings.SettingsStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AnswersControllerTest {

    private class FakeSettingsStore(initial: AppSettings = AppSettings()) : SettingsStore {
        private val state = MutableStateFlow(initial)
        override val settings = state
        override suspend fun updateBaseUrl(url: String) { state.value = state.value.copy(baseUrl = url) }
        override suspend fun updateGroupNumber(group: Int) { state.value = state.value.copy(groupNumber = group) }
        override suspend fun updateUserNumber(user: Int) { state.value = state.value.copy(userNumber = user) }
        override suspend fun updateMultiUserMode(mode: MultiUserMode) { state.value = state.value.copy(multiUserMode = mode) }
        override suspend fun updatePlaybackSpeed(speed: Float) { state.value = state.value.copy(playbackSpeed = speed) }
        override suspend fun updateAutoSpeak(enabled: Boolean) { state.value = state.value.copy(autoSpeakNewAnswers = enabled) }
        override suspend fun updateHeadphonesOnly(enabled: Boolean) { state.value = state.value.copy(headphonesOnly = enabled) }
        override suspend fun updatePollIntervalMs(intervalMs: Long) { state.value = state.value.copy(pollIntervalMs = intervalMs) }
        override suspend fun updatePollingEnabled(enabled: Boolean) { state.value = state.value.copy(pollingEnabled = enabled) }
        override suspend fun updateTtsLanguageTag(tag: String) { state.value = state.value.copy(ttsLanguageTag = tag) }
    }

    private class FakeHeadphoneTracker(
        initialConnected: Boolean = true,
        private val onNoisy: () -> Unit
    ) : HeadphoneTracker {
        private val _state = MutableStateFlow(
            HeadphoneState(
                isConnected = initialConnected,
                deviceName = if (initialConnected) "OnePlus Buds" else null,
                transportLabel = if (initialConnected) "BLE Audio" else "Phone speaker only"
            )
        )
        override val state: StateFlow<HeadphoneState> = _state.asStateFlow()
        override fun start() = Unit
        override fun stop() = Unit

        fun disconnect() {
            _state.value = HeadphoneState(isConnected = false, transportLabel = "Phone speaker only")
            onNoisy()
        }

        fun reconnect() {
            _state.value = HeadphoneState(isConnected = true, deviceName = "OnePlus Buds", transportLabel = "BLE Audio")
        }
    }

    private class FakeSpeechAudioEngine : SpeechAudioEngine {
        val spokenTexts = mutableListOf<String>()
        var playGate: CompletableDeferred<Unit>? = null

        override fun initialize() = Unit
        override suspend fun availableLanguages(): List<TtsLanguageOption> = emptyList()
        override suspend fun synthesizeToRawPcm(text: String, languageTag: String): WavPcmData {
            return WavPcmData(22050, 1, ShortArray(2205))
        }

        override suspend fun playPcm(
            rawPcm: WavPcmData,
            speed: Float,
            preferredDevice: AudioDeviceInfo?,
            onAudioFocusLost: (transientLoss: Boolean) -> Unit,
            onProgress: (elapsedMs: Long, totalMs: Long) -> Unit
        ) {
            spokenTexts += "$speed"
            onProgress(50, 100)
            playGate?.await()
            onProgress(100, 100)
        }

        override fun pause() = Unit
        override fun resume(preferredDevice: AudioDeviceInfo?) = Unit
        override fun stopPlayback() = Unit
        override fun updatePreferredDevice(preferredDevice: AudioDeviceInfo?) = Unit
        override fun shutdown() = Unit
    }

    private class FakeAnswersApi : AnswersApi {
        var infoHandler: suspend (String) -> FetchInfoResult = {
            FetchInfoResult.Success(
                TestInfoResponse(testId = "t1", title = "Midterm", multiUser = true)
            )
        }
        var answersHandler: suspend (String, String?) -> FetchAnswersResult = { _, _ ->
            FetchAnswersResult.Success(
                AnswersResponse(testId = "t1", group = "v1", user = "u1", answers = emptyList()),
                etag = "\"1\""
            )
        }

        override suspend fun fetchInfo(infoUrl: String): FetchInfoResult = infoHandler(infoUrl)
        override suspend fun fetchAnswers(answersUrl: String, ifNoneMatch: String?): FetchAnswersResult =
            answersHandler(answersUrl, ifNoneMatch)
    }

    @Test
    fun `filters answers strictly and routes according to group and user`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeSettingsStore(
            AppSettings(groupNumber = 2, userNumber = 3, pollingEnabled = false)
        )
        val api = FakeAnswersApi().apply {
            answersHandler = { url, _ ->
                assertTrue(url.endsWith("/v2/u3"))
                FetchAnswersResult.Success(
                    AnswersResponse(
                        testId = "t1",
                        group = "v2",
                        user = "u3",
                        answers = listOf(
                            AnswerItem(id = "q1", seq = 1, questionNumber = 1, answerText = "Mine", group = "v2", user = "u3"),
                            AnswerItem(id = "q2", seq = 2, questionNumber = 2, answerText = "Not mine", group = "v2", user = "u1")
                        )
                    ),
                    etag = "\"e1\""
                )
            }
        }
        val controller = AnswersController(
            settingsRepository = store,
            apiClient = api,
            ttsEngine = FakeSpeechAudioEngine(),
            headphoneTrackerFactory = { FakeHeadphoneTracker(true, it) },
            mainDispatcher = dispatcher
        )

        controller.start()
        advanceUntilIdle()
        controller.refreshNow()
        advanceUntilIdle()

        val state = controller.uiState.value
        assertEquals("https://answers.pestit.eu/v2/u3", state.resolvedEndpointUrl)
        assertEquals(listOf("q1"), state.answers.map { it.id })
        controller.shutdown()
    }

    @Test
    fun `headphone disconnect pauses and reconnect resumes without deadlock`() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = FakeSettingsStore(AppSettings(pollingEnabled = false, headphonesOnly = true))
        val gate = CompletableDeferred<Unit>()
        val engine = FakeSpeechAudioEngine().apply { playGate = gate }
        lateinit var tracker: FakeHeadphoneTracker

        val controller = AnswersController(
            settingsRepository = store,
            apiClient = FakeAnswersApi(),
            ttsEngine = engine,
            headphoneTrackerFactory = {
                tracker = FakeHeadphoneTracker(initialConnected = true, onNoisy = it)
                tracker
            },
            mainDispatcher = dispatcher
        )

        controller.start()
        advanceUntilIdle()

        val item = AnswerItem(id = "q1", seq = 1, questionNumber = 1, answerText = "Answer A")
        controller.speakSingle(item)
        // Run until playPcm blocks on gate
        dispatcher.scheduler.runCurrent()
        assertEquals(PlaybackStatus.PLAYING, controller.uiState.value.playbackState.status)

        // Disconnect headphones -> should block and re-queue item
        tracker.disconnect()
        dispatcher.scheduler.runCurrent()
        assertEquals(PlaybackStatus.BLOCKED_NO_HEADPHONES, controller.uiState.value.playbackState.status)

        // Release gate and reconnect headphones -> should resume and finish cleanly!
        gate.complete(Unit)
        tracker.reconnect()
        advanceUntilIdle()
        assertEquals(PlaybackStatus.IDLE, controller.uiState.value.playbackState.status)
        assertEquals(2, engine.spokenTexts.size)
        assertEquals("0.6", engine.spokenTexts[0])
        controller.shutdown()
    }
}
