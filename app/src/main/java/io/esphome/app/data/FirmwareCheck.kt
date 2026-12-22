package io.esphome.app.data

/**
 * Which device a firmware file was built for. ESPHome compiles the node's `name:` into the image as a C string
 * (App.pre_setup on ESP8266, the app descriptor on ESP32), so it is found as the name followed by a NUL byte.
 * Compressed images (*.ota.bin.gz) hide it; then the answer is [Verdict.Unknown].
 */
object FirmwareCheck {
    sealed interface Verdict {
        data object Match : Verdict
        data class Other(val name: String) : Verdict
        data object Unknown : Verdict
    }

    fun check(firmware: ByteArray, device: String, known: Collection<String>): Verdict {
        // Longest first, so "esphome-closet" is never taken for a device called "closet".
        val found = (known + device).distinct().sortedByDescending { it.length }.firstOrNull { contains(firmware, it) }
        return when (found) {
            null -> Verdict.Unknown
            device -> Verdict.Match
            else -> Verdict.Other(found)
        }
    }

    private fun isNameChar(b: Byte): Boolean = b.toInt().toChar().let { it.isLetterOrDigit() || it == '-' || it == '_' }

    private fun contains(haystack: ByteArray, name: String): Boolean {
        val needle = name.encodeToByteArray() + 0
        if (needle.size == 1) return false
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            // A whole C string, not the tail of a longer one ("closet" inside "esphome-closet").
            if (i > 0 && isNameChar(haystack[i - 1])) continue
            return true
        }
        return false
    }
}
