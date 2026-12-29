package com.mood.app.media.audio

import android.content.Context
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Snapshot of an active audio output route detected via [AudioManager].
 */
data class ConnectedAudioOutput(
    val deviceKey: String,
    val displayName: String,
    val isBluetooth: Boolean,
)

/**
 * Observes connected Bluetooth audio output devices (A2DP and API 31+ BLE audio) using
 * [AudioManager.registerAudioDeviceCallback] without requiring `BLUETOOTH_CONNECT` runtime permission.
 */
@Singleton
class BluetoothAudioDeviceObserver @Inject constructor(
    @ApplicationContext context: Context,
) {
    private val audioManager: AudioManager? =
        runCatching { context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull()

    private val _activeBluetoothOutput = MutableStateFlow<ConnectedAudioOutput?>(null)
    val activeBluetoothOutput: StateFlow<ConnectedAudioOutput?> = _activeBluetoothOutput.asStateFlow()

    private val deviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            refreshConnectedDevice()
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            refreshConnectedDevice()
        }
    }

    init {
        refreshConnectedDevice()
        runCatching {
            val handler = runCatching { Looper.getMainLooper() }.getOrNull()?.let { Handler(it) }
            audioManager?.registerAudioDeviceCallback(deviceCallback, handler)
        }
    }

    /**
     * Re-queries [AudioManager.GET_DEVICES_OUTPUTS] and updates [activeBluetoothOutput].
     */
    fun refreshConnectedDevice() {
        val devices = runCatching {
            audioManager?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty().toList()
        }.getOrDefault(emptyList())
        _activeBluetoothOutput.value = selectPreferredBluetoothOutput(devices)
    }

    internal fun unregister() {
        runCatching {
            audioManager?.unregisterAudioDeviceCallback(deviceCallback)
        }
    }

    companion object {
        private val NON_ALNUM_REGEX = Regex("[^a-z0-9]+")
        private val PLACEHOLDER_ADDRESSES = setOf(
            "",
            "00:00:00:00:00:00",
            "02:00:00:00:00:00",
        )

        fun isSupportedBluetoothOutputType(deviceType: Int): Boolean {
            if (deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) return true
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (deviceType == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    deviceType == AudioDeviceInfo.TYPE_BLE_SPEAKER
                ) {
                    return true
                }
            }
            return false
        }

        fun bluetoothTypePriority(deviceType: Int): Int = when {
            deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP -> 3
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                deviceType == AudioDeviceInfo.TYPE_BLE_HEADSET -> 2
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                deviceType == AudioDeviceInfo.TYPE_BLE_SPEAKER -> 1
            else -> 0
        }

        /**
         * Builds a stable, human-readable device key (e.g. `bt:airpods_pro`) from the device's
         * normalized [productName], falling back to [address] or [deviceType] when unnamed.
         */
        fun buildDeviceKey(
            productName: String?,
            address: String? = null,
            deviceType: Int = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        ): String {
            val normalizedName = normalizeSegment(productName)
            if (normalizedName.isNotEmpty()) {
                return "bt:$normalizedName"
            }
            val cleanedAddress = address?.trim().orEmpty()
            if (cleanedAddress !in PLACEHOLDER_ADDRESSES) {
                val normalizedAddress = normalizeSegment(cleanedAddress)
                if (normalizedAddress.isNotEmpty()) {
                    return "bt:$normalizedAddress"
                }
            }
            return "bt:type_$deviceType"
        }

        fun resolveDisplayName(productName: String?): String =
            productName?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_BLUETOOTH_DISPLAY_NAME

        internal fun selectPreferredBluetoothOutput(
            devices: List<AudioDeviceInfo>,
        ): ConnectedAudioOutput? {
            val selected = devices
                .asSequence()
                .filter { isSupportedBluetoothOutputType(it.type) }
                .maxByOrNull { bluetoothTypePriority(it.type) }
                ?: return null
            val rawName = runCatching { selected.productName?.toString() }.getOrNull()
            val rawAddress = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                runCatching { selected.address }.getOrNull()
            } else {
                null
            }
            return ConnectedAudioOutput(
                deviceKey = buildDeviceKey(
                    productName = rawName,
                    address = rawAddress,
                    deviceType = selected.type,
                ),
                displayName = resolveDisplayName(rawName),
                isBluetooth = true,
            )
        }

        private fun normalizeSegment(raw: String?): String =
            raw?.trim()
                ?.lowercase(Locale.ROOT)
                ?.replace(NON_ALNUM_REGEX, "_")
                ?.trim('_')
                .orEmpty()

        private const val DEFAULT_BLUETOOTH_DISPLAY_NAME = "Bluetooth Audio"
    }
}
