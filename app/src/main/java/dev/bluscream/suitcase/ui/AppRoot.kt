package dev.bluscream.suitcase.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import dev.bluscream.suitcase.data.Repository
import dev.bluscream.suitcase.service.GuardState
import dev.bluscream.suitcase.settings.AppSettings

private enum class Tab(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Filled.Home),
    DEVICES("Devices", Icons.AutoMirrored.Filled.List),
    SETTINGS("Settings", Icons.Filled.Settings),
    LOGS("Logs", Icons.Filled.Build),
}

@Composable
fun AppRoot(settings: AppSettings, onGuardChange: (Boolean) -> Unit) {
    val status by GuardState.status.collectAsState()
    val devices by Repository.devices.collectAsState()
    val queue by Repository.queue.collectAsState()
    val config by settings.config.collectAsState(initial = null)
    var tab by rememberSaveable { mutableStateOf(Tab.HOME) }
    var openDevice by rememberSaveable { mutableStateOf<String?>(null) }
    val c = config
    val tabs = Tab.entries.filter { it != Tab.LOGS || c?.logsTab == true }
    if (tab !in tabs) tab = Tab.HOME
    BackHandler(enabled = openDevice != null) { openDevice = null }
    Scaffold(
        bottomBar = {
            NavigationBar {
                tabs.forEach { t ->
                    NavigationBarItem(
                        selected = tab == t,
                        onClick = {
                            tab = t
                            if (t != Tab.DEVICES) openDevice = null
                        },
                        icon = { Icon(t.icon, contentDescription = t.label) },
                        label = { Text(t.label) },
                    )
                }
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text("Suitcase Guard", style = MaterialTheme.typography.headlineMedium)
            if (c == null) return@Column
            when (tab) {
                Tab.HOME -> HomeTab(status, c, devices, queue, onGuardChange)
                Tab.DEVICES -> {
                    val selected = openDevice?.let { devices[it] }
                    if (selected != null) {
                        DeviceDetail(status, selected, queue) { openDevice = null }
                    } else {
                        DevicesTab(status, devices, c.deviceName) { openDevice = it }
                    }
                }
                Tab.SETTINGS -> SettingsTab(c, settings, queue)
                Tab.LOGS -> LogsTab()
            }
        }
    }
}
