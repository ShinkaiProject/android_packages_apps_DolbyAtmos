/*
 * SPDX-FileCopyrightText: 2026 kenway214
 * SPDX-License-Identifier: Apache-2.0
 */

package co.aospa.dolby

import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Handler
import android.os.IBinder
import androidx.preference.PreferenceManager
import co.aospa.dolby.DolbyConstants.Companion.PREF_DEVICE_STATE_MEMORY
import co.aospa.dolby.DolbyConstants.Companion.PREF_ENABLE
import co.aospa.dolby.DolbyConstants.Companion.dlog

class DolbyEffectService : Service() {

    private val audioManager by lazy { getSystemService(AudioManager::class.java)!! }
    private val handler = Handler()
    private val controller by lazy { DolbyController.getInstance(this) }
    private val deviceStateManager by lazy { DeviceStateManager(this) }
    private var previousActiveDevice: AudioDeviceInfo? = null
    private var callbacksRegistered = false
    private val prefs by lazy { PreferenceManager.getDefaultSharedPreferences(this) }
    private val isDolbyEnabled: Boolean
        get() = prefs.getBoolean(PREF_ENABLE, true)

    private val isDeviceStateMemoryEnabled: Boolean
        get() = prefs.getBoolean(PREF_DEVICE_STATE_MEMORY, false)

    private val audioDeviceCallback =
        object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<AudioDeviceInfo>) {
                dlog(TAG, "Devices added: ${addedDevices.map { it.productName }}")
                handleDeviceChange()
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<AudioDeviceInfo>) {
                dlog(TAG, "Devices removed: ${removedDevices.map { it.productName }}")
                handleDeviceChange()
            }
        }

    private val playbackCallback =
        object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: List<AudioPlaybackConfiguration>) {
                val isPlaying =
                    configs.any {
                        it.playerState == AudioPlaybackConfiguration.PLAYER_STATE_STARTED
                    }
                if (isDolbyEnabled && isPlaying) {
                    controller.restoreCurrentProfile()
                }
            }
        }

    private fun handleDeviceChange() {
        if (!isDolbyEnabled) return
        val newDevice = getCurrentOutputDevice()
        val newKey = newDevice?.let(deviceStateManager::deviceKey)
        val oldKey = previousActiveDevice?.let(deviceStateManager::deviceKey)
        if (newKey == oldKey) return
        previousActiveDevice = newDevice

        if (isDeviceStateMemoryEnabled) {
            oldKey?.let { deviceStateManager.saveSnapshot(it, controller) }
            if (newKey != null && deviceStateManager.restoreSnapshot(newKey, controller)) return
        }
        controller.restoreCurrentProfile()
    }

    private fun getCurrentOutputDevice(): AudioDeviceInfo? {
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)

        val priorityOrder =
            listOf(
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_BLE_BROADCAST,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            )

        for (type in priorityOrder) {
            devices.firstOrNull { it.type == type }?.let {
                return it
            }
        }
        return devices.firstOrNull()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!isDolbyEnabled) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (!callbacksRegistered) {
            controller.restoreEnabledEffect()
            previousActiveDevice = getCurrentOutputDevice()
            val restored = isDeviceStateMemoryEnabled && previousActiveDevice?.let { device ->
                deviceStateManager.restoreSnapshot(
                    deviceStateManager.deviceKey(device), controller, restoreEnabled = false,
                )
            } == true
            if (!restored) controller.restoreCurrentProfile()
            audioManager.registerAudioDeviceCallback(audioDeviceCallback, handler)
            audioManager.registerAudioPlaybackCallback(playbackCallback, handler)
            callbacksRegistered = true
        }
        return START_STICKY
    }

    override fun onDestroy() {
        if (callbacksRegistered) {
            audioManager.unregisterAudioDeviceCallback(audioDeviceCallback)
            audioManager.unregisterAudioPlaybackCallback(playbackCallback)
            if (isDeviceStateMemoryEnabled) {
                previousActiveDevice?.let { device ->
                    deviceStateManager.saveSnapshot(deviceStateManager.deviceKey(device), controller)
                }
            }
        }
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "DolbyEffectService"

        fun start(context: Context) {
            val intent = Intent(context, DolbyEffectService::class.java)
            context.startService(intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, DolbyEffectService::class.java)
            context.stopService(intent)
        }
    }
}
