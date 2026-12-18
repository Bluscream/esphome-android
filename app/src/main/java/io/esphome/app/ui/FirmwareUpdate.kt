package io.esphome.app.ui

import android.content.Context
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
import java.io.ByteArrayOutputStream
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
                            val target = port.trim().toIntOrNull()?.takeIf { it in 1..MAX_PORT }
                                ?: throw IOException("the OTA port must be a number from 1 to $MAX_PORT")
                            val bytes = readFirmware(context, uri)
                            EspOta(device.lastIp, password.text.toString().ifBlank { null }, target).upload(bytes) { p -> progress = p }
                            Log.i(TAG, "OTA to ${device.name} done (${bytes.size} bytes)")
                            "Uploaded. ${device.title} is restarting into the new firmware."
                        } catch (e: IOException) {
                            Log.w(TAG, "OTA to ${device.name} failed", e)
                            "Update failed: ${e.message}"
                        } catch (e: SecurityException) {
                            // The picker's read grant is gone (e.g. the app was restarted since the file was chosen).
                            Log.w(TAG, "OTA to ${device.name}: file not readable", e)
                            "Update failed: the file can no longer be read; choose it again."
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

/** Reads the picked file, refusing anything too large to be firmware before it exhausts the heap. */
private fun readFirmware(context: Context, uri: Uri): ByteArray {
    val stream = context.contentResolver.openInputStream(uri) ?: throw IOException("cannot read the file")
    return stream.use { input ->
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(READ_BUFFER)
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
            if (out.size() > MAX_FIRMWARE) throw IOException("the file is over ${MAX_FIRMWARE / MIB} MB, too large for firmware")
        }
        out.toByteArray()
    }
}

/** ESPHome's default OTA ports: 3232 on ESP32 boards, 8266 elsewhere (ESP8266 and most others). */
internal fun defaultPort(model: String): Int =
    if (model.contains("esp32", ignoreCase = true)) EspOta.DEFAULT_PORT_ESP32 else EspOta.DEFAULT_PORT_ESP8266

private const val TAG = "ESPHomeOta"
private const val MAX_PORT = 65535
private const val MIB = 1024 * 1024
private const val MAX_FIRMWARE = 64 * MIB
private const val READ_BUFFER = 64 * 1024
