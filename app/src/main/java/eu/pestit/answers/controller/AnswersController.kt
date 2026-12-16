package eu.pestit.answers.controller

import android.content.Context
import android.util.LruCache
import eu.pestit.answers.audio.HeadphoneMonitor
import eu.pestit.answers.audio.HeadphoneState
import eu.pestit.answers.audio.TtsAudioEngine
import eu.pestit.answers.audio.TtsLanguageOption
import eu.pestit.answers.audio.WavPcmData
import eu.pestit.answers.data.model.AnswerItem
import eu.pestit.answers.data.model.TestInfoResponse
import eu.pestit.answers.data.network.AnswerFilter
import eu.pestit.answers.data.network.AnswersApiClient
import eu.pestit.answers.data.network.EndpointResolver
import eu.pestit.answers.data.network.FetchAnswersResult
import eu.pestit.answers.data.network.FetchInfoResult
import eu.pestit.answers.data.settings.AppSettings
import eu.pestit.answers.data.settings.MultiUserMode
import eu.pestit.answers.data.settings.SettingsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class SyncStatusKind {
    IDLE,
    SYNCING,
    LIVE,
    ERROR
}

data class SyncStatus(
    val kind: SyncStatusKind = SyncStatusKind.IDLE,
    val message: String = "Waiting to sync"
)

enum class PlaybackStatus {
    IDLE,
    SYNTHESIZING,
    PLAYING,
    PAUSED,
    BLOCKED_NO_HEADPHONES,
    ERROR
}

data class PlaybackUiState(
    val status: PlaybackStatus = PlaybackStatus.IDLE,
    val activeAnswer: AnswerItem? = null,
    val queueSize: Int = 0,
    val elapsedMs: Long = 0L,
    val durationMs: Long = 0L,
    val errorMessage: String? = null
)

data class ClientUiState(
    val settings: AppSettings = AppSettings(),
    val testInfo: TestInfoResponse? = null,
    val resolvedEndpointUrl: String = "${AppSettings.DEFAULT_BASE_URL}/v1",
    val resolvedGroupSlug: String = "v1",
    val resolvedUserSlug: String? = null,
    val answers: List<AnswerItem> = emptyList(),
    val syncStatus: SyncStatus = SyncStatus(),
    val lastSyncAtMs: Long? = null,
    val headphoneState: HeadphoneState = HeadphoneState(),
    val playbackState: PlaybackUiState = PlaybackUiState(),
    val availableLanguages: List<TtsLanguageOption> = emptyList()
)

class AnswersController(context: Context) {

    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val settingsRepository = SettingsRepository(appContext)
    private val apiClient = AnswersApiClient()
    private val ttsEngine = TtsAudioEngine(appContext)
    private val headphoneMonitor = HeadphoneMonitor(appContext) {
        onHeadphonesDisconnected()
    }

    private val pcmCache = LruCache<String, WavPcmData>(10)
    private val speakQueue = ArrayDeque<AnswerItem>()
    private val seenAnswerSignatures = HashMap<String, String>()
    private var initialSnapshotCompleted = false
    private var lastPlayedAnswer: AnswerItem? = null

    private var currentEtag: String? = null
    private var lastRouteKey: String = ""

    private var pollJob: Job? = null
    private var playbackJob: Job? = null

    private val _uiState = MutableStateFlow(ClientUiState())
    val uiState: StateFlow<ClientUiState> = _uiState.asStateFlow()

    private var started = false

    fun start() {
        if (started) return
        started = true

        ttsEngine.initialize()
        headphoneMonitor.start()

        scope.launch {
            headphoneMonitor.state.collect { hp ->
                _uiState.update { it.copy(headphoneState = hp) }
                if (hp.isConnected) {
                    ttsEngine.updatePreferredDevice(hp.preferredDevice)
                    if (_uiState.value.playbackState.status == PlaybackStatus.BLOCKED_NO_HEADPHONES) {
                        _uiState.update {
                            it.copy(
                                playbackState = it.playbackState.copy(
                                    status = PlaybackStatus.IDLE,
                                    errorMessage = null
                                )
                            )
                        }
                        if (speakQueue.isNotEmpty() && playbackJob?.isActive != true) {
                            launchPlaybackLoop()
                        }
                    }
                }
            }
        }

        scope.launch {
            val langs = runCatching { ttsEngine.availableLanguages() }.getOrDefault(emptyList())
            _uiState.update { it.copy(availableLanguages = langs) }
        }

        scope.launch {
            settingsRepository.settings
                .distinctUntilChanged()
                .collect { newSettings ->
                    applyNewSettings(newSettings)
                }
        }
    }

