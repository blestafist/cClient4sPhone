package eu.pestit.answers.controller

import android.content.Context
import android.util.LruCache
import eu.pestit.answers.audio.HeadphoneMonitor
import eu.pestit.answers.audio.HeadphoneState
import eu.pestit.answers.audio.HeadphoneTracker
import eu.pestit.answers.audio.SpeechAudioEngine
import eu.pestit.answers.audio.TtsAudioEngine
import eu.pestit.answers.audio.TtsLanguageOption
import eu.pestit.answers.audio.WavPcmData
import eu.pestit.answers.data.model.AnswerItem
import eu.pestit.answers.data.model.TestInfoResponse
import eu.pestit.answers.data.network.AnswerFilter
import eu.pestit.answers.data.network.AnswersApi
import eu.pestit.answers.data.network.AnswersApiClient
import eu.pestit.answers.data.network.EndpointResolver
import eu.pestit.answers.data.network.FetchAnswersResult
import eu.pestit.answers.data.network.FetchInfoResult
import eu.pestit.answers.data.settings.AppSettings
import eu.pestit.answers.data.settings.MultiUserMode
import eu.pestit.answers.data.settings.SettingsRepository
import eu.pestit.answers.data.settings.SettingsStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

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

class AnswersController(
    val settingsRepository: SettingsStore,
    private val apiClient: AnswersApi,
    private val ttsEngine: SpeechAudioEngine,
    headphoneTrackerFactory: ((() -> Unit) -> HeadphoneTracker),
    mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate
) {
    constructor(context: Context) : this(
        settingsRepository = SettingsRepository(context.applicationContext),
        apiClient = AnswersApiClient(),
        ttsEngine = TtsAudioEngine(context.applicationContext),
        headphoneTrackerFactory = { onNoisy ->
            HeadphoneMonitor(context.applicationContext, onNoisy)
        }
    )

    private val scope = CoroutineScope(SupervisorJob() + mainDispatcher)
    private val headphoneTracker: HeadphoneTracker = headphoneTrackerFactory {
        scope.launch { onHeadphonesDisconnected() }
    }

    // Cache raw 1.0x WAV PCM up to ~8 MB (~3 min of 22kHz mono)
    private val pcmCache = object : LruCache<String, WavPcmData>(8 * 1024) {
        override fun sizeOf(key: String, value: WavPcmData): Int {
            return (value.samples.size * 2 / 1024).coerceAtLeast(1)
        }
    }

    private val speakQueue = ArrayDeque<AnswerItem>()
    private val seenAnswerSignatures = HashMap<String, String>()
    private var initialSnapshotCompleted = false
    private var lastPlayedAnswer: AnswerItem? = null

    private var currentEtag: String? = null
    private var currentRouteKey: String = ""
    private var currentBaseUrlKey: String = ""
    private var consecutiveErrors = 0

    private val syncChannel = Channel<Boolean>(Channel.CONFLATED)
    private val playbackMutex = Mutex()
    private var pollJob: Job? = null
    private var playbackJob: Job? = null

    @Volatile
    private var started = false

    private val _uiState = MutableStateFlow(ClientUiState())
    val uiState: StateFlow<ClientUiState> = _uiState.asStateFlow()

    fun start() {
        if (started) return
        started = true

        ttsEngine.initialize()
        headphoneTracker.start()

        scope.launch {
            headphoneTracker.state.collect { hp ->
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

    fun shutdown() {
        pollJob?.cancel()
        playbackJob?.cancel()
        syncChannel.close()
        headphoneTracker.stop()
        ttsEngine.shutdown()
        scope.cancel()
    }

    private suspend fun applyNewSettings(newSettings: AppSettings) {
        val baseChanged = EndpointResolver.normalizeBaseUrl(newSettings.baseUrl) != currentBaseUrlKey
        if (baseChanged) {
            currentBaseUrlKey = EndpointResolver.normalizeBaseUrl(newSettings.baseUrl)
            _uiState.update { it.copy(testInfo = null) }
        }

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
        val newRouteKey = routeKeyOf(newSettings.baseUrl, groupSlug, userSlug)
        val routeChanged = newRouteKey != currentRouteKey
        currentRouteKey = newRouteKey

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
            consecutiveErrors = 0
            seenAnswerSignatures.clear()
            initialSnapshotCompleted = false
            stopPlaybackInternal()
        }

        restartPollingIfNeeded(forceInfoRefresh = baseChanged || routeChanged)
    }

    private suspend fun restartPollingIfNeeded(forceInfoRefresh: Boolean) {
        pollJob?.cancelAndJoin()
        if (!_uiState.value.settings.pollingEnabled) {
            _uiState.update {
                it.copy(syncStatus = SyncStatus(SyncStatusKind.IDLE, "Auto-sync paused"))
            }
            return
        }

        pollJob = scope.launch {
            var shouldFetchInfo = forceInfoRefresh || _uiState.value.testInfo == null
            while (isActive) {
                if (shouldFetchInfo || _uiState.value.testInfo == null) {
                    fetchInfoInternal()
                    shouldFetchInfo = false
                }
                val nextDelayMs = fetchAnswersInternal()
                val requestedRefreshInfo = withTimeoutOrNull(nextDelayMs) {
                    syncChannel.receive()
                }
                if (requestedRefreshInfo != null) {
                    shouldFetchInfo = requestedRefreshInfo
                }
            }
        }
    }

    fun refreshNow() {
        val polling = _uiState.value.settings.pollingEnabled
        if (polling) {
            syncChannel.trySend(true)
        } else {
            scope.launch {
                fetchInfoInternal()
                fetchAnswersInternal()
            }
        }
    }

    private suspend fun fetchInfoInternal() {
        val snapshotSettings = _uiState.value.settings
        val snapshotBase = EndpointResolver.normalizeBaseUrl(snapshotSettings.baseUrl)
        val infoUrl = EndpointResolver.infoUrl(snapshotBase)

        when (val result = apiClient.fetchInfo(infoUrl)) {
            is FetchInfoResult.Success -> {
                // Discard if base URL changed while request was in flight
                if (EndpointResolver.normalizeBaseUrl(_uiState.value.settings.baseUrl) != snapshotBase) {
                    return
                }
                val info = result.info
                val latestSettings = _uiState.value.settings
                val isMulti = EndpointResolver.resolveMultiUser(latestSettings.multiUserMode, info)
                val groupSlug = EndpointResolver.groupSlug(latestSettings.groupNumber)
                val userSlug = if (isMulti) EndpointResolver.userSlug(latestSettings.userNumber) else null
                val endpoint = EndpointResolver.answersUrl(
                    baseUrl = latestSettings.baseUrl,
                    groupNumber = latestSettings.groupNumber,
                    userNumber = latestSettings.userNumber,
                    isMultiUser = isMulti
                )
                val newRouteKey = routeKeyOf(latestSettings.baseUrl, groupSlug, userSlug)
                val routeChanged = newRouteKey != currentRouteKey
                currentRouteKey = newRouteKey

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
                if (EndpointResolver.normalizeBaseUrl(_uiState.value.settings.baseUrl) != snapshotBase) {
                    return
                }
                _uiState.update {
                    if (it.answers.isEmpty()) {
                        it.copy(
                            syncStatus = SyncStatus(SyncStatusKind.ERROR, "/info: ${result.message}")
                        )
                    } else {
                        it
                    }
                }
            }
        }
    }

    private suspend fun fetchAnswersInternal(): Long {
        val snapshotState = _uiState.value
        val snapshotRouteKey = routeKeyOf(
            snapshotState.settings.baseUrl,
            snapshotState.resolvedGroupSlug,
            snapshotState.resolvedUserSlug
        )
        val endpoint = snapshotState.resolvedEndpointUrl
        val baseInterval = computeEffectivePollIntervalMs(snapshotState)

        _uiState.update {
            if (it.syncStatus.kind == SyncStatusKind.IDLE) {
                it.copy(syncStatus = SyncStatus(SyncStatusKind.SYNCING, "Connecting..."))
            } else {
                it
            }
        }

        return when (val result = apiClient.fetchAnswers(endpoint, currentEtag)) {
            is FetchAnswersResult.NotModified -> {
                if (snapshotRouteKey != currentRouteKey) return baseInterval
                consecutiveErrors = 0
                val inactive = _uiState.value.testInfo?.active == false
                _uiState.update {
                    it.copy(
                        syncStatus = SyncStatus(
                            SyncStatusKind.LIVE,
                            if (inactive) "Test inactive • Up to date" else "Up to date"
                        ),
                        lastSyncAtMs = System.currentTimeMillis()
                    )
                }
                baseInterval
            }
            is FetchAnswersResult.Success -> {
                if (snapshotRouteKey != currentRouteKey) return baseInterval
                consecutiveErrors = 0

                val envelopeGroup = AnswerFilter.normalizeGroup(result.data.group)
                if (envelopeGroup != null && envelopeGroup != snapshotState.resolvedGroupSlug) {
                    _uiState.update {
                        it.copy(
                            syncStatus = SyncStatus(
                                SyncStatusKind.ERROR,
                                "Group mismatch: got $envelopeGroup, expected ${snapshotState.resolvedGroupSlug}"
                            )
                        )
                    }
                    return baseInterval
                }
                val envelopeUser = AnswerFilter.normalizeUser(result.data.user)
                if (snapshotState.resolvedUserSlug != null &&
                    envelopeUser != null &&
                    envelopeUser != snapshotState.resolvedUserSlug
                ) {
                    _uiState.update {
                        it.copy(
                            syncStatus = SyncStatus(
                                SyncStatusKind.ERROR,
                                "User mismatch: got $envelopeUser, expected ${snapshotState.resolvedUserSlug}"
                            )
                        )
                    }
                    return baseInterval
                }

                currentEtag = result.etag
                val filtered = AnswerFilter.filterAndSort(
                    items = result.data.answers,
                    expectedGroupSlug = snapshotState.resolvedGroupSlug,
                    expectedUserSlug = snapshotState.resolvedUserSlug
                )
                handleFilteredAnswers(filtered)

                val inactive = _uiState.value.testInfo?.active == false
                val msg = if (inactive) {
                    "Test inactive • ${filtered.size} answer(s)"
                } else {
                    "${filtered.size} answer(s)"
                }
                _uiState.update {
                    it.copy(
                        answers = filtered,
                        syncStatus = SyncStatus(SyncStatusKind.LIVE, msg),
                        lastSyncAtMs = System.currentTimeMillis()
                    )
                }
                baseInterval
            }
            is FetchAnswersResult.Error -> {
                if (snapshotRouteKey != currentRouteKey) return baseInterval
                _uiState.update {
                    it.copy(syncStatus = SyncStatus(SyncStatusKind.ERROR, result.message))
                }
                when (result.httpCode) {
                    404 -> baseInterval
                    429 -> {
                        consecutiveErrors = (consecutiveErrors + 1).coerceAtMost(4)
                        maxOf(baseInterval, result.retryAfterMs ?: (baseInterval * 2))
                    }
                    else -> {
                        consecutiveErrors = (consecutiveErrors + 1).coerceAtMost(4)
                        (baseInterval * (1L shl consecutiveErrors)).coerceAtMost(30_000L)
                    }
                }
            }
        }
    }

    private fun computeEffectivePollIntervalMs(state: ClientUiState): Long {
        val configured = state.settings.pollIntervalMs.coerceIn(500L, 30_000L)
        val serverRecommended = state.testInfo?.pollIntervalMs?.coerceIn(500L, 30_000L) ?: 0L
        return if (state.settings.pollIntervalMs == AppSettings.DEFAULT_POLL_INTERVAL_MS && serverRecommended > 0L) {
            serverRecommended
        } else {
            maxOf(configured, 500L)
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
        scope.launch {
            stopPlaybackInternal()
            enqueueAnswers(listOf(item))
        }
    }

    fun speakAll() {
        val all = _uiState.value.answers
        if (all.isEmpty()) return
        scope.launch {
            stopPlaybackInternal()
            enqueueAnswers(all)
        }
    }

    fun speakLatest() {
        val latest = _uiState.value.answers.lastOrNull() ?: return
        speakSingle(latest)
    }

    fun replayLast() {
        val target = _uiState.value.playbackState.activeAnswer
            ?: lastPlayedAnswer
            ?: _uiState.value.answers.lastOrNull()
        if (target != null) {
            speakSingle(target)
        }
    }

    fun pausePlayback() {
        if (_uiState.value.playbackState.status == PlaybackStatus.PLAYING) {
            ttsEngine.pause()
            _uiState.update {
                it.copy(playbackState = it.playbackState.copy(status = PlaybackStatus.PAUSED))
            }
        }
    }

    fun resumeOrPlay() {
        when (_uiState.value.playbackState.status) {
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
            PlaybackStatus.PLAYING,
            PlaybackStatus.SYNTHESIZING -> Unit
        }
    }

    fun togglePlayPause() {
        when (_uiState.value.playbackState.status) {
            PlaybackStatus.PLAYING -> pausePlayback()
            PlaybackStatus.PAUSED,
            PlaybackStatus.IDLE,
            PlaybackStatus.BLOCKED_NO_HEADPHONES,
            PlaybackStatus.ERROR -> resumeOrPlay()
            PlaybackStatus.SYNTHESIZING -> Unit
        }
    }

    fun skipToNext() {
        scope.launch {
            ttsEngine.stopPlayback()
            playbackJob?.cancelAndJoin()
            playbackJob = null
            if (speakQueue.isNotEmpty()) {
                launchPlaybackLoop()
            } else {
                _uiState.update {
                    it.copy(playbackState = PlaybackUiState(status = PlaybackStatus.IDLE))
                }
            }
        }
    }

    fun stopPlayback() {
        scope.launch {
            stopPlaybackInternal()
        }
    }

    private suspend fun stopPlaybackInternal() {
        speakQueue.clear()
        ttsEngine.stopPlayback()
        playbackJob?.cancelAndJoin()
        playbackJob = null
        _uiState.update {
            it.copy(playbackState = PlaybackUiState(status = PlaybackStatus.IDLE))
        }
    }

    private fun enqueueAnswers(items: List<AnswerItem>) {
        for (item in items) {
            val idx = speakQueue.indexOfFirst { it.id == item.id }
            if (idx >= 0) {
                speakQueue[idx] = item
            } else {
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
        val oldJob = playbackJob
        playbackJob = scope.launch {
            playbackMutex.withLock {
                oldJob?.cancelAndJoin()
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
                            preferredDevice = latestState.headphoneState.preferredDevice,
                            onAudioFocusLost = { transientLoss ->
                                if (transientLoss) {
                                    pausePlayback()
                                } else {
                                    stopPlayback()
                                }
                            }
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
                    // Expected when stopped/skipped/blocked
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
    }

    private suspend fun onHeadphonesDisconnected() {
        val state = _uiState.value
        val activeItem = state.playbackState.activeAnswer
        val wasActive = state.playbackState.status == PlaybackStatus.PLAYING ||
            state.playbackState.status == PlaybackStatus.SYNTHESIZING ||
            state.playbackState.status == PlaybackStatus.PAUSED

        if (state.settings.headphonesOnly && wasActive) {
            ttsEngine.stopPlayback()
            playbackJob?.cancelAndJoin()
            playbackJob = null
            if (activeItem != null && speakQueue.none { it.id == activeItem.id }) {
                speakQueue.addFirst(activeItem)
            }
            _uiState.update {
                it.copy(
                    playbackState = PlaybackUiState(
                        status = PlaybackStatus.BLOCKED_NO_HEADPHONES,
                        activeAnswer = activeItem,
                        queueSize = speakQueue.size,
                        errorMessage = "Headphones disconnected — audio paused"
                    )
                )
            }
        }
    }

    private fun routeKeyOf(baseUrl: String, groupSlug: String, userSlug: String?): String {
        return "${EndpointResolver.normalizeBaseUrl(baseUrl)}|$groupSlug|${userSlug ?: "-"}"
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
