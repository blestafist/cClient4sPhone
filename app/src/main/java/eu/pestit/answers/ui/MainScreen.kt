package eu.pestit.answers.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.BatteryAlert
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.HeadsetOff
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Remove
import androidx.compose.material.icons.rounded.Replay
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import eu.pestit.answers.controller.AnswersController
import eu.pestit.answers.controller.ClientUiState
import eu.pestit.answers.controller.PlaybackStatus
import eu.pestit.answers.controller.SyncStatusKind
import eu.pestit.answers.data.model.AnswerItem
import eu.pestit.answers.data.settings.AppSettings
import eu.pestit.answers.data.settings.MultiUserMode
import eu.pestit.answers.ui.theme.AmberWarn
import eu.pestit.answers.ui.theme.AmoledBlack
import eu.pestit.answers.ui.theme.BlueAccent
import eu.pestit.answers.ui.theme.BorderSubtle
import eu.pestit.answers.ui.theme.CoralError
import eu.pestit.answers.ui.theme.EmeraldAccent
import eu.pestit.answers.ui.theme.SurfaceCard
import eu.pestit.answers.ui.theme.SurfaceElevated
import eu.pestit.answers.ui.theme.TextPrimary
import eu.pestit.answers.ui.theme.TextSecondary
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    uiState: ClientUiState,
    controller: AnswersController
) {
    var showSettings by remember { mutableStateOf(false) }

    Scaffold(
        containerColor = AmoledBlack,
        contentWindowInsets = WindowInsets.safeDrawing,
        topBar = {
            HeaderSection(
                uiState = uiState,
                onRefresh = { controller.refreshNow() },
                onOpenSettings = { showSettings = true },
                onSelectGroup = { controller.updateGroupNumber(it) },
                onSelectUser = { controller.updateUserNumber(it) }
            )
        },
        bottomBar = {
            PlayerControlBar(
                uiState = uiState,
                onSpeedChange = { controller.updatePlaybackSpeed(it) },
                onTogglePlayPause = { controller.togglePlayPause() },
                onReplay = { controller.replayLast() },
                onNext = { controller.skipToNext() },
                onStop = { controller.stopPlayback() },
                onPlayAll = { controller.speakAll() }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            if (uiState.answers.isEmpty()) {
                EmptyAnswersState(
                    uiState = uiState,
                    onRefresh = { controller.refreshNow() },
                    onOpenSettings = { showSettings = true }
                )
            } else {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    items(uiState.answers, key = { it.id }) { item ->
                        val isActive = uiState.playbackState.activeAnswer?.id == item.id &&
                            (uiState.playbackState.status == PlaybackStatus.PLAYING ||
                                uiState.playbackState.status == PlaybackStatus.SYNTHESIZING ||
                                uiState.playbackState.status == PlaybackStatus.PAUSED)
                        AnswerCard(
                            item = item,
                            isActive = isActive,
                            onSpeak = { controller.speakSingle(item) }
                        )
                    }
                }
            }
        }
    }

    if (showSettings) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ModalBottomSheet(
            onDismissRequest = { showSettings = false },
            sheetState = sheetState,
            containerColor = SurfaceCard,
            contentColor = TextPrimary
        ) {
            SettingsSheetContent(
                uiState = uiState,
                controller = controller,
                onClose = { showSettings = false }
            )
        }
    }
}

