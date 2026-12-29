package com.example.readalong.playback

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.audio.DefaultAudioSink
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

internal const val PLAY_ON_OUTPUT = "readalong.PLAY_ON_OUTPUT"

internal fun outputName(type: Int, name: String): String? = when (type) {
    AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone speaker"
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
    AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_HEARING_AID -> name.ifBlank { "Bluetooth audio" }
    AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET -> "Wired headphones"
    AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_ACCESSORY ->
        name.ifBlank { "USB audio" }
    AudioDeviceInfo.TYPE_HDMI, AudioDeviceInfo.TYPE_HDMI_ARC, AudioDeviceInfo.TYPE_HDMI_EARC -> "HDMI"
    else -> null
}

internal fun Context.mediaOutputs(): List<Pair<AudioDeviceInfo, String>> =
    getSystemService(AudioManager::class.java)!!.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        .mapNotNull { device -> outputName(device.type, device.productName.toString())?.let { device to it } }
        .sortedBy { it.first.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }

/** Android treats preferred devices as hints. Check the player's actual track before raising volume. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class WatchAudio(private val player: () -> ExoPlayer) {
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var track: AudioTrack? = null
    private var selected: Int? = null
    var switching = false
        private set

    private val listener = AudioRouting.OnRoutingChangedListener { changed ->
        val expected = selected
        if (!switching && expected != null && changed === track && changed.routedDevice?.id != expected) {
            player().pause()
            clear()
        }
    }

    @Suppress("DEPRECATION")
    val provider = DefaultAudioSink.AudioTrackProvider { config, attributes, sessionId, context ->
        DefaultAudioSink.AudioTrackProvider.DEFAULT.getAudioTrack(config, attributes, sessionId, context).also {
            track?.removeOnRoutingChangedListener(listener)
            track = it
            it.addOnRoutingChangedListener(listener, main)
        }
    }

    fun clear() {
        if (selected == null) return
        selected = null
        player().setPreferredAudioDevice(null)
    }

    fun release() {
        track?.removeOnRoutingChangedListener(listener)
        track = null
    }

    suspend fun start(device: AudioDeviceInfo): Boolean {
        val p = player()
        if (p.isPlaying && track?.routedDevice?.id == device.id) {
            p.setPreferredAudioDevice(device)
            selected = device.id
            return true
        }
        val volume = p.volume
        val index = p.currentMediaItemIndex
        val position = p.currentPosition
        switching = true
        var matched = false
        try {
            p.volume = 0f
            selected = device.id
            p.setPreferredAudioDevice(device)
            if (p.playerError != null || p.playbackState == Player.STATE_IDLE) p.prepare()
            p.play()
            matched = withTimeoutOrNull(4000) {
                while (p.playWhenReady && p.playerError == null) {
                    if (p.isPlaying && track?.routedDevice?.id == device.id) return@withTimeoutOrNull true
                    delay(50)
                }
                false
            } == true
            return matched
        } finally {
            if (!matched) {
                p.pause()
                clear()
            }
            // Don't lose the first words while the Bluetooth route is settling.
            if (index < p.mediaItemCount) p.seekTo(index, position)
            p.volume = volume
            switching = false
        }
    }
}
