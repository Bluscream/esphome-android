package io.esphome.app.ui

import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.esphome.app.data.KnownDevice
import io.esphome.app.esphome.EspOta
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

/** "Update firmware": pick a compiled `.bin` (ESPHome's firmware.bin / *.ota.bin) and upload it over native OTA. */
@Composable
fun FirmwareUpdate(device: KnownDevice, online: Boolean, defaultPassword: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var file by remember { mutableStateOf<Uri?>(null) }
    var fileName by remember { mutableStateOf("") }
    var port by remember(device.model) { mutableStateOf(defaultPort(device.model).toString()) }
    val password = rememberTextFieldState(defaultPassword)
    var progress by remember { mutableFloatStateOf(-1f) }
    var result by remember { mutableStateOf<String?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        file = uri
        fileName = uri?.let { u ->
            // The picker's URIs carry document ids ("msf:6478"); the real name comes from the provider.
            context.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0) else null
            }
        } ?: ""
        result = null
    }
    Section("Update firmware") {
        if (!online || device.lastIp.isBlank()) {
            Text("The device must be online to update it.", style = MaterialTheme.typography.bodySmall)
            return@Section
        }
        Text("Upload a compiled ESPHome firmware (.bin) over the network.", style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { pick.launch(arrayOf("application/octet-stream", "*/*")) }) { Text("Choose .bin") }
            if (fileName.isNotBlank()) Text(fileName, style = MaterialTheme.typography.bodySmall)
        }
        OutlinedSecureTextField(password, Modifier.fillMaxWidth(), label = { Text("OTA password") })
        OutlinedTextField(port, { port = it }, Modifier.fillMaxWidth(), label = { Text("OTA port") }, singleLine = true)
        val uri = file
        Button(
            enabled = uri != null && progress < 0f,
            onClick = {
                if (uri == null) return@Button
                progress = 0f
                result = null
                scope.launch {
                    result = withContext(Dispatchers.IO) {
                        try {
                            val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
                                ?: throw IOException("cannot read the file")
                            EspOta(device.lastIp, password.text.toString().ifBlank { null }, port.toIntOrNull() ?: defaultPort(device.model))
                                .upload(bytes) { p -> progress = p }
                            Log.i(TAG, "OTA to ${device.name} done (${bytes.size} bytes)")
                            "Uploaded. ${device.title} is restarting into the new firmware."
                        } catch (e: IOException) {
                            Log.w(TAG, "OTA to ${device.name} failed", e)
                            "Update failed: ${e.message}"
                        }
                    }
                    progress = -1f
                }
            },
        ) { Text("Upload") }
        if (progress >= 0f) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
        result?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

/** ESPHome's default OTA ports: 3232 on ESP32 boards, 8266 elsewhere (ESP8266 and most others). */
internal fun defaultPort(model: String): Int =
    if (model.contains("esp32", ignoreCase = true)) EspOta.DEFAULT_PORT_ESP32 else EspOta.DEFAULT_PORT_ESP8266

private const val TAG = "ESPHomeOta"
