package com.ridermesh.lab.audio

import android.annotation.TargetApi
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRouting
import android.media.AudioTrack
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** Created on the playback worker only on Android 12+. Route checks use actual
 * capture and playback devices. Send no voice until both paths are confirmed. */
@TargetApi(31)
internal class HelmetRoute(private val manager: AudioManager) {
    private var deviceId = -1
    private var listener: AudioRouting.OnRoutingChangedListener? = null
    private var managerListener: AudioManager.OnCommunicationDeviceChangedListener? = null
    private var rec: AudioRecord? = null
    private var track: AudioTrack? = null
    @Volatile private var watching = false
    private val deadline = SystemClock.elapsedRealtime() + 30_000L

    private fun isHeadset(info: AudioDeviceInfo?) =
        info?.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || info?.type == AudioDeviceInfo.TYPE_BLE_HEADSET

    fun select() {
        val devices = manager.availableCommunicationDevices.filter { isHeadset(it) }
        check(devices.isNotEmpty()) { "No call headset. Connect the helmet in Bluetooth settings and enable calls." }
        check(devices.size == 1) { "Several call headsets found. Disconnect the others and retry." }
        val selected = devices.single()
        deviceId = selected.id
        check(manager.setCommunicationDevice(selected)) { "Android declined the headset route. Reconnect the helmet." }
    }

    fun awaitSelection(live: () -> Boolean) {
        while (live() && manager.communicationDevice?.id != deviceId) {
            check(SystemClock.elapsedRealtime() < deadline) { "Headset route timed out. Check Bluetooth calls." }
            Thread.sleep(50)
        }
        check(live()) { "Voice stopped" }
    }

    private fun active(input: AudioRecord, output: AudioTrack): Boolean {
        val mic = input.routedDevice
        val speaker = output.routedDevice
        return isHeadset(mic) && isHeadset(speaker) && speaker?.id == deviceId &&
            manager.communicationDevice?.id == deviceId
    }

    fun confirm(input: AudioRecord, output: AudioTrack, live: () -> Boolean, lost: () -> Unit) {
        val zero = ShortArray(NativeOpus.FRAME_SAMPLES)
        val discarded = ShortArray(zero.size)
        var stable = 0
        while (live() && stable < 3) {
            check(SystemClock.elapsedRealtime() < deadline) { "Could not verify both helmet microphone and speaker." }
            check(output.write(zero, 0, zero.size, AudioTrack.WRITE_NON_BLOCKING) >= 0) { "Headset playback unavailable" }
            val n = input.read(discarded, 0, discarded.size, AudioRecord.READ_NON_BLOCKING)
            check(n >= 0) { "Headset microphone unavailable" }
            // Some Bluetooth stacks deliver microphone samples in bursts.
            if (!active(input, output)) stable = 0 else if (n > 0) stable++
            Thread.sleep(20)
        }
        check(live()) { "Voice stopped" }
        rec = input
        track = output
        val handler = Handler(Looper.getMainLooper())
        val routing = AudioRouting.OnRoutingChangedListener {
            if (watching && !runCatching { active(input, output) }.getOrDefault(false)) lost()
        }
        listener = routing
        input.addOnRoutingChangedListener(routing, handler)
        output.addOnRoutingChangedListener(routing, handler)
        val communication = AudioManager.OnCommunicationDeviceChangedListener { device ->
            if (watching && device?.id != deviceId) lost()
        }
        managerListener = communication
        manager.addOnCommunicationDeviceChangedListener(java.util.concurrent.Executor { handler.post(it) }, communication)
        watching = true
        check(active(input, output)) { "Headset route changed during startup" }
    }

    fun verify(input: AudioRecord, output: AudioTrack) {
        check(active(input, output)) { "Helmet route lost. Reconnect the headset and restart voice." }
    }

    fun release() {
        watching = false
        listener?.let { callback ->
            runCatching { rec?.removeOnRoutingChangedListener(callback) }
            runCatching { track?.removeOnRoutingChangedListener(callback) }
        }
        managerListener?.let { callback -> runCatching { manager.removeOnCommunicationDeviceChangedListener(callback) } }
    }
}
