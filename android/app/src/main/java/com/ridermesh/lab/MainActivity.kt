package com.ridermesh.lab

import android.Manifest
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import com.google.android.gms.common.GoogleApiAvailability
import com.ridermesh.lab.session.LabSession
import com.ridermesh.lab.session.LabSessionService
import com.ridermesh.lab.ui.LabScreen

class MainActivity : ComponentActivity() {
    private val model by lazy { LabSession.model(application) }
    private var pendingRole: String? = null

    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val role = pendingRole
        pendingRole = null
        refreshReadiness()
        val denied = missingRuntimePermissions()
        if (denied.isNotEmpty()) {
            model.error("Nearby permission denied: ${denied.joinToString { it.substringAfterLast('.') }}. Open App permissions and allow Nearby devices; on older Android also allow Location.")
        } else if (role != null) startRole(role, askPermissions = false)
    }

    private val microphone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) startVoice(askPermission = false)
        else model.voiceError("Microphone permission denied. Allow it in App permissions and retry.")
    }

    private fun startVoice(askPermission: Boolean = true) {
        if (!model.foregroundActive || model.connectedPeer == null || !model.pointToPoint ||
            model.running || model.voiceBusy) return
        if (Build.VERSION.SDK_INT < 29) {
            model.voiceError("Voice requires Android 10 or later")
            return
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            if (askPermission) microphone.launch(Manifest.permission.RECORD_AUDIO)
            else model.voiceError("Microphone permission required")
            return
        }
        // Android 14+: microphone foreground-service promotion must be requested
        // from the visible Activity, never as a result of remote traffic.
        try {
            startForegroundService(Intent(this, LabSessionService::class.java)
                .setAction(LabSessionService.ACTION_START_VOICE))
        } catch (e: Exception) {
            model.voiceError("Voice service could not start: ${e.message}")
        }
    }

    // Optional notification permission is not a prerequisite for foreground service startup.
    private val notifications = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        model.note("Notification permission: " + if (it) "granted" else "not granted")
        model.saveReport()
    }

    private fun runtimePermissions(): List<String> = buildList {
        if (Build.VERSION.SDK_INT <= 32) add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT in 29..32) add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
            add(Manifest.permission.BLUETOOTH_ADVERTISE)
        }
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
    }

    private fun manifestPermissions(): List<String> = buildList {
        add(Manifest.permission.INTERNET)
        add(Manifest.permission.ACCESS_NETWORK_STATE)
        add(Manifest.permission.ACCESS_WIFI_STATE)
        add(Manifest.permission.CHANGE_WIFI_STATE)
        add(Manifest.permission.FOREGROUND_SERVICE)
        add(Manifest.permission.WAKE_LOCK)
        if (Build.VERSION.SDK_INT >= 34) add(Manifest.permission.FOREGROUND_SERVICE_CONNECTED_DEVICE)
        if (Build.VERSION.SDK_INT <= 30) {
            add(Manifest.permission.BLUETOOTH)
            add(Manifest.permission.BLUETOOTH_ADMIN)
        }
    }

    private fun missingRuntimePermissions() = runtimePermissions().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

    private data class Readiness(val summary: String, val blockers: List<String>, val playStatus: Int)

    @Suppress("MissingPermission", "DEPRECATION")
    private fun readReadiness(): Readiness {
        val blockers = mutableListOf<String>()
        val missingManifest = manifestPermissions().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        val denied = missingRuntimePermissions()
        if (missingManifest.isNotEmpty()) blockers += "App manifest missing: ${missingManifest.joinToString { it.substringAfterLast('.') }}. Install the corrected APK."
        if (denied.isNotEmpty()) blockers += "Allow ${denied.joinToString { it.substringAfterLast('.') }} in App permissions."

        val playStatus = GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(this)
        val playVersion = runCatching { packageManager.getPackageInfo("com.google.android.gms", 0).versionName }.getOrNull() ?: "unknown"
        if (playStatus != 0) blockers += "Google Play services is unavailable (status $playStatus). Update or enable it."

        val bluetooth = runCatching { getSystemService(BluetoothManager::class.java)?.adapter }.getOrNull()
        val bluetoothEnabled = if (Build.VERSION.SDK_INT >= 31 && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) null
            else runCatching { bluetooth?.isEnabled }.getOrNull()
        val bleDeclared = packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)
        val wifiEnabled = runCatching { applicationContext.getSystemService(WifiManager::class.java)?.isWifiEnabled }.getOrNull()
        val locationEnabled = runCatching { getSystemService(LocationManager::class.java)?.isLocationEnabled }.getOrNull()
        val airplaneMode = runCatching { Settings.Global.getInt(contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1 }.getOrNull()
        if (bluetooth == null) blockers += "Bluetooth adapter not available on this phone."
        else if (bluetoothEnabled == false) blockers += "Turn Bluetooth ON in phone settings."
        else if (bluetoothEnabled == null && denied.isEmpty()) blockers += "Cannot read Bluetooth state. Check phone settings."
        if (wifiEnabled == false) blockers += "Turn Wi-Fi ON. Internet or a connected Wi-Fi network is not required."
        else if (wifiEnabled == null) blockers += "Cannot read Wi-Fi state. Check phone settings."
        if (Build.VERSION.SDK_INT <= 32 && locationEnabled != true) blockers += "On this Android version, turn Location ON for discovery."

        fun state(value: Boolean?) = when (value) { true -> "ON"; false -> "OFF"; null -> "unknown" }
        val summary = "Bluetooth: ${state(bluetoothEnabled)} · Wi-Fi: ${state(wifiEnabled)}\n" +
            "Location: ${state(locationEnabled)} · Airplane mode: ${state(airplaneMode)}\n" +
            "BLE feature: ${if (bleDeclared) "declared" else "not declared"} · Nearby permissions: ${if (denied.isEmpty() && missingManifest.isEmpty()) "granted" else "missing ${denied.size + missingManifest.size}"}\n" +
            "Play services: ${if (playStatus == 0) "available" else "status $playStatus"} ($playVersion)"
        return Readiness(summary, blockers, playStatus)
    }

    private fun refreshReadiness(): Readiness {
        val r = readReadiness()
        model.updateReadiness(r.summary, r.blockers)
        return r
    }

    private fun startRole(role: String, askPermissions: Boolean = true) {
        if (!model.canStart || pendingRole != null) return
        val readiness = refreshReadiness()
        if (readiness.playStatus != 0) {
            model.error("Google Play services unavailable. Open Play Store and update it, then retry.")
            val availability = GoogleApiAvailability.getInstance()
            if (availability.isUserResolvableError(readiness.playStatus))
                availability.getErrorDialog(this, readiness.playStatus, 1)?.show()
            return
        }
        val missingNormal = manifestPermissions().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missingNormal.isNotEmpty()) {
            model.error("Required manifest permissions missing: ${missingNormal.joinToString { it.substringAfterLast('.') }}.")
            return
        }
        val denied = missingRuntimePermissions()
        if (denied.isNotEmpty() && askPermissions) {
            pendingRole = role
            permissions.launch(denied.toTypedArray())
            return
        }
        if (readiness.blockers.isNotEmpty()) {
            model.error(readiness.blockers.joinToString("\n"))
            return
        }
        model.note("Radio preflight passed for $role")
        try {
            startForegroundService(Intent(this, LabSessionService::class.java).putExtra(LabSessionService.EXTRA_ROLE, role))
        } catch (e: Exception) {
            model.error("Could not start foreground service: " + e.message)
        }
    }

    private fun openSettings(which: String) {
        val intent = when (which) {
            "Bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            "Wi-Fi" -> Intent(Settings.ACTION_WIFI_SETTINGS)
            "Location" -> Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS)
            "Battery" -> Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
            "Notifications" -> {
                if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                    return
                }
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            }
            else -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))
        }
        runCatching { startActivity(intent) }.onFailure {
            model.note("Unable to open $which settings; open Settings manually")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingRole = savedInstanceState?.getString("pendingRole")
        setContent {
            LabScreen(
                m = model,
                startRole = { startRole(it) },
                startVoice = { startVoice() },
                refresh = { refreshReadiness() },
                openSettings = ::openSettings,
                share = {
                    refreshReadiness()
                    model.requestReport { text ->
                        if (!isFinishing && !isDestroyed) {
                            val intent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"; putExtra(Intent.EXTRA_TEXT, text)
                            }
                            startActivity(Intent.createChooser(intent, "Share diagnostic report"))
                        }
                    }
                }
            )
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("pendingRole", pendingRole)
        super.onSaveInstanceState(outState)
    }
    override fun onResume() {
        super.onResume()
        refreshReadiness()
        model.note("Activity resumed")
        model.saveReport()
    }
    override fun onPause() { model.note("Activity paused / possibly screen locked"); model.saveReport(); super.onPause() }
}
