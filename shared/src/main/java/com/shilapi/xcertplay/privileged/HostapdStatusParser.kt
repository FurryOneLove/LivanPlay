package com.shilapi.xcertplay.privileged

/** The running access point as the vendor hostapd reports it (`hostapd_cli -i ap0 status`). Null fields are unknown. */
data class ApStatus(
    val frequencyMhz: Int?,
    val channel: Int?,
    val bssid: String?,
    val ssid: String?,
    val clients: Int?,
)

/**
 * Reads `hostapd_cli status`: `freq=5180`, `channel=36`, `bssid[0]=02:00:00:00:00:01`,
 * `ssid[0]=GEELY_000000`, `num_sta[0]=0` (plus keys such as `ieee80211n` it does not need).
 * Per-BSS keys carry an index; the first BSS names the network, the clients are summed over all.
 */
object HostapdStatusParser {
    private val line = Regex("^\\s*([A-Za-z0-9_]+)(?:\\[(\\d+)])?=(.*)$")

    fun parse(text: String): ApStatus? {
        var frequency: Int? = null
        var channel: Int? = null
        var bssid: String? = null
        var ssid: String? = null
        val clients = sortedMapOf<Int, Int>()
        for (raw in text.lineSequence()) {
            val match = line.find(raw.trimEnd('\r')) ?: continue
            val index = match.groupValues[2].toIntOrNull() ?: 0
            val value = match.groupValues[3]
            when (match.groupValues[1]) {
                "freq" -> frequency = value.trim().toIntOrNull()?.takeIf { it > 0 }
                "channel" -> channel = value.trim().toIntOrNull()?.takeIf { it > 0 }
                "bssid" -> if (index == 0) bssid = value.trim().lowercase().takeIf(::isMac)
                "ssid" -> if (index == 0) ssid = value.takeIf { it.isNotEmpty() }
                "num_sta" -> value.trim().toIntOrNull()?.let { clients[index] = it }
            }
        }
        if (frequency == null && channel == null && bssid == null && clients.isEmpty()) return null
        return ApStatus(frequency, channel, bssid, ssid, clients.values.takeIf { it.isNotEmpty() }?.sum())
    }

    private fun isMac(value: String): Boolean = Regex("([0-9a-f]{2}:){5}[0-9a-f]{2}").matches(value)
}
