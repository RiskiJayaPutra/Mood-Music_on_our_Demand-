package com.mood.app.media.audio

import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.EqualizerSettings
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Result of a Bluetooth Auto-EQ state-machine transition.
 *
 * @property targetEqualizer The equalizer settings that should be applied now.
 * @property previousNonBtEqualizer The baseline speaker/wired equalizer to restore once Bluetooth
 *   disconnects (cleared to `null` when restoring back to speaker).
 * @property appliedDeviceKey The Bluetooth device key whose preset was applied, or `null` on restore.
 * @property isRestoreToSpeaker `true` when transitioning back to the pre-Bluetooth baseline EQ.
 */
data class AutoEqTransition(
    val targetEqualizer: EqualizerSettings,
    val previousNonBtEqualizer: EqualizerSettings?,
    val appliedDeviceKey: String?,
    val isRestoreToSpeaker: Boolean,
)

/**
 * Coordinates automatic equalizer preset switching when recognized Bluetooth audio devices
 * connect or disconnect, while preserving the user's non-Bluetooth speaker baseline EQ and
 * never fighting manual equalizer edits made while a device stays connected.
 */
@Singleton
class BluetoothAutoEqCoordinator @Inject constructor() {

    private val lock = Any()
    private var activeOverrideDeviceKey: String? = null
    private var lastAppliedPreset: EqualizerPreset? = null

    /**
     * Resolves whether an automatic equalizer change should occur for the current Bluetooth
     * output state.
     *
     * Returns `null` when no change is required (auto-switch disabled, no saved preset for the
     * device, already applied for the same device without a saved-preset change, or target matches
     * [currentEqualizer]).
     */
    fun resolveTargetEqualizer(
        connectedDevice: ConnectedAudioOutput?,
        autoSwitchEnabled: Boolean,
        savedPresets: Map<String, EqualizerPreset>,
        currentEqualizer: EqualizerSettings,
        previousNonBtEqualizer: EqualizerSettings?,
    ): AutoEqTransition? = synchronized(lock) {
        val activeBtDevice = connectedDevice?.takeIf { it.isBluetooth && it.deviceKey.isNotBlank() }

        if (!autoSwitchEnabled) {
            if (activeBtDevice == null) {
                activeOverrideDeviceKey = null
                lastAppliedPreset = null
            }
            return null
        }

        // Case 1: Bluetooth disconnected (or switched to non-Bluetooth output) -> restore baseline.
        if (activeBtDevice == null) {
            val wasInOverride = activeOverrideDeviceKey != null || previousNonBtEqualizer != null
            activeOverrideDeviceKey = null
            lastAppliedPreset = null
            if (!wasInOverride || previousNonBtEqualizer == null) {
                return null
            }
            val restoreTarget = previousNonBtEqualizer.sanitized()
            return if (currentEqualizer.sanitized() == restoreTarget) {
                null
            } else {
                AutoEqTransition(
                    targetEqualizer = restoreTarget,
                    previousNonBtEqualizer = null,
                    appliedDeviceKey = null,
                    isRestoreToSpeaker = true,
                )
            }
        }

        val savedPreset = savedPresets[activeBtDevice.deviceKey]

        // Case 2: Connected to a Bluetooth device with NO saved preset -> if we were previously
        // overriding for another BT device, restore the speaker baseline instead of leaking that EQ.
        if (savedPreset == null) {
            val wasInOverride = activeOverrideDeviceKey != null || previousNonBtEqualizer != null
            activeOverrideDeviceKey = null
            lastAppliedPreset = null
            if (!wasInOverride || previousNonBtEqualizer == null) {
                return null
            }
            val restoreTarget = previousNonBtEqualizer.sanitized()
            return if (currentEqualizer.sanitized() == restoreTarget) {
                null
            } else {
                AutoEqTransition(
                    targetEqualizer = restoreTarget,
                    previousNonBtEqualizer = null,
                    appliedDeviceKey = null,
                    isRestoreToSpeaker = true,
                )
            }
        }

        // Case 3: Still on the same Bluetooth device whose saved preset we already applied ->
        // never loop or fight manual user equalizer changes made during this connection.
        if (activeOverrideDeviceKey == activeBtDevice.deviceKey && lastAppliedPreset == savedPreset) {
            return null
        }

        val targetEqualizer = EqualizerSettings.fromPreset(
            preset = savedPreset,
            enabled = savedPreset != EqualizerPreset.FLAT,
        )
        val preservedBaseline = previousNonBtEqualizer?.sanitized()
            ?: if (activeOverrideDeviceKey == null) currentEqualizer.sanitized() else null

        activeOverrideDeviceKey = activeBtDevice.deviceKey
        lastAppliedPreset = savedPreset

        if (currentEqualizer.sanitized() == targetEqualizer) {
            return null
        }

        return AutoEqTransition(
            targetEqualizer = targetEqualizer,
            previousNonBtEqualizer = preservedBaseline,
            appliedDeviceKey = activeBtDevice.deviceKey,
            isRestoreToSpeaker = false,
        )
    }

    /**
     * Resets in-memory session tracking (e.g., on user logout or unit test reset).
     */
    fun reset() = synchronized(lock) {
        activeOverrideDeviceKey = null
        lastAppliedPreset = null
    }
}