    private fun applyNewSettings(newSettings: AppSettings) {
        val info = _uiState.value.testInfo
        val isMulti = EndpointResolver.resolveMultiUser(newSettings.multiUserMode, info)
        val groupSlug = EndpointResolver.groupSlug(newSettings.groupNumber)
        val userSlug = if (isMulti) EndpointResolver.userSlug(newSettings.userNumber) else null
        val endpoint = EndpointResolver.answersUrl(
            baseUrl = newSettings.baseUrl,
            groupNumber = newSettings.groupNumber,
            userNumber = newSettings.userNumber,
            isMultiUser = isMulti
        )
        val routeKey = "${EndpointResolver.normalizeBaseUrl(newSettings.baseUrl)}|$groupSlug|${userSlug ?: "-"}"
        val routeChanged = routeKey != lastRouteKey
        lastRouteKey = routeKey

        _uiState.update { current ->
            current.copy(
                settings = newSettings,
                resolvedEndpointUrl = endpoint,
                resolvedGroupSlug = groupSlug,
                resolvedUserSlug = userSlug,
                answers = if (routeChanged) emptyList() else current.answers
            )
        }

        if (routeChanged) {
            currentEtag = null
            seenAnswerSignatures.clear()
            initialSnapshotCompleted = false
            stopPlayback()
            scope.launch {
                refreshInfoAndAnswers()
            }
        }

        restartPollingIfNeeded()
    }

    private fun restartPollingIfNeeded() {
        pollJob?.cancel()
        if (!_uiState.value.settings.pollingEnabled) {
            _uiState.update {
                it.copy(syncStatus = SyncStatus(SyncStatusKind.IDLE, "Auto-sync paused"))
            }
            return
        }

        pollJob = scope.launch {
            // Ensure /info is fetched once if we don't have it yet
            if (_uiState.value.testInfo == null) {
                fetchInfoInternal()
            }
            while (isActive) {
                fetchAnswersInternal()
                val interval = _uiState.value.settings.pollIntervalMs.coerceIn(500L, 30_000L)
                delay(interval)
            }
        }
    }

    fun refreshNow() {
        scope.launch {
            refreshInfoAndAnswers()
        }
    }

    private suspend fun refreshInfoAndAnswers() {
        fetchInfoInternal()
        fetchAnswersInternal()
    }

    private suspend fun fetchInfoInternal() {
        val settings = _uiState.value.settings
        val infoUrl = EndpointResolver.infoUrl(settings.baseUrl)
        when (val result = apiClient.fetchInfo(infoUrl)) {
            is FetchInfoResult.Success -> {
                val info = result.info
                val isMulti = EndpointResolver.resolveMultiUser(settings.multiUserMode, info)
                val groupSlug = EndpointResolver.groupSlug(settings.groupNumber)
                val userSlug = if (isMulti) EndpointResolver.userSlug(settings.userNumber) else null
                val endpoint = EndpointResolver.answersUrl(
                    baseUrl = settings.baseUrl,
                    groupNumber = settings.groupNumber,
                    userNumber = settings.userNumber,
                    isMultiUser = isMulti
                )
                val newRouteKey = "${EndpointResolver.normalizeBaseUrl(settings.baseUrl)}|$groupSlug|${userSlug ?: "-"}"
                val routeChanged = newRouteKey != lastRouteKey
                lastRouteKey = newRouteKey
                if (routeChanged) {
                    currentEtag = null
                    seenAnswerSignatures.clear()
                    initialSnapshotCompleted = false
                }
                _uiState.update {
                    it.copy(
                        testInfo = info,
                        resolvedEndpointUrl = endpoint,
                        resolvedGroupSlug = groupSlug,
                        resolvedUserSlug = userSlug,
                        answers = if (routeChanged) emptyList() else it.answers
                    )
                }
            }
            is FetchInfoResult.Error -> {
                // Keep existing testInfo if /info is temporarily unavailable
                _uiState.update {
                    if (it.answers.isEmpty()) {
                        it.copy(
                            syncStatus = SyncStatus(
                                SyncStatusKind.ERROR,
                                "/info: ${result.message}"
                            )
                        )
                    } else {
                        it
                    }
                }
            }
        }
    }

