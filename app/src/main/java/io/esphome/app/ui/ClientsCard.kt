package io.esphome.app.ui

import io.esphome.app.hotspot.Hotspot.Companion.MIN_WPA2_LEN
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import io.esphome.app.service.Status
import io.esphome.app.settings.Config

/** Who is on the hotspot, plus a QR code so more devices can join it. */
@Composable
fun ClientsCard(status: Status, config: Config) {
    var showQr by remember { mutableStateOf(false) }
    Section("On the hotspot (${status.clients.size})") {
        if (status.clients.isEmpty()) {
            Text("No devices connected yet.", style = MaterialTheme.typography.bodySmall)
        }
        status.clients.sortedWith(compareBy({ it.espName == null }, { it.client.ip })).forEach { c ->
            Row(Modifier.fillMaxWidth()) {
                Column(Modifier.weight(1f)) {
                    val title = c.espName ?: if (c.client.looksLikeEsp) "ESP device" else "Device"
                    Text(title, fontWeight = if (c.espName != null) FontWeight.Bold else FontWeight.Normal)
                    Text("${c.client.ip} · ${c.client.mac}", style = MaterialTheme.typography.bodySmall)
                }
                Text(c.client.state.lowercase(), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (config.password.length >= MIN_WPA2_LEN) {
            TextButton(onClick = { showQr = !showQr }) { Text(if (showQr) "Hide join code" else "Show join code") }
            if (showQr) {
                WifiQr(config.ssid, config.password)
                Text("Scan with another device's camera to join ${config.ssid}.", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun WifiQr(ssid: String, password: String) {
    val matrix = remember(ssid, password) { wifiQrMatrix(ssid, password) }
    Canvas(Modifier.size(QR_SIZE.dp).background(Color.White).padding(QUIET_ZONE.dp)) {
        val cell = size.width / matrix.width
        for (y in 0 until matrix.height) {
            for (x in 0 until matrix.width) {
                if (matrix[x, y]) drawRect(Color.Black, Offset(x * cell, y * cell), Size(cell, cell))
            }
        }
    }
}

/** Standard Wi-Fi join QR (`WIFI:T:WPA;S:…;P:…;;`), as Android and iOS cameras understand it. */
internal fun wifiQrPayload(ssid: String, password: String): String {
    fun esc(v: String) = v.replace(Regex("""([\\;,":])"""), """\\$1""")
    return "WIFI:T:WPA;S:${esc(ssid)};P:${esc(password)};;"
}

private fun wifiQrMatrix(ssid: String, password: String): BitMatrix =
    QRCodeWriter().encode(wifiQrPayload(ssid, password), BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))

private const val QR_SIZE = 220
private const val QUIET_ZONE = 12
