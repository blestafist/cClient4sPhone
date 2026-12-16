package eu.pestit.answers.service

import android.app.ForegroundServiceStartNotAllowedException
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.media.app.NotificationCompat.MediaStyle
import eu.pestit.answers.AnswersApplication
import eu.pestit.answers.MainActivity
import eu.pestit.answers.R
import eu.pestit.answers.controller.AnswersController
import eu.pestit.answers.controller.ClientUiState
import eu.pestit.answers.controller.PlaybackStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChangedBy
import kotlinx.coroutines.launch
import java.util.Locale

class AnswerPlaybackService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var controller: AnswersController
    private lateinit var mediaSession: MediaSession
    private lateinit var notificationManager: NotificationManager
    private var wakeLock: PowerManager.WakeLock? = null

    private lateinit var openAppIntent: PendingIntent
    private lateinit var toggleIntent: PendingIntent
    private lateinit var nextIntent: PendingIntent
    private lateinit var replayIntent: PendingIntent
    private lateinit var stopIntent: PendingIntent

    private data class NotificationKey(
        val status: PlaybackStatus,
        val activeId: String?,
        val activeAnswerText: String?,
        val errorMessage: String?,
        val groupSlug: String,
        val userSlug: String?,
        val syncMessage: String,
        val hpDevice: String?,
        val hpTransport: String,
        val speed: Float,
        val testTitle: String?
    )

    override fun onCreate() {
        super.onCreate()
        controller = (application as AnswersApplication).controller
        notificationManager = getSystemService(NotificationManager::class.java)
        createNotificationChannel()
        cachePendingIntents()
        setupMediaSession()

        val initialNotification = buildNotification(controller.uiState.value)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                NOTIFICATION_ID,
                initialNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            )
        } else {
            startForeground(NOTIFICATION_ID, initialNotification)
        }

        serviceScope.launch {
            controller.uiState
                .distinctUntilChangedBy { state ->
                    NotificationKey(
                        status = state.playbackState.status,
                        activeId = state.playbackState.activeAnswer?.id,
                        activeAnswerText = state.playbackState.activeAnswer?.answerText,
                        errorMessage = state.playbackState.errorMessage,
                        groupSlug = state.resolvedGroupSlug,
                        userSlug = state.resolvedUserSlug,
                        syncMessage = state.syncStatus.message,
                        hpDevice = state.headphoneState.deviceName,
                        hpTransport = state.headphoneState.transportLabel,
                        speed = state.settings.playbackSpeed,
                        testTitle = state.testInfo?.title
                    )
                }
                .collect { state ->
                    updateWakeLock(state)
                    updateMediaMetadata(state)
                    updateMediaPlaybackState(state)
                    notificationManager.notify(NOTIFICATION_ID, buildNotification(state))
                }
        }

        // Update MediaSession position sparsely when elapsedMs advances
        serviceScope.launch {
            controller.uiState
                .distinctUntilChangedBy { state ->
                    Triple(
                        state.playbackState.status,
                        state.playbackState.elapsedMs / 1000L,
                        state.settings.playbackSpeed
                    )
                }
                .collect { state ->
                    updateMediaPlaybackState(state)
                }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_TOGGLE_PLAY_PAUSE -> controller.togglePlayPause()
            ACTION_NEXT -> controller.skipToNext()
            ACTION_REPLAY -> controller.replayLast()
            ACTION_STOP_SERVICE -> {
                controller.stopPlayback()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        releaseWakeLock()
        mediaSession.isActive = false
        mediaSession.release()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun cachePendingIntents() {
        openAppIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        toggleIntent = PendingIntent.getForegroundService(
            this,
            1,
            Intent(this, AnswerPlaybackService::class.java).setAction(ACTION_TOGGLE_PLAY_PAUSE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        nextIntent = PendingIntent.getForegroundService(
            this,
            2,
            Intent(this, AnswerPlaybackService::class.java).setAction(ACTION_NEXT),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        replayIntent = PendingIntent.getForegroundService(
            this,
            3,
            Intent(this, AnswerPlaybackService::class.java).setAction(ACTION_REPLAY),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        stopIntent = PendingIntent.getForegroundService(
            this,
            4,
            Intent(this, AnswerPlaybackService::class.java).setAction(ACTION_STOP_SERVICE),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun setupMediaSession() {
        val answersController = this@AnswerPlaybackService.controller
        mediaSession = MediaSession(this, "PestitAnswersMediaSession").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() {
                    answersController.resumeOrPlay()
                }

                override fun onPause() {
                    answersController.pausePlayback()
                }

                override fun onSkipToNext() {
                    answersController.skipToNext()
                }

                override fun onSkipToPrevious() {
                    answersController.replayLast()
                }

                override fun onStop() {
                    answersController.stopPlayback()
                }
            })
            isActive = true
        }
    }

    private fun updateMediaPlaybackState(state: ClientUiState) {
        val playback = state.playbackState
        val sessionState = when (playback.status) {
            PlaybackStatus.PLAYING -> PlaybackState.STATE_PLAYING
            PlaybackStatus.SYNTHESIZING -> PlaybackState.STATE_BUFFERING
            PlaybackStatus.PAUSED,
            PlaybackStatus.BLOCKED_NO_HEADPHONES -> PlaybackState.STATE_PAUSED
            PlaybackStatus.ERROR -> PlaybackState.STATE_ERROR
            PlaybackStatus.IDLE -> PlaybackState.STATE_STOPPED
        }

        val actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_STOP

        val effectiveSpeed = if (playback.status == PlaybackStatus.PLAYING) {
            state.settings.playbackSpeed
        } else {
            0f
        }

        val builder = PlaybackState.Builder()
            .setActions(actions)
            .setState(sessionState, playback.elapsedMs, effectiveSpeed)

        if (playback.status == PlaybackStatus.ERROR && !playback.errorMessage.isNullOrBlank()) {
            builder.setErrorMessage(playback.errorMessage)
        }

        mediaSession.setPlaybackState(builder.build())
    }

    private fun updateMediaMetadata(state: ClientUiState) {
        val playback = state.playbackState
        val active = playback.activeAnswer
        val route = listOfNotNull(state.resolvedGroupSlug, state.resolvedUserSlug).joinToString("/")
        val title = if (active != null) {
            "Q${active.displayLabel}: ${active.answerText}"
        } else {
            state.testInfo?.title ?: "Pestit Answers ($route)"
        }
        val speedText = String.format(Locale.US, "%.2fx", state.settings.playbackSpeed)
        val subtitle = "$route • $speedText • ${state.headphoneState.transportLabel}"

        mediaSession.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, playback.durationMs)
                .build()
        )
    }

    private fun buildNotification(state: ClientUiState): Notification {
        val playback = state.playbackState
        val route = listOfNotNull(state.resolvedGroupSlug, state.resolvedUserSlug).joinToString("/")
        val speedLabel = String.format(Locale.US, "%.2fx", state.settings.playbackSpeed)
        val active = playback.activeAnswer

        val contentTitle = if (active != null) {
            "Q${active.displayLabel} ($speedLabel)"
        } else {
            "$route • ${state.syncStatus.message}"
        }
        val contentText = when (playback.status) {
            PlaybackStatus.BLOCKED_NO_HEADPHONES -> playback.errorMessage ?: "Connect headphones"
            PlaybackStatus.SYNTHESIZING -> "Preparing TTS for Q${active?.displayLabel ?: ""}..."
            PlaybackStatus.PLAYING, PlaybackStatus.PAUSED -> active?.answerText ?: "Ready"
            PlaybackStatus.ERROR -> playback.errorMessage ?: "Playback error"
            PlaybackStatus.IDLE -> "${state.headphoneState.deviceName ?: state.headphoneState.transportLabel} • Speed $speedLabel"
        }

        val isPlaying = playback.status == PlaybackStatus.PLAYING
        val playPauseIcon = if (isPlaying) android.R.drawable.ic_media_pause else android.R.drawable.ic_media_play
        val playPauseLabel = if (isPlaying) "Pause" else "Play"

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle(contentTitle)
            .setContentText(contentText)
            .setContentIntent(openAppIntent)
            .setDeleteIntent(stopIntent)
            .setOngoing(isPlaying || playback.status == PlaybackStatus.SYNTHESIZING)
            .setOnlyAlertOnce(true)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(android.R.drawable.ic_media_previous, "Replay", replayIntent)
            .addAction(playPauseIcon, playPauseLabel, toggleIntent)
            .addAction(android.R.drawable.ic_media_next, "Next", nextIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop", stopIntent)
            .setStyle(
                MediaStyle()
                    .setMediaSession(
                        android.support.v4.media.session.MediaSessionCompat.Token.fromToken(
                            mediaSession.sessionToken
                        )
                    )
                    .setShowActionsInCompactView(0, 1, 2)
            )
            .build()
    }

    private fun updateWakeLock(state: ClientUiState) {
        val shouldHold = state.playbackState.status == PlaybackStatus.PLAYING ||
            state.playbackState.status == PlaybackStatus.SYNTHESIZING
        if (shouldHold) {
            if (wakeLock == null) {
                val pm = getSystemService(PowerManager::class.java)
                wakeLock = pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "cClient4Phone::TtsPlaybackWakeLock"
                ).apply { setReferenceCounted(false) }
            }
            // Refresh timeout per discrete state transition
            wakeLock?.acquire(10 * 60 * 1000L)
        } else {
            releaseWakeLock()
        }
    }

    private fun releaseWakeLock() {
        if (wakeLock?.isHeld == true) {
            runCatching { wakeLock?.release() }
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_playback),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_playback_desc)
            setShowBadge(false)
        }
        notificationManager.createNotificationChannel(channel)
    }

    companion object {
        private const val CHANNEL_ID = "answers_playback_channel"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_TOGGLE_PLAY_PAUSE = "eu.pestit.answers.action.TOGGLE_PLAY_PAUSE"
        const val ACTION_NEXT = "eu.pestit.answers.action.NEXT"
        const val ACTION_REPLAY = "eu.pestit.answers.action.REPLAY"
        const val ACTION_STOP_SERVICE = "eu.pestit.answers.action.STOP_SERVICE"

        fun start(context: Context) {
            val intent = Intent(context, AnswerPlaybackService::class.java)
            try {
                context.startForegroundService(intent)
            } catch (_: ForegroundServiceStartNotAllowedException) {
                // App moved to background before FGS start completed; ignore safely.
            } catch (_: IllegalStateException) {
                // Background start restriction fallback.
            }
        }
    }
}