    private suspend fun fetchAnswersInternal() {
        val state = _uiState.value
        val endpoint = state.resolvedEndpointUrl

        _uiState.update {
            if (it.syncStatus.kind == SyncStatusKind.IDLE) {
                it.copy(syncStatus = SyncStatus(SyncStatusKind.SYNCING, "Connecting..."))
            } else {
                it
            }
        }

        when (val result = apiClient.fetchAnswers(endpoint, currentEtag)) {
            is FetchAnswersResult.NotModified -> {
                _uiState.update {
                    it.copy(
                        syncStatus = SyncStatus(SyncStatusKind.LIVE, "Up to date"),
                        lastSyncAtMs = System.currentTimeMillis()
                    )
                }
            }
            is FetchAnswersResult.Success -> {
                currentEtag = result.etag
                val filtered = AnswerFilter.filterAndSort(
                    items = result.data.answers,
                    expectedGroupSlug = state.resolvedGroupSlug,
                    expectedUserSlug = state.resolvedUserSlug
                )
                handleFilteredAnswers(filtered)
                _uiState.update {
                    it.copy(
                        answers = filtered,
                        syncStatus = SyncStatus(
                            SyncStatusKind.LIVE,
                            "${filtered.size} answer(s)"
                        ),
                        lastSyncAtMs = System.currentTimeMillis()
                    )
                }
            }
            is FetchAnswersResult.Error -> {
                _uiState.update {
                    it.copy(
                        syncStatus = SyncStatus(SyncStatusKind.ERROR, result.message)
                    )
                }
            }
        }
    }

    private fun handleFilteredAnswers(filtered: List<AnswerItem>) {
        val autoSpeak = _uiState.value.settings.autoSpeakNewAnswers
        val newlyArrived = mutableListOf<AnswerItem>()

        for (item in filtered) {
            val sig = "${item.seq}:${item.answerText}:${item.ttsText.orEmpty()}:${item.status}"
            val prev = seenAnswerSignatures[item.id]
            if (prev != sig) {
                seenAnswerSignatures[item.id] = sig
                if (initialSnapshotCompleted && item.isFinal) {
                    newlyArrived += item
                }
            }
        }
        initialSnapshotCompleted = true

        if (autoSpeak && newlyArrived.isNotEmpty()) {
            enqueueAnswers(newlyArrived)
        }
    }

    fun speakSingle(item: AnswerItem) {
        stopPlayback()
        enqueueAnswers(listOf(item))
    }

    fun speakAll() {
        val all = _uiState.value.answers
        if (all.isEmpty()) return
        stopPlayback()
        enqueueAnswers(all)
    }

    fun speakLatest() {
        val latest = _uiState.value.answers.lastOrNull() ?: return
        speakSingle(latest)
    }

    fun replayLast() {
        val target = _uiState.value.playbackState.activeAnswer ?: lastPlayedAnswer ?: _uiState.value.answers.lastOrNull()
        if (target != null) {
            speakSingle(target)
        }
    }

    fun togglePlayPause() {
        val status = _uiState.value.playbackState.status
        when (status) {
            PlaybackStatus.PLAYING -> {
                ttsEngine.pause()
                _uiState.update {
                    it.copy(playbackState = it.playbackState.copy(status = PlaybackStatus.PAUSED))
                }
            }
            PlaybackStatus.PAUSED -> {
                val state = _uiState.value
                if (state.settings.headphonesOnly && !state.headphoneState.isConnected) {
                    _uiState.update {
                        it.copy(
                            playbackState = it.playbackState.copy(
                                status = PlaybackStatus.BLOCKED_NO_HEADPHONES,
                                errorMessage = "Connect headphones to resume"
                            )
                        )
                    }
                    return
                }
                ttsEngine.resume(state.headphoneState.preferredDevice)
                _uiState.update {
                    it.copy(playbackState = it.playbackState.copy(status = PlaybackStatus.PLAYING))
                }
            }
            PlaybackStatus.IDLE,
            PlaybackStatus.BLOCKED_NO_HEADPHONES,
            PlaybackStatus.ERROR -> {
                if (speakQueue.isNotEmpty()) {
                    launchPlaybackLoop()
                } else {
                    replayLast()
                }
            }
            PlaybackStatus.SYNTHESIZING -> Unit
        }
    }

    fun skipToNext() {
        ttsEngine.stopPlayback()
        playbackJob?.cancel()
        if (speakQueue.isNotEmpty()) {
            launchPlaybackLoop()
        } else {
            _uiState.update {
                it.copy(playbackState = PlaybackUiState(status = PlaybackStatus.IDLE))
            }
        }
    }

    fun stopPlayback() {
        speakQueue.clear()
        ttsEngine.stopPlayback()
        playbackJob?.cancel()
        playbackJob = null
        _uiState.update {
            it.copy(playbackState = PlaybackUiState(status = PlaybackStatus.IDLE))
        }
    }

    private fun enqueueAnswers(items: List<AnswerItem>) {
        val existingIds = speakQueue.mapTo(HashSet()) { it.id }
        for (item in items) {
            if (item.id !in existingIds) {
                speakQueue.addLast(item)
            }
        }
        _uiState.update {
            it.copy(playbackState = it.playbackState.copy(queueSize = speakQueue.size))
        }
        if (playbackJob?.isActive != true) {
            launchPlaybackLoop()
        }
    }

