package io.esphome.app.ui

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import io.esphome.app.data.KnownDevice
import io.esphome.app.data.OtaJob
import io.esphome.app.data.FirmwareCheck
import io.esphome.app.data.Repository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.runtime.rememberCoroutineScope
import io.esphome.app.esphome.EspOta
import java.io.ByteArrayOutputStream
import java.io.IOException

/**
 * "Update firmware": pick a compiled `.bin` (ESPHome's firmware.bin / *.ota.bin) and upload it over native OTA to
 * [host], the address of the device's live session (null when offline).
 */
@Composable
fun FirmwareUpdate(device: KnownDevice, host: String?, defaultPassword: String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var file by remember { mutableStateOf<Uri?>(null) }
    var fileName by remember { mutableStateOf("") }
    var port by remember(device.model) { mutableStateOf((lastPorts[device.name] ?: defaultPort(device.model)).toString()) }
    val password = rememberTextFieldState(defaultPassword)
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
        val running = OtaJob.state.collectAsState().value?.takeIf { it.device == device.name }
        if (host == null && running == null) {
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
        val job by OtaJob.state.collectAsState()
        val mine = job?.takeIf { it.device == device.name }
        var confirmCancel by remember { mutableStateOf(false) }
        var mismatch by remember { mutableStateOf<Pair<String, () -> Unit>?>(null) }
        Button(
            enabled = uri != null && job?.running != true,
            onClick = {
                if (uri == null || host == null) {
                    result = "The device must be online to update it."
                    return@Button
                }
                val target = port.trim().toIntOrNull()?.takeIf { it in 1..MAX_PORT }
                if (target == null) {
                    result = "The OTA port must be a number from 1 to $MAX_PORT."
                    return@Button
                }
                result = null
                lastPorts[device.name] = target
                val ota = EspOta(host, password.text.toString().ifBlank { null }, target)
                scope.launch {
                    val bytes = try {
                        withContext(Dispatchers.IO) { readFirmware(context, uri) }
                    } catch (e: IOException) {
                        result = "Cannot read the file: ${e.message}"
                        return@launch
                    } catch (_: SecurityException) {
                        result = "The file can no longer be read; choose it again."
                        return@launch
                    }
                    val upload: () -> Unit = { OtaJob.start(context, device.name, device.title, ota) { bytes } }
                    when (val v = withContext(Dispatchers.IO) { FirmwareCheck.check(bytes, device.name, Repository.devices.value.keys) }) {
                        FirmwareCheck.Verdict.Match -> upload()
                        is FirmwareCheck.Verdict.Other -> mismatch = "This firmware is for ${v.name}, not ${device.name}. " +
                            "Installing it turns this board into ${v.name}." to upload
                        FirmwareCheck.Verdict.Unknown -> mismatch = "The file does not name ${device.name} (it may be " +
                            "compressed or not an ESPHome firmware), so it cannot be checked." to upload
                    }
                }
            },
        ) { Text("Upload") }
        mismatch?.let { (text, upload) ->
            AlertDialog(
                onDismissRequest = { mismatch = null },
                title = { Text("Wrong firmware?") },
                text = { Text(text) },
                confirmButton = {
                    TextButton(onClick = {
                        mismatch = null
                        upload()
                    }) { Text("Upload anyway") }
                },
                dismissButton = { TextButton(onClick = { mismatch = null }) { Text("Cancel") } },
            )
        }
        if (mine?.running == true) {
            LinearProgressIndicator(progress = { mine.progress }, modifier = Modifier.fillMaxWidth())
            OutlinedButton(onClick = { confirmCancel = true }) { Text("Cancel update") }
        }
        if (confirmCancel) {
            AlertDialog(
                onDismissRequest = { confirmCancel = false },
                title = { Text("Cancel the update?") },
                text = {
                    Text(
                        "Stopping an upload halfway normally leaves the old firmware running, but if it is stopped " +
                            "while the device is writing the last part, the firmware can end up corrupted and the " +
                            "device may need flashing over USB.",
                    )
                },
                confirmButton = {
                    TextButton(onClick = {
                        confirmCancel = false
                        OtaJob.cancel()
                    }) { Text("Stop anyway") }
                },
                dismissButton = { TextButton(onClick = { confirmCancel = false }) { Text("Keep updating") } },
            )
        }
        (mine?.result ?: result)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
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

/** The OTA port last used per device in this process, so a corrected guess sticks for the next upload. */
private val lastPorts = java.util.concurrent.ConcurrentHashMap<String, Int>()

/**
 * ESPHome's default OTA ports: 3232 on ESP32 boards, 8266 elsewhere (ESP8266 and most others). The model is the
 * PlatformIO board name; many ESP32 boards do not say "esp32" in it.
 */
internal fun defaultPort(model: String): Int {
    val m = model.lowercase()
    return if ("esp32" in m || ESP32_BOARDS.any { m.startsWith(it) }) EspOta.DEFAULT_PORT_ESP32 else EspOta.DEFAULT_PORT_ESP8266
}

/** Board name prefixes of common ESP32-family boards without "esp32" in the name. */
private val ESP32_BOARDS = listOf(
    "lolin_s2", "lolin_s3", "lolin_c3", "lolin32", "lolin_d32", "m5stack", "m5stick", "ttgo", "heltec", "nodemcu-32",
    "featheresp", "adafruit_feather_s", "adafruit_qtpy_esp", "seeed_xiao_esp", "wt32", "wemos_d1_mini32", "az-delivery-devkit",
    "upesy_wroom", "dfrobot_beetle_esp", "um_tinys", "um_feathers", "denky", "airm2m_core_esp",
)

private const val MAX_PORT = 65535
private const val MIB = 1024 * 1024
private const val MAX_FIRMWARE = 64 * MIB
private const val READ_BUFFER = 64 * 1024
