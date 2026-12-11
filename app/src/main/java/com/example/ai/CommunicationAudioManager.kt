package com.example.ai

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Build
import android.util.Log

private const val TAG = "CommAudioManager"

/**
 * Configures Android's AudioManager into MODE_IN_COMMUNICATION with proper speaker/headset
 * routing so the device's hardware Acoustic Echo Canceler (AEC) removes speaker playback
 * from the microphone during live voice conversations.
 */
class CommunicationAudioManager(context: Context) {

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var focusRequest: AudioFocusRequest? = null
    private var isActive = false

    fun enterCommunicationMode() {
        if (isActive) return
        isActive = true
        try {
            requestVoiceFocus()
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            routeToBestCommunicationDevice()
            Log.d(TAG, "Entered MODE_IN_COMMUNICATION for hardware AEC.")
        } catch (e: Exception) {
            Log.w(TAG, "Could not fully configure communication audio mode", e)
        }
    }

    fun exitCommunicationMode() {
        if (!isActive) return
        isActive = false
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                audioManager.clearCommunicationDevice()
            } else {
                @Suppress("DEPRECATION")
                audioManager.isSpeakerphoneOn = false
            }
            audioManager.mode = AudioManager.MODE_NORMAL
            abandonVoiceFocus()
            Log.d(TAG, "Restored AudioManager to MODE_NORMAL.")
        } catch (e: Exception) {
            Log.w(TAG, "Could not cleanly restore normal audio mode", e)
        }
    }

    fun isHeadsetConnected(): Boolean {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val commDevice = audioManager.communicationDevice
                if (commDevice != null) {
                    val t = commDevice.type
                    return t == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                        t == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                        t == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                        t == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                        t == AudioDeviceInfo.TYPE_USB_HEADSET
                }
            }
            val outputs = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            outputs.any { device ->
                device.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    device.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    device.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                    device.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    device.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    device.type == AudioDeviceInfo.TYPE_USB_HEADSET
            }
        } catch (e: Exception) {
            Log.w(TAG, "Unable to query headset state", e)
            false
        }
    }

    private fun routeToBestCommunicationDevice() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val devices = audioManager.availableCommunicationDevices
            // Prefer connected Bluetooth/wired headset if present; otherwise route to loudspeaker
            // with full hardware echo cancellation enabled.
            val preferred = devices.firstOrNull {
                it.type == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                    it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                    it.type == AudioDeviceInfo.TYPE_USB_HEADSET
            } ?: devices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }

            if (preferred != null) {
                audioManager.setCommunicationDevice(preferred)
            }
        } else {
            @Suppress("DEPRECATION")
            val hasWiredOrBt = audioManager.isWiredHeadsetOn || audioManager.isBluetoothScoOn || audioManager.isBluetoothA2dpOn
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = !hasWiredOrBt
        }
    }

    private fun requestVoiceFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build()
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(attrs)
                .setAcceptsDelayedFocusGain(false)
                .build()
            focusRequest = req
            audioManager.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            audioManager.requestAudioFocus(
                null,
                AudioManager.STREAM_VOICE_CALL,
                AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE
            )
        }
    }

    private fun abandonVoiceFocus() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            focusRequest?.let { audioManager.abandonAudioFocusRequest(it) }
            focusRequest = null
        } else {
            @Suppress("DEPRECATION")
            audioManager.abandonAudioFocus(null)
        }
    }
}