    private fun launchPlaybackLoop() {
        playbackJob?.cancel()
        playbackJob = scope.launch {
            try {
                while (isActive && speakQueue.isNotEmpty()) {
                    val state = _uiState.value
                    if (state.settings.headphonesOnly && !state.headphoneState.isConnected) {
                        _uiState.update {
                            it.copy(
                                playbackState = it.playbackState.copy(
                                    status = PlaybackStatus.BLOCKED_NO_HEADPHONES,
                                    queueSize = speakQueue.size,
                                    errorMessage = "Headphones disconnected — playback paused"
                                )
                            )
                        }
                        return@launch
                    }

                    val item = speakQueue.removeFirst()
                    lastPlayedAnswer = item
                    val spoken = item.spokenText()
                    val lang = state.settings.ttsLanguageTag
                    val cacheKey = "$lang|$spoken"

                    _uiState.update {
                        it.copy(
                            playbackState = PlaybackUiState(
                                status = PlaybackStatus.SYNTHESIZING,
                                activeAnswer = item,
                                queueSize = speakQueue.size
                            )
                        )
                    }

                    val rawPcm = pcmCache.get(cacheKey) ?: ttsEngine.synthesizeToRawPcm(
                        text = spoken,
                        languageTag = lang
                    ).also { pcmCache.put(cacheKey, it) }

                    // Re-check headphones & speed right before playback starts
                    val latestState = _uiState.value
                    if (latestState.settings.headphonesOnly && !latestState.headphoneState.isConnected) {
                        speakQueue.addFirst(item)
                        _uiState.update {
                            it.copy(
                                playbackState = PlaybackUiState(
                                    status = PlaybackStatus.BLOCKED_NO_HEADPHONES,
                                    activeAnswer = item,
                                    queueSize = speakQueue.size,
                                    errorMessage = "Connect headphones to play audio"
                                )
                            )
                        }
                        return@launch
                    }

                    _uiState.update {
                        it.copy(
                            playbackState = it.playbackState.copy(
                                status = PlaybackStatus.PLAYING,
                                activeAnswer = item,
                                queueSize = speakQueue.size
                            )
                        )
                    }

                    ttsEngine.playPcm(
                        rawPcm = rawPcm,
                        speed = latestState.settings.playbackSpeed,
                        preferredDevice = latestState.headphoneState.preferredDevice
                    ) { elapsedMs, durationMs ->
                        _uiState.update { current ->
                            current.copy(
                                playbackState = current.playbackState.copy(
                                    elapsedMs = elapsedMs,
                                    durationMs = durationMs
                                )
                            )
                        }
                    }
                }

                _uiState.update {
                    it.copy(playbackState = PlaybackUiState(status = PlaybackStatus.IDLE))
                }
            } catch (_: CancellationException) {
                // Expected when skipped or stopped
            } catch (e: Exception) {
                _uiState.update {
                    it.copy(
                        playbackState = it.playbackState.copy(
                            status = PlaybackStatus.ERROR,
                            errorMessage = e.message ?: "Playback error"
                        )
                    )
                }
            }
        }
    }

    private fun onHeadphonesDisconnected() {
        val state = _uiState.value
        if (state.settings.headphonesOnly &&
            (state.playbackState.status == PlaybackStatus.PLAYING ||
                state.playbackState.status == PlaybackStatus.SYNTHESIZING)
        ) {
            ttsEngine.pause()
            _uiState.update {
                it.copy(
                    playbackState = it.playbackState.copy(
                        status = PlaybackStatus.BLOCKED_NO_HEADPHONES,
                        errorMessage = "Headphones disconnected — audio paused"
                    )
                )
            }
        }
    }

    fun updateBaseUrl(url: String) = scope.launch { settingsRepository.updateBaseUrl(url) }
    fun updateGroupNumber(group: Int) = scope.launch { settingsRepository.updateGroupNumber(group) }
    fun updateUserNumber(user: Int) = scope.launch { settingsRepository.updateUserNumber(user) }
    fun updateMultiUserMode(mode: MultiUserMode) = scope.launch { settingsRepository.updateMultiUserMode(mode) }
    fun updatePlaybackSpeed(speed: Float) = scope.launch { settingsRepository.updatePlaybackSpeed(speed) }
    fun updateAutoSpeak(enabled: Boolean) = scope.launch { settingsRepository.updateAutoSpeak(enabled) }
    fun updateHeadphonesOnly(enabled: Boolean) = scope.launch { settingsRepository.updateHeadphonesOnly(enabled) }
    fun updatePollIntervalMs(ms: Long) = scope.launch { settingsRepository.updatePollIntervalMs(ms) }
    fun updatePollingEnabled(enabled: Boolean) = scope.launch { settingsRepository.updatePollingEnabled(enabled) }
    fun updateTtsLanguageTag(tag: String) = scope.launch { settingsRepository.updateTtsLanguageTag(tag) }
}
