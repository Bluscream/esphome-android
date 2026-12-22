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
        if (contains(firmware, device)) return Verdict.Match
        val other = known.filter { it != device }.sortedByDescending { it.length }.firstOrNull { contains(firmware, it) }
        return if (other != null) Verdict.Other(other) else Verdict.Unknown
    }

    private fun contains(haystack: ByteArray, name: String): Boolean {
        val needle = name.encodeToByteArray() + 0
        if (needle.size == 1) return false
        outer@ for (i in 0..haystack.size - needle.size) {
            for (j in needle.indices) if (haystack[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }
}
