package com.example.readalong.playback

import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WatchAudioTest {
    @Test fun distinguishesSpeakerFromBluetoothAndWiredHeadphones() {
        assertEquals("Phone speaker", outputName(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Phone"))
        assertEquals("Buds", outputName(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Buds"))
        assertEquals("LE Buds", outputName(AudioDeviceInfo.TYPE_BLE_HEADSET, "LE Buds"))
        assertEquals("Wired headphones", outputName(AudioDeviceInfo.TYPE_WIRED_HEADPHONES, "Phone"))
    }

    @Test fun excludesCallOnlyAndInternalDevices() {
        assertNull(outputName(AudioDeviceInfo.TYPE_BLUETOOTH_SCO, "Buds"))
        assertNull(outputName(AudioDeviceInfo.TYPE_BUILTIN_EARPIECE, "Phone"))
        assertNull(outputName(AudioDeviceInfo.TYPE_TELEPHONY, "Phone"))
    }
}
