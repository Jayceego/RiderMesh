package com.ridermesh.lab

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import com.google.android.gms.common.GoogleApiAvailability
import com.ridermesh.lab.ui.LabModel
import com.ridermesh.lab.ui.LabScreen

class MainActivity : ComponentActivity() {
    private val model by viewModels<LabModel>()
    private var pendingRole: String? = null
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        val role = pendingRole
        pendingRole = null
        if (role != null && requiredPermissions().all { checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }) model.startRole(role)
        else model.error("Nearby permissions denied. Review app permissions in Settings.")
    }

    private fun requiredPermissions(): List<String> = buildList {
        if (Build.VERSION.SDK_INT <= 32) add(Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT in 29..32) add(Manifest.permission.ACCESS_FINE_LOCATION)
        if (Build.VERSION.SDK_INT >= 31) {
            add(Manifest.permission.BLUETOOTH_SCAN)
            add(Manifest.permission.BLUETOOTH_CONNECT)
            add(Manifest.permission.BLUETOOTH_ADVERTISE)
        }
        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.NEARBY_WIFI_DEVICES)
    }
    private fun startRole(role: String) {
        val availability = GoogleApiAvailability.getInstance()
        val result = availability.isGooglePlayServicesAvailable(this)
        if (result != 0) {
            model.error("Google Play services unavailable: $result")
            if (availability.isUserResolvableError(result)) availability.getErrorDialog(this, result, 1)?.show()
            return
        }
        val missing = requiredPermissions().filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) model.startRole(role)
        else { pendingRole = role; permissions.launch(missing.toTypedArray()) }
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { LabScreen(model, ::startRole) {
            val intent = Intent(Intent.ACTION_SEND).apply {
                type = "text/plain"; putExtra(Intent.EXTRA_TEXT, model.report())
            }
            startActivity(Intent.createChooser(intent, "Share diagnostic report"))
        } }
    }
    override fun onResume() { super.onResume(); model.note("Activity resumed") }
    override fun onPause() { model.note("Activity paused / possibly screen locked"); super.onPause() }
}
