package io.esphome.app.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import io.esphome.app.data.Repository
import io.esphome.app.service.GuardService
import io.esphome.app.settings.AppSettings
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val permissions = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {}

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val wanted = buildList {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
            // Android 17 blocks traffic to local devices (the suitcase on the hotspot) without this.
            if (Build.VERSION.SDK_INT >= ANDROID_17) add(ACCESS_LOCAL_NETWORK)
        }.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (wanted.isNotEmpty()) permissions.launch(wanted.toTypedArray())
        Repository.init(this)
        val settings = AppSettings(this)
        lifecycleScope.launch {
            if (settings.current().serviceEnabled) GuardService.start(this@MainActivity)
        }
        setContent {
            EspHomeTheme {
                AppRoot(
                    settings = settings,
                    onGuardChange = { enabled ->
                        lifecycleScope.launch {
                            settings.setServiceEnabled(enabled)
                            if (enabled) GuardService.start(this@MainActivity) else GuardService.stop(this@MainActivity)
                        }
                    },
                )
            }
        }
    }
}

private const val ANDROID_17 = 37
private const val ACCESS_LOCAL_NETWORK = "android.permission.ACCESS_LOCAL_NETWORK"