@Composable
private fun HeaderSection(
    uiState: ClientUiState,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit,
    onSelectGroup: (Int) -> Unit,
    onSelectUser: (Int) -> Unit
) {
    val testTitle = uiState.testInfo?.title ?: "Pestit Answers"
    val syncColor = when (uiState.syncStatus.kind) {
        SyncStatusKind.LIVE -> EmeraldAccent
        SyncStatusKind.SYNCING -> BlueAccent
        SyncStatusKind.ERROR -> CoralError
        SyncStatusKind.IDLE -> TextSecondary
    }

    Surface(
        color = SurfaceCard,
        border = BorderStroke(1.dp, BorderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Top + WindowInsetsSides.Horizontal
                    )
                )
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = testTitle,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(syncColor)
                        )
                        Text(
                            text = uiState.syncStatus.message,
                            style = MaterialTheme.typography.labelMedium,
                            color = syncColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                IconButton(onClick = onRefresh) {
                    Icon(
                        imageVector = Icons.Rounded.Refresh,
                        contentDescription = "Sync now",
                        tint = TextPrimary
                    )
                }
                IconButton(onClick = onOpenSettings) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = "Settings",
                        tint = TextPrimary
                    )
                }
            }

            // Route + Ownership + Headphone status bar
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val ownerLabel = if (uiState.resolvedUserSlug != null) {
                    "YOURS: ${uiState.resolvedGroupSlug}/${uiState.resolvedUserSlug}"
                } else {
                    "GROUP: ${uiState.resolvedGroupSlug}"
                }

                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = EmeraldAccent.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, EmeraldAccent.copy(alpha = 0.45f))
                ) {
                    Text(
                        text = ownerLabel,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                        color = EmeraldAccent
                    )
                }

                val hp = uiState.headphoneState
                val hpColor = if (hp.isConnected) BlueAccent else AmberWarn
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = hpColor.copy(alpha = 0.14f),
                    border = BorderStroke(1.dp, hpColor.copy(alpha = 0.4f))
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Icon(
                            imageVector = if (hp.isConnected) Icons.Rounded.Headphones else Icons.Rounded.HeadsetOff,
                            contentDescription = null,
                            tint = hpColor,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = hp.deviceName ?: hp.transportLabel,
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = hpColor
                        )
                    }
                }
            }

            // Quick 1-tap Group & User switchers
            QuickSelectorsRow(
                uiState = uiState,
                onSelectGroup = onSelectGroup,
                onSelectUser = onSelectUser
            )
        }
    }
}

@Composable
private fun QuickSelectorsRow(
    uiState: ClientUiState,
    onSelectGroup: (Int) -> Unit,
    onSelectUser: (Int) -> Unit
) {
    val groups = uiState.testInfo?.groups?.takeIf { it.isNotEmpty() }?.map { it.number }
        ?: listOf(1, 2, 3)
    val users = uiState.testInfo?.users?.takeIf { it.isNotEmpty() }?.map { it.number }
        ?: listOf(1, 2, 3, 4)
    val showUsers = uiState.resolvedUserSlug != null

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "Grp:",
            style = MaterialTheme.typography.labelMedium,
            color = TextSecondary
        )
        groups.forEach { g ->
            val selected = uiState.settings.groupNumber == g
            FilterChip(
                selected = selected,
                onClick = { onSelectGroup(g) },
                label = { Text("v$g", fontFamily = FontFamily.Monospace) },
                colors = FilterChipDefaults.filterChipColors(
                    selectedContainerColor = EmeraldAccent.copy(alpha = 0.22f),
                    selectedLabelColor = EmeraldAccent
                )
            )
        }

        if (showUsers) {
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                text = "User:",
                style = MaterialTheme.typography.labelMedium,
                color = TextSecondary
            )
            users.forEach { u ->
                val selected = uiState.settings.userNumber == u
                FilterChip(
                    selected = selected,
                    onClick = { onSelectUser(u) },
                    label = { Text("u$u", fontFamily = FontFamily.Monospace) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = BlueAccent.copy(alpha = 0.22f),
                        selectedLabelColor = BlueAccent
                    )
                )
            }
        }
    }
}

@Composable
private fun AnswerCard(
    item: AnswerItem,
    isActive: Boolean,
    onSpeak: () -> Unit
) {
    val borderColor = if (isActive) EmeraldAccent else BorderSubtle
    val statusColor = when (item.status.lowercase()) {
        "final" -> EmeraldAccent
        "draft" -> AmberWarn
        else -> BlueAccent
    }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable { onSpeak() },
        shape = RoundedCornerShape(14.dp),
        color = if (isActive) SurfaceElevated else SurfaceCard,
        border = BorderStroke(if (isActive) 1.5.dp else 1.dp, borderColor)
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = BlueAccent.copy(alpha = 0.16f)
                    ) {
                        Text(
                            text = "Q${item.displayLabel}",
                            modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            fontFamily = FontFamily.Monospace,
                            color = BlueAccent
                        )
                    }

                    Surface(
                        shape = RoundedCornerShape(6.dp),
                        color = statusColor.copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = item.status.uppercase(Locale.US),
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = statusColor
                        )
                    }

                    item.confidence?.let { conf ->
                        Text(
                            text = "${(conf * 100).roundToInt()}%",
                            style = MaterialTheme.typography.labelMedium,
                            color = TextSecondary
                        )
                    }
                }

                IconButton(
                    onClick = onSpeak,
                    modifier = Modifier.size(34.dp)
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Rounded.VolumeUp,
                        contentDescription = "Speak answer",
                        tint = if (isActive) EmeraldAccent else TextSecondary
                    )
                }
            }

            item.questionText?.takeIf { it.isNotBlank() }?.let { qText ->
                Text(
                    text = qText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = TextSecondary
                )
            }

            Text(
                text = item.answerText,
                style = MaterialTheme.typography.bodyLarge.copy(
                    fontSize = 17.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.Medium
                ),
                color = TextPrimary
            )
        }
    }
}

