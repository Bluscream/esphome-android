package io.esphome.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Article
import androidx.compose.material.icons.filled.Dashboard
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.NavigationDrawerItem
import androidx.compose.material3.PermanentDrawerSheet
import androidx.compose.material3.PermanentNavigationDrawer
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.esphome.app.R
import io.esphome.app.data.KnownDevice
import io.esphome.app.data.Repository
import io.esphome.app.service.GuardState
import io.esphome.app.service.Status
import io.esphome.app.settings.AppSettings
import kotlinx.coroutines.launch

/** "overview", "settings", "logs" or "device:<name>". A string so it survives rotation via rememberSaveable. */
private const val OVERVIEW = "overview"
private const val SETTINGS = "settings"
private const val LOGS = "logs"
private const val DEVICE = "device:"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AppRoot(settings: AppSettings, onGuardChange: (Boolean) -> Unit) {
    val status by GuardState.status.collectAsState()
    val devices by Repository.devices.collectAsState()
    val queue by Repository.queue.collectAsState()
    val config by settings.config.collectAsState(initial = null)
    val c = config ?: return
    var screen by rememberSaveable { mutableStateOf(OVERVIEW) }
    if (screen == LOGS && !c.logsTab) screen = OVERVIEW
    BackHandler(enabled = screen != OVERVIEW) { screen = OVERVIEW }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val wide = maxWidth >= WIDE_DP.dp
        val drawerState = rememberDrawerState(DrawerValue.Closed)
        val scope = rememberCoroutineScope()
        val select: (String) -> Unit = {
            screen = it
            scope.launch { drawerState.close() }
        }
        val drawer: @Composable () -> Unit = {
            DrawerContent(status, devices.values, screen, c.logsTab, select)
        }
        val body: @Composable () -> Unit = {
            Scaffold(
                topBar = {
                    TopAppBar(
                        navigationIcon = {
                            if (!wide) {
                                IconButton(onClick = { scope.launch { drawerState.open() } }) {
                                    Icon(Icons.Filled.Menu, contentDescription = "Devices and menu")
                                }
                            }
                        },
                        title = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Image(painterResource(R.drawable.ic_logo), contentDescription = null, Modifier.size(28.dp))
                                Spacer(Modifier.width(10.dp))
                                Text(titleFor(screen, devices), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        },
                    )
                },
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding), contentAlignment = Alignment.TopCenter) {
                    Column(
                        Modifier.widthIn(max = CONTENT_MAX_DP.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        when {
                            screen.startsWith(DEVICE) -> {
                                val d = devices[screen.removePrefix(DEVICE)]
                                if (d == null) screen = OVERVIEW else key(d.name) { DeviceScreen(status, d, queue, c.otaPassword, WebLogin(c.webUser, c.webPassword), (c.ssid to c.password).takeIf { c.ssid.isNotBlank() }, c.apPassword.isNotBlank()) }
                            }
                            screen == SETTINGS -> SettingsTab(c, settings, queue, devices)
                            screen == LOGS -> LogsTab()
                            else -> OverviewScreen(status, c, devices, queue, onGuardChange) { select(DEVICE + it) }
                        }
                    }
                }
            }
        }
        if (wide) {
            PermanentNavigationDrawer(drawerContent = { PermanentDrawerSheet(Modifier.width(DRAWER_DP.dp)) { drawer() } }) { body() }
        } else {
            ModalNavigationDrawer(drawerState = drawerState, drawerContent = { ModalDrawerSheet { drawer() } }) { body() }
        }
    }
}

@Composable
private fun DrawerContent(
    status: Status,
    devices: Collection<KnownDevice>,
    screen: String,
    logsTab: Boolean,
    select: (String) -> Unit,
) {
    Column(Modifier.verticalScroll(rememberScrollState()).padding(12.dp)) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Image(painterResource(R.drawable.ic_logo), contentDescription = null, Modifier.size(32.dp))
            Spacer(Modifier.width(12.dp))
            Text("ESPHome", style = MaterialTheme.typography.titleLarge)
        }
        NavigationDrawerItem(
            label = { Text("Overview") },
            icon = { Icon(Icons.Filled.Dashboard, null) },
            selected = screen == OVERVIEW,
            onClick = { select(OVERVIEW) },
        )
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        Text("Devices", Modifier.padding(start = 16.dp, bottom = 4.dp), style = MaterialTheme.typography.labelLarge)
        if (devices.isEmpty()) {
            Text("None yet", Modifier.padding(16.dp), style = MaterialTheme.typography.bodySmall)
        }
        devices.sortedBy { it.title.lowercase() }.forEach { d ->
            val online = isOnline(status, d)
            NavigationDrawerItem(
                label = {
                    Column {
                        Text(d.title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
                        Text(
                            d.lastIp.ifBlank { "no address yet" },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                icon = { OnlineDot(online) },
                selected = screen == DEVICE + d.name,
                onClick = { select(DEVICE + d.name) },
            )
        }
        HorizontalDivider(Modifier.padding(vertical = 8.dp))
        NavigationDrawerItem(
            label = { Text("Settings") },
            icon = { Icon(Icons.Filled.Settings, null) },
            selected = screen == SETTINGS,
            onClick = { select(SETTINGS) },
        )
        if (logsTab) {
            NavigationDrawerItem(
                label = { Text("Logs") },
                icon = { Icon(Icons.AutoMirrored.Filled.Article, null) },
                selected = screen == LOGS,
                onClick = { select(LOGS) },
            )
        }
    }
}

@Composable
internal fun OnlineDot(online: Boolean) {
    Box(
        Modifier.size(10.dp).clip(CircleShape)
            .background(if (online) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant),
    )
}

internal fun isOnline(status: Status, d: KnownDevice) = status.online(d.name)

private fun titleFor(screen: String, devices: Map<String, KnownDevice>): String = when {
    screen.startsWith(DEVICE) -> devices[screen.removePrefix(DEVICE)]?.title ?: "ESPHome"
    screen == SETTINGS -> "Settings"
    screen == LOGS -> "Logs"
    else -> "ESPHome"
}

private const val WIDE_DP = 840
private const val CONTENT_MAX_DP = 720
private const val DRAWER_DP = 300
