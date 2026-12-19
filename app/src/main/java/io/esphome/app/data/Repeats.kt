package io.esphome.app.data

/**
 * Remembers the last outcome per key, so something that fails the same way every round (a probe of an address
 * nobody answers on, a session attempt at the router, an access point out of range) reaches the persisted log
 * once instead of every few seconds: the capped [io.esphome.app.logs.LogBook] would otherwise hold nothing else.
 */
class Repeats(private val capacity: Int = 256) {
    private val last = HashMap<String, String>()

    /** Records [outcome] for [key]; true when it differs from the one recorded before, or none was. */
    @Synchronized
    fun isNew(key: String, outcome: String): Boolean {
        // Addresses come and go with DHCP leases; starting over only costs one repeated line per key.
        if (last.size >= capacity && key !in last) last.clear()
        return last.put(key, outcome) != outcome
    }

    /** Whether an outcome is recorded for [key], i.e. its last try failed. */
    @Synchronized
    fun known(key: String): Boolean = key in last

    /** [key] worked: its next failure is news again. */
    @Synchronized
    fun forget(key: String) {
        last.remove(key)
    }
}