@Composable
private fun EmptyAnswersState(
    uiState: ClientUiState,
    onRefresh: () -> Unit,
    onOpenSettings: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(
            text = "No answers for ${uiState.resolvedGroupSlug}${uiState.resolvedUserSlug?.let { "/$it" } ?: ""} yet",
            style = MaterialTheme.typography.titleMedium,
            color = TextPrimary
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = uiState.resolvedEndpointUrl,
            style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
            color = BlueAccent
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = uiState.syncStatus.message,
            style = MaterialTheme.typography.bodyMedium,
            color = if (uiState.syncStatus.kind == SyncStatusKind.ERROR) CoralError else TextSecondary
        )
        Spacer(modifier = Modifier.height(18.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(
                onClick = onRefresh,
                colors = ButtonDefaults.buttonColors(containerColor = EmeraldAccent)
            ) {
                Text("Sync Now", color = Color.Black, fontWeight = FontWeight.SemiBold)
            }
            OutlinedButton(onClick = onOpenSettings) {
                Text("Configure", color = TextPrimary)
            }
        }
    }
}

@Composable
private fun PlayerControlBar(
    uiState: ClientUiState,
    onSpeedChange: (Float) -> Unit,
    onTogglePlayPause: () -> Unit,
    onReplay: () -> Unit,
    onNext: () -> Unit,
    onStop: () -> Unit,
    onPlayAll: () -> Unit
) {
    val playback = uiState.playbackState
    val speed = uiState.settings.playbackSpeed
    val speedFormatted = String.format(Locale.US, "%.2fx", speed)

    Surface(
        color = SurfaceCard,
        border = BorderStroke(1.dp, BorderSubtle)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(
                        WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal
                    )
                )
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Active status + progress
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                val statusLabel = when (playback.status) {
                    PlaybackStatus.IDLE -> "TTS Ready • Speed $speedFormatted"
                    PlaybackStatus.SYNTHESIZING -> "Synthesizing Q${playback.activeAnswer?.displayLabel ?: ""}..."
                    PlaybackStatus.PLAYING -> "Playing Q${playback.activeAnswer?.displayLabel ?: ""} • $speedFormatted"
                    PlaybackStatus.PAUSED -> "Paused Q${playback.activeAnswer?.displayLabel ?: ""}"
                    PlaybackStatus.BLOCKED_NO_HEADPHONES -> playback.errorMessage ?: "Connect headphones"
                    PlaybackStatus.ERROR -> playback.errorMessage ?: "TTS error"
                }
                val statusColor = when (playback.status) {
                    PlaybackStatus.PLAYING -> EmeraldAccent
                    PlaybackStatus.SYNTHESIZING -> BlueAccent
                    PlaybackStatus.BLOCKED_NO_HEADPHONES -> AmberWarn
                    PlaybackStatus.ERROR -> CoralError
                    else -> TextSecondary
                }
                Text(
                    text = statusLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = statusColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                if (playback.queueSize > 0) {
                    Text(
                        text = "+${playback.queueSize} queued",
                        style = MaterialTheme.typography.labelMedium,
                        color = BlueAccent
                    )
                }
            }

            if (playback.durationMs > 0L) {
                val progress = (playback.elapsedMs.toFloat() / playback.durationMs.toFloat()).coerceIn(0f, 1f)
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(3.dp)
                        .clip(RoundedCornerShape(2.dp)),
                    color = EmeraldAccent,
                    trackColor = BorderSubtle
                )
            }

            // Speed control row
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = speedFormatted,
                    fontFamily = FontFamily.Monospace,
                    fontWeight = FontWeight.Bold,
                    fontSize = 13.sp,
                    color = EmeraldAccent,
                    modifier = Modifier.width(48.dp)
                )
                Slider(
                    value = speed,
                    onValueChange = { raw ->
                        val snapped = (raw * 20f).roundToInt() / 20f
                        onSpeedChange(snapped.coerceIn(AppSettings.MIN_PLAYBACK_SPEED, AppSettings.MAX_PLAYBACK_SPEED))
                    },
                    valueRange = AppSettings.MIN_PLAYBACK_SPEED..AppSettings.MAX_PLAYBACK_SPEED,
                    modifier = Modifier.weight(1f),
                    colors = SliderDefaults.colors(
                        thumbColor = EmeraldAccent,
                        activeTrackColor = EmeraldAccent,
                        inactiveTrackColor = BorderSubtle
                    )
                )
                listOf(0.5f, 0.6f, 0.8f, 1.0f).forEach { preset ->
                    val isSelected = kotlin.math.abs(speed - preset) < 0.03f
                    Surface(
                        modifier = Modifier
                            .clip(RoundedCornerShape(6.dp))
                            .clickable { onSpeedChange(preset) },
                        color = if (isSelected) EmeraldAccent.copy(alpha = 0.2f) else SurfaceElevated,
                        border = BorderStroke(1.dp, if (isSelected) EmeraldAccent else BorderSubtle)
                    ) {
                        Text(
                            text = "${preset}x",
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp),
                            fontSize = 11.sp,
                            fontFamily = FontFamily.Monospace,
                            color = if (isSelected) EmeraldAccent else TextSecondary
                        )
                    }
                }
            }

            // Transport controls
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                TextButton(
                    onClick = onPlayAll,
                    enabled = uiState.answers.isNotEmpty(),
                    colors = ButtonDefaults.textButtonColors(
                        contentColor = EmeraldAccent,
                        disabledContentColor = TextSecondary
                    )
                ) {
                    Text("Play All (${uiState.answers.size})")
                }

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(onClick = onReplay) {
                        Icon(Icons.Rounded.Replay, contentDescription = "Replay", tint = TextPrimary)
                    }
                    FilledIconButton(
                        onClick = onTogglePlayPause,
                        colors = IconButtonDefaults.filledIconButtonColors(
                            containerColor = EmeraldAccent,
                            contentColor = Color.Black
                        )
                    ) {
                        Icon(
                            imageVector = if (playback.status == PlaybackStatus.PLAYING) {
                                Icons.Rounded.Pause
                            } else {
                                Icons.Rounded.PlayArrow
                            },
                            contentDescription = "Play or Pause"
                        )
                    }
                    IconButton(onClick = onNext) {
                        Icon(Icons.Rounded.SkipNext, contentDescription = "Next", tint = TextPrimary)
                    }
                    IconButton(onClick = onStop) {
                        Icon(Icons.Rounded.Stop, contentDescription = "Stop", tint = CoralError)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsSheetContent(
    uiState: ClientUiState,
    controller: AnswersController,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    var baseUrlText by remember(uiState.settings.baseUrl) {
        mutableStateOf(uiState.settings.baseUrl)
    }

    var isBatteryUnrestricted by remember(context) {
        mutableStateOf(isIgnoringBatteryOptimizations(context))
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        isBatteryUnrestricted = isIgnoringBatteryOptimizations(context)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 18.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Text("Configuration", style = MaterialTheme.typography.titleLarge)

        // Base URL
        OutlinedTextField(
            value = baseUrlText,
            onValueChange = { baseUrlText = it },
            label = { Text("Server Base URL") },
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            trailingIcon = {
                TextButton(onClick = { controller.updateBaseUrl(baseUrlText) }) {
                    Text("Save", color = EmeraldAccent)
                }
            }
        )

        // Group & User steppers
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            StepperBox(
                title = "Group (v${uiState.settings.groupNumber})",
                value = uiState.settings.groupNumber,
                modifier = Modifier.weight(1f),
                onDecrement = { controller.updateGroupNumber(uiState.settings.groupNumber - 1) },
                onIncrement = { controller.updateGroupNumber(uiState.settings.groupNumber + 1) }
            )
            StepperBox(
                title = "User (u${uiState.settings.userNumber})",
                value = uiState.settings.userNumber,
                modifier = Modifier.weight(1f),
                onDecrement = { controller.updateUserNumber(uiState.settings.userNumber - 1) },
                onIncrement = { controller.updateUserNumber(uiState.settings.userNumber + 1) }
            )
        }

        // Endpoint Mode
        Text("Endpoint Mode", style = MaterialTheme.typography.titleMedium)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            MultiUserMode.entries.forEach { mode ->
                FilterChip(
                    selected = uiState.settings.multiUserMode == mode,
                    onClick = { controller.updateMultiUserMode(mode) },
                    label = { Text(mode.label) }
                )
            }
        }

        Text(
            text = "Active URL: ${uiState.resolvedEndpointUrl}",
            style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
            color = BlueAccent
        )

        // Switches
        SettingSwitchRow(
            title = "Live Auto-Sync",
            subtitle = "Poll endpoint in background",
            checked = uiState.settings.pollingEnabled,
            onCheckedChange = { controller.updatePollingEnabled(it) }
        )

        SettingSwitchRow(
            title = "Auto-Speak New Answers",
            subtitle = "Automatically read newly arriving final answers",
            checked = uiState.settings.autoSpeakNewAnswers,
            onCheckedChange = { controller.updateAutoSpeak(it) }
        )

        SettingSwitchRow(
            title = "Headphones-Only Guard",
            subtitle = "Pause & block playback if headphones disconnect",
            checked = uiState.settings.headphonesOnly,
            onCheckedChange = { controller.updateHeadphonesOnly(it) }
        )

        // Poll interval
        Text("Poll Interval", style = MaterialTheme.typography.titleMedium)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(1000L to "1s", 2000L to "2s", 3000L to "3s", 5000L to "5s").forEach { (ms, label) ->
                FilterChip(
                    selected = uiState.settings.pollIntervalMs == ms,
                    onClick = { controller.updatePollIntervalMs(ms) },
                    label = { Text(label) }
                )
            }
        }

        // TTS Language
        if (uiState.availableLanguages.isNotEmpty()) {
            Text("TTS Voice Language", style = MaterialTheme.typography.titleMedium)
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = uiState.settings.ttsLanguageTag.isEmpty(),
                    onClick = { controller.updateTtsLanguageTag("") },
                    label = { Text("System Default") }
                )
                uiState.availableLanguages.forEach { lang ->
                    FilterChip(
                        selected = uiState.settings.ttsLanguageTag == lang.tag,
                        onClick = { controller.updateTtsLanguageTag(lang.tag) },
                        label = { Text(lang.displayName) }
                    )
                }
            }
        }

        // OnePlus 12 / OxygenOS / ColorOS Battery Optimization helper
        Surface(
            shape = RoundedCornerShape(12.dp),
            color = SurfaceElevated,
            border = BorderStroke(1.dp, BorderSubtle)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = if (isBatteryUnrestricted) Icons.Rounded.CheckCircle else Icons.Rounded.BatteryAlert,
                    contentDescription = null,
                    tint = if (isBatteryUnrestricted) EmeraldAccent else AmberWarn
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = if (isBatteryUnrestricted) {
                            "OxygenOS Background Unrestricted"
                        } else {
                            "Allow Unrestricted Background"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextPrimary,
                        fontWeight = FontWeight.Medium
                    )
                    Text(
                        text = "Prevents ColorOS/OxygenOS from killing live sync & headphone TTS",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
                if (!isBatteryUnrestricted) {
                    TextButton(onClick = { openBatteryOptimizationSettings(context) }) {
                        Text("Allow", color = EmeraldAccent)
                    }
                }
            }
        }

        Button(
            onClick = {
                controller.updateBaseUrl(baseUrlText)
                controller.refreshNow()
                onClose()
            },
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.buttonColors(containerColor = EmeraldAccent)
        ) {
            Text("Apply & Sync", color = Color.Black, fontWeight = FontWeight.SemiBold)
        }
        Spacer(modifier = Modifier.height(8.dp))
    }
}

