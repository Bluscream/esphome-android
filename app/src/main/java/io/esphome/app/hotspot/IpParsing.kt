package io.esphome.app.hotspot

import java.net.Inet4Address
import java.net.InetAddress

/** A device seen on the hotspot (from the kernel neighbour table). */
data class HotspotClient(val ip: String, val mac: String, val state: String) {
    /** Espressif's MAC prefixes, so ESP boards stand out even before their name is probed. */
    val looksLikeEsp: Boolean get() = ESPRESSIF_OUIS.any { mac.uppercase().startsWith(it) }

    private companion object {
        val ESPRESSIF_OUIS = listOf(
            "EC:64:C9", "B0:CB:D8", "08:F9:E0", "E8:9F:6D", "A4:CF:12", "F4:CF:A2", "24:0A:C4", "30:AE:A4",
            "84:F3:EB", "BC:DD:C2", "C8:2B:96", "DC:4F:22", "48:3F:DA", "5C:CF:7F", "60:01:94", "A0:20:A6",
            "3C:71:BF", "7C:9E:BD", "8C:AA:B5", "94:B9:7E", "C4:4F:33", "CC:50:E3", "E0:98:06", "34:94:54",
        )
    }
}

object IpParsing {
    /** Parses `ip -4 -o addr show` lines: `4: wlan2    inet 10.42.93.201/24 brd 10.42.93.255 scope global wlan2`. */
    fun addresses(output: String): List<LocalNet> = output.lineSequence().mapNotNull { line ->
        val m = ADDR.find(line) ?: return@mapNotNull null
        val (iface, ip, prefix) = m.destructured
        val address = InetAddress.getByName(ip) as? Inet4Address ?: return@mapNotNull null
        LocalNet(iface.substringBefore('@'), address, prefix.toInt())
    }.toList()

    /** Parses `ip neigh show dev X` lines: `10.42.93.50 lladdr aa:bb:cc:dd:ee:ff REACHABLE`; drops failed entries. */
    fun neighbours(output: String): List<HotspotClient> = output.lineSequence().mapNotNull { line ->
        val m = NEIGH.find(line.trim()) ?: return@mapNotNull null
        val (ip, mac, state) = m.destructured
        if (state == "FAILED" || state == "INCOMPLETE") null else HotspotClient(ip, mac.uppercase(), state)
    }.toList()

    /** The four bytes of a dotted IPv4 literal; null for anything else (never a DNS lookup). */
    fun ipv4(host: String): ByteArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val bytes = parts.map { it.toIntOrNull()?.takeIf { v -> v in 0..255 && it.length in 1..3 } ?: return null }
        return ByteArray(4) { bytes[it].toByte() }
    }

    /** Whether [a] and [b] (4-byte IPv4) share the first [prefix] bits. */
    /** RFC 1918 private IPv4: 10/8, 172.16/12, 192.168/16. */
    fun isPrivate(ip: ByteArray): Boolean {
        val a = ip[0].toInt() and 0xFF
        val b = ip[1].toInt() and 0xFF
        return a == 10 || a == 172 && b in 16..31 || a == 192 && b == 168
    }

    fun sameSubnet(a: ByteArray, b: ByteArray, prefix: Int): Boolean {
        if (a.size != 4 || b.size != 4 || prefix !in 0..32) return false
        val mask = if (prefix == 0) 0 else -1 shl (32 - prefix)
        fun int(x: ByteArray) = x.fold(0) { acc, byte -> (acc shl 8) or (byte.toInt() and 0xFF) }
        return int(a) and mask == int(b) and mask
    }

    private val ADDR = Regex("""^\d+:\s+(\S+)\s+inet\s+(\d+\.\d+\.\d+\.\d+)/(\d+)""")
    private val NEIGH = Regex("""^(\d+\.\d+\.\d+\.\d+)\s+(?:dev\s+\S+\s+)?lladdr\s+([0-9a-fA-F:]{17})\s+(?:router\s+)?(\w+)""")
}
