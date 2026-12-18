package dev.bluscream.suitcase.service

/**
 * Remembers which hotspot clients are ESPHome devices, per MAC, so each is probed once and not on every check.
 * A client that did not answer is asked again a few times, because an ESP is on the Wi-Fi seconds before its API
 * listens; after that it is taken for something else. Clients that leave are forgotten and probed afresh on return.
 */
class ProbeCache(private val maxMisses: Int = DEFAULT_MAX_MISSES) {
    private val names = HashMap<String, String>()
    private val misses = HashMap<String, Int>()

    fun name(mac: String): String? = names[mac]

    fun shouldProbe(mac: String): Boolean = mac !in names && (misses[mac] ?: 0) < maxMisses

    fun record(mac: String, name: String?) {
        if (name != null) {
            names[mac] = name
            misses.remove(mac)
        } else {
            misses[mac] = (misses[mac] ?: 0) + 1
        }
    }

    /** Drops everything about clients that are no longer in [present]. */
    fun retain(present: Set<String>) {
        names.keys.retainAll(present)
        misses.keys.retainAll(present)
    }

    private companion object {
        const val DEFAULT_MAX_MISSES = 3
    }
}