@Composable
private fun StepperBox(
    title: String,
    value: Int,
    modifier: Modifier = Modifier,
    onDecrement: () -> Unit,
    onIncrement: () -> Unit
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(12.dp),
        color = SurfaceElevated,
        border = BorderStroke(1.dp, BorderSubtle)
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(title, style = MaterialTheme.typography.labelMedium)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(onClick = onDecrement, enabled = value > 1) {
                    Icon(Icons.Rounded.Remove, contentDescription = "Decrease", tint = TextPrimary)
                }
                Text(
                    text = value.toString(),
                    style = MaterialTheme.typography.titleMedium,
                    fontFamily = FontFamily.Monospace
                )
                IconButton(onClick = onIncrement) {
                    Icon(Icons.Rounded.Add, contentDescription = "Increase", tint = TextPrimary)
                }
            }
        }
    }
}

@Composable
private fun SettingSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(subtitle, style = MaterialTheme.typography.labelMedium)
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private fun isIgnoringBatteryOptimizations(context: Context): Boolean {
    val pm = context.getSystemService(PowerManager::class.java)
    return pm.isIgnoringBatteryOptimizations(context.packageName)
}

private fun openBatteryOptimizationSettings(context: Context) {
    val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
        data = Uri.parse("package:${context.packageName}")
    }
    runCatching {
        context.startActivity(intent)
    }.onFailure {
        runCatching {
            context.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
        }
    }
}
