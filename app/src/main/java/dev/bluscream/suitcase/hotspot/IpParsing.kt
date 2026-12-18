package dev.bluscream.suitcase.hotspot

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

    private val ADDR = Regex("""^\d+:\s+(\S+)\s+inet\s+(\d+\.\d+\.\d+\.\d+)/(\d+)""")
    private val NEIGH = Regex("""^(\d+\.\d+\.\d+\.\d+)\s+(?:dev\s+\S+\s+)?lladdr\s+([0-9a-fA-F:]{17})\s+(?:router\s+)?(\w+)""")
}
