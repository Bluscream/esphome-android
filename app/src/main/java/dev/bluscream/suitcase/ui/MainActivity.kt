package dev.bluscream.suitcase.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.lifecycle.lifecycleScope
import dev.bluscream.suitcase.data.Repository
import dev.bluscream.suitcase.service.GuardService
import dev.bluscream.suitcase.settings.AppSettings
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
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()) {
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
