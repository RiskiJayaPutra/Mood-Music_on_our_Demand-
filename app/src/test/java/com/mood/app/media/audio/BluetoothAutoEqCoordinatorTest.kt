package com.mood.app.media.audio

import android.media.AudioDeviceInfo
import com.mood.app.domain.model.EqualizerPreset
import com.mood.app.domain.model.EqualizerSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BluetoothAutoEqCoordinatorTest {

    private lateinit var coordinator: BluetoothAutoEqCoordinator

    private val airPodsPro = ConnectedAudioOutput(
        deviceKey = "bt:airpods_pro",
        displayName = "AirPods Pro",
        isBluetooth = true,
    )
    private val sonyXm5 = ConnectedAudioOutput(
        deviceKey = "bt:wh_1000xm5",
        displayName = "WH-1000XM5",
        isBluetooth = true,
    )
    private val unknownCarAudio = ConnectedAudioOutput(
        deviceKey = "bt:car_audio",
        displayName = "Car Audio",
        isBluetooth = true,
    )
    private val speakerFlat = EqualizerSettings(
        enabled = false,
        preset = EqualizerPreset.FLAT,
    )
    private val speakerNightChill = EqualizerSettings.fromPreset(
        preset = EqualizerPreset.NIGHT_CHILL,
        enabled = true,
    )

    @Before
    fun setUp() {
        coordinator = BluetoothAutoEqCoordinator()
    }

    @Test
    fun connectKnownBluetoothDevice_appliesSavedPresetAndCapturesPreviousSpeakerEq() {
        val savedPresets = mapOf(airPodsPro.deviceKey to EqualizerPreset.BASS_BOOST)

        val transition = coordinator.resolveTargetEqualizer(
            connectedDevice = airPodsPro,
            autoSwitchEnabled = true,
            savedPresets = savedPresets,
            currentEqualizer = speakerFlat,
            previousNonBtEqualizer = null,
        )

        assertNotNull(transition)
        assertEquals(
            EqualizerSettings.fromPreset(EqualizerPreset.BASS_BOOST, enabled = true),
            transition!!.targetEqualizer,
        )
        assertTrue(transition.targetEqualizer.enabled)
        assertEquals(speakerFlat, transition.previousNonBtEqualizer)
        assertEquals(airPodsPro.deviceKey, transition.appliedDeviceKey)
        assertFalse(transition.isRestoreToSpeaker)
    }

    @Test
    fun connectKnownBluetoothDeviceWithFlatPreset_disablesEqualizer() {
        val savedPresets = mapOf(airPodsPro.deviceKey to EqualizerPreset.FLAT)

        val transition = coordinator.resolveTargetEqualizer(
            connectedDevice = airPodsPro,
            autoSwitchEnabled = true,
            savedPresets = savedPresets,
            currentEqualizer = speakerNightChill,
            previousNonBtEqualizer = null,
        )

        assertNotNull(transition)
        assertEquals(
            EqualizerSettings.fromPreset(EqualizerPreset.FLAT, enabled = false),
            transition!!.targetEqualizer,
        )
        assertFalse(transition.targetEqualizer.enabled)
        assertEquals(speakerNightChill, transition.previousNonBtEqualizer)
    }

    @Test
    fun switchBetweenTwoBluetoothDevices_preservesOriginalSpeakerBaselineUntilDisconnect() {
        val savedPresets = mapOf(
            airPodsPro.deviceKey to EqualizerPreset.BASS_BOOST,
            sonyXm5.deviceKey to EqualizerPreset.VOCAL,
        )

        // Step 1: Connect AirPods Pro from speaker Night Chill
        val first = coordinator.resolveTargetEqualizer(
            connectedDevice = airPodsPro,
            autoSwitchEnabled = true,
            savedPresets = savedPresets,
            currentEqualizer = speakerNightChill,
            previousNonBtEqualizer = null,
        )
        assertNotNull(first)
        assertEquals(EqualizerPreset.BASS_BOOST, first!!.targetEqualizer.preset)
        assertEquals(speakerNightChill, first.previousNonBtEqualizer)

        // Step 2: Switch directly to Sony XM5 while AirPods EQ is active
        val second = coordinator.resolveTargetEqualizer(
            connectedDevice = sonyXm5,
            autoSwitchEnabled = true,
            savedPresets = savedPresets,
            currentEqualizer = first.targetEqualizer,
            previousNonBtEqualizer = first.previousNonBtEqualizer,
        )
        assertNotNull(second)
        assertEquals(
            EqualizerSettings.fromPreset(EqualizerPreset.VOCAL, enabled = true),
            second!!.targetEqualizer,
        )
        // Must keep the original speaker baseline, NOT AirPods' BASS_BOOST
        assertEquals(speakerNightChill, second.previousNonBtEqualizer)
        assertEquals(sonyXm5.deviceKey, second.appliedDeviceKey)
        assertFalse(second.isRestoreToSpeaker)

        // Step 3: Disconnect Bluetooth -> restore original speaker Night Chill
        val restore = coordinator.resolveTargetEqualizer(
            connectedDevice = null,
            autoSwitchEnabled = true,
            savedPresets = savedPresets,
            currentEqualizer = second.targetEqualizer,
            previousNonBtEqualizer = second.previousNonBtEqualizer,
        )
        assertNotNull(restore)
        assertEquals(speakerNightChill, restore!!.targetEqualizer)
        assertNull(restore.previousNonBtEqualizer)
        assertNull(restore.appliedDeviceKey)
        assertTrue(restore.isRestoreToSpeaker)

        // Step 4: Repeated disconnect callback is a clean no-op
        val redundant = coordinator.resolveTargetEqualizer(
            connectedDevice = null,
            autoSwitchEnabled = true,
            savedPresets = savedPresets,
            currentEqualizer = restore.targetEqualizer,
            previousNonBtEqualizer = restore.previousNonBtEqualizer,
        )
        assertNull(redundant)
    }

    @Test
    fun disconnectBluetooth_restoresPreviousSpeakerEqualizer() {
        val savedPresets = mapOf(airPodsPro.deviceKey to EqualizerPreset.ROCK)

        val connect = coordinator.resolveTargetEqualizer(
            connectedDevice = airPodsPro,
            autoSwitchEnabled = true,
            savedPresets = savedPresets,
            currentEqualizer = speakerFlat,
            previousNonBtEqualizer = null,
        )
        assertNotNull(connect)

        val disconnect = coordinator.resolveTargetEqualizer(
            connectedDevice = null,
            autoSwitchEnabled = true,
            savedPresets = savedPresets,
            currentEqualizer = connect!!.targetEqualizer,
            previousNonBtEqualizer = connect.previousNonBtEqualizer,
        )

        assertNotNull(disconnect)
        assertEquals(speakerFlat, disconnect!!.targetEqualizer)
        assertNull(disconnect.previousNonBtEqualizer)
        assertTrue(disconnect.isRestoreToSpeaker)
    }

    @Test
    fun autoSwitchDisabled_isStrictNoOp() {
        val savedPresets = mapOf(airPodsPro.deviceKey to EqualizerPreset.BASS_BOOST)

        val transition = coordinator.resolveTargetEqualizer(
            connectedDevice = airPodsPro,
            autoSwitchEnabled = false,
            savedPresets = savedPresets,
            currentEqualizer = speakerFlat,
            previousNonBtEqualizer = null,
        )

        assertNull(transition)
    }

    @Test
    fun manualUserOverrideOnSameConnectedDevice_isNeverFoughtOrLooped() {
        val savedPresets = mapOf(airPodsPro.deviceKey to EqualizerPreset.BASS_BOOST)

        val connect = coordinator.resolveTargetEqualizer(
            connectedDevice = airPodsPro,
            autoSwitchEnabled = true,
            savedPresets = savedPresets,
            currentEqualizer = speakerFlat,
            previousNonBtEqualizer = null,
        )
        assertNotNull(connect)

        // Re-emission with applied preset must not loop
        val sameState = coordinator.resolveTargetEqualizer(
            connectedDevice = airPodsPro,
            autoSwitchEnabled = true,
            savedPresets = savedPresets,
            currentEqualizer = connect!!.targetEqualizer,
            previousNonBtEqualizer = connect.previousNonBtEqualizer,
        )
        assertNull(sameState)

        // User manually switches EQ to Vocal while AirPods Pro remains connected
        val manualUserEq = EqualizerSettings.fromPreset(EqualizerPreset.VOCAL, enabled = true)
        val afterManualEdit = coordinator.resolveTargetEqualizer(
            connectedDevice = airPodsPro,
            autoSwitchEnabled = true,
            savedPresets = savedPresets,
            currentEqualizer = manualUserEq,
            previousNonBtEqualizer = connect.previousNonBtEqualizer,
        )
        assertNull("Auto-EQ must never fight manual user edits on the same device", afterManualEdit)

        // Disconnecting after manual edit still cleanly restores speaker baseline
        val disconnect = coordinator.resolveTargetEqualizer(
            connectedDevice = null,
            autoSwitchEnabled = true,
            savedPresets = savedPresets,
            currentEqualizer = manualUserEq,
            previousNonBtEqualizer = connect.previousNonBtEqualizer,
        )
        assertNotNull(disconnect)
        assertEquals(speakerFlat, disconnect!!.targetEqualizer)
        assertTrue(disconnect.isRestoreToSpeaker)
    }

    @Test
    fun switchFromKnownToUnknownBluetoothDevice_restoresSpeakerBaseline() {
        val savedPresets = mapOf(airPodsPro.deviceKey to EqualizerPreset.BASS_BOOST)

        val connect = coordinator.resolveTargetEqualizer(
            connectedDevice = airPodsPro,
            autoSwitchEnabled = true,
            savedPresets = savedPresets,
            currentEqualizer = speakerNightChill,
            previousNonBtEqualizer = null,
        )
        assertNotNull(connect)

        val unknownSwitch = coordinator.resolveTargetEqualizer(
            connectedDevice = unknownCarAudio,
            autoSwitchEnabled = true,
            savedPresets = savedPresets,
            currentEqualizer = connect!!.targetEqualizer,
            previousNonBtEqualizer = connect.previousNonBtEqualizer,
        )
        assertNotNull(unknownSwitch)
        assertEquals(speakerNightChill, unknownSwitch!!.targetEqualizer)
        assertNull(unknownSwitch.previousNonBtEqualizer)
        assertTrue(unknownSwitch.isRestoreToSpeaker)
    }

    @Test
    fun deviceKeyBuilder_normalizesProductNameAndFallsBackCleanly() {
        assertEquals(
            "bt:airpods_pro",
            BluetoothAudioDeviceObserver.buildDeviceKey(productName = "AirPods Pro"),
        )
        assertEquals(
            "bt:sony_wh_1000xm5",
            BluetoothAudioDeviceObserver.buildDeviceKey(productName = "  Sony WH-1000XM5  "),
        )
        assertEquals(
            "bt:aa_bb_cc_dd_ee_ff",
            BluetoothAudioDeviceObserver.buildDeviceKey(
                productName = "   ",
                address = "AA:BB:CC:DD:EE:FF",
            ),
        )
        assertEquals(
            "bt:type_${AudioDeviceInfo.TYPE_BLUETOOTH_A2DP}",
            BluetoothAudioDeviceObserver.buildDeviceKey(
                productName = null,
                address = "00:00:00:00:00:00",
                deviceType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            ),
        )
        assertEquals("Bluetooth Audio", BluetoothAudioDeviceObserver.resolveDisplayName("  "))
    }
}
