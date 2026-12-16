package eu.pestit.answers.audio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class HeadphoneState(
    val isConnected: Boolean = false,
    val deviceName: String? = null,
    val transportLabel: String = "No headphones",
    val preferredDevice: AudioDeviceInfo? = null
)

interface HeadphoneTracker {
    val state: StateFlow<HeadphoneState>
    fun start()
    fun stop()
}

class HeadphoneMonitor(
    private val context: Context,
    private val onBecameNoisy: () -> Unit
) : HeadphoneTracker {
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val _state = MutableStateFlow(readCurrentHeadphoneState())
    override val state: StateFlow<HeadphoneState> = _state.asStateFlow()

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refresh()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            val previousConnected = _state.value.isConnected
            refresh()
            if (previousConnected && !_state.value.isConnected) {
                onBecameNoisy()
            }
        }
    }

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                refresh()
                onBecameNoisy()
            }
        }
    }

    @Volatile
    private var started = false

    override fun start() {
        if (started) return
        started = true
        audioManager.registerAudioDeviceCallback(deviceCallback, null)
        ContextCompat.registerReceiver(
            context,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
        refresh()
    }

    override fun stop() {
        if (!started) return
        started = false
        audioManager.unregisterAudioDeviceCallback(deviceCallback)
        runCatching { context.unregisterReceiver(noisyReceiver) }
    }

    fun refresh() {
        _state.value = readCurrentHeadphoneState()
    }

    private fun readCurrentHeadphoneState(): HeadphoneState {
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        val headphoneDevice = devices
            .filter { it.type in HEADPHONE_TYPES }
            .maxByOrNull { priorityOf(it.type) }

        if (headphoneDevice == null) {
            return HeadphoneState(
                isConnected = false,
                deviceName = null,
                transportLabel = "Phone speaker only",
                preferredDevice = null
            )
        }

        val name = headphoneDevice.productName?.toString()?.takeIf { it.isNotBlank() }
        val transport = when (headphoneDevice.type) {
            AudioDeviceInfo.TYPE_BLE_HEADSET -> "BLE Audio"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> "Bluetooth"
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE -> "USB-C Audio"
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> "Wired"
            AudioDeviceInfo.TYPE_HEARING_AID -> "Hearing Aid"
            else -> "Headphones"
        }

        return HeadphoneState(
            isConnected = true,
            deviceName = name ?: transport,
            transportLabel = transport,
            preferredDevice = headphoneDevice
        )
    }

    companion object {
        // Strictly private headphone/headset outputs — never treat TYPE_BLE_SPEAKER as headphones.
        private val HEADPHONE_TYPES = setOf(
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_HEARING_AID
        )

        private fun priorityOf(type: Int): Int = when (type) {
            AudioDeviceInfo.TYPE_BLE_HEADSET -> 5
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> 4
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE -> 3
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES -> 2
            else -> 1
        }
    }
}
