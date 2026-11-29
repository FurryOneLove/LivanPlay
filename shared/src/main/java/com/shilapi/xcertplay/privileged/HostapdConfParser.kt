package com.shilapi.xcertplay.privileged

/**
 * `hostapd_ap0.conf` written by the vendor Wi-Fi HAL. `ssid2=` (hex or quoted) wins over `ssid=`.
 * A network that only has `wpa_psk=` (the 64-digit hash) is secured with an unknown password.
 */
object HostapdConfParser {
    fun parse(text: String): HotspotConfig? {
        val values = HashMap<String, String>()
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val eq = line.indexOf('=')
            if (eq <= 0) continue
            values.putIfAbsent(line.substring(0, eq).trim(), line.substring(eq + 1).trim())
        }
        val ssid = values["ssid2"]?.let(::decodeSsid2) ?: values["ssid"]?.takeIf { it.isNotEmpty() } ?: return null
        val passphrase = values["wpa_passphrase"]
        val secured = passphrase != null || values.containsKey("wpa_psk") || values["wpa_key_mgmt"]?.contains("PSK") == true
        val channel = values["channel"]?.toIntOrNull() ?: 0
        val band = when (values["hw_mode"]?.lowercase()) {
            "g", "b" -> HotspotConfig.BAND_2_4
            "a" -> HotspotConfig.BAND_5
            else -> null
        }
        return HotspotConfig(
            ssid = ssid,
            passphrase = if (secured) passphrase else "",
            band = band,
            channel = channel,
            hidden = values["ignore_broadcast_ssid"] == "1",
            authType = if (secured) HotspotConfig.AUTH_WPA2_PSK else HotspotConfig.AUTH_NONE,
            source = "hostapd",
        )
    }

    private fun decodeSsid2(value: String): String? {
        val quoted = value.removePrefix("P")
        if (quoted.length >= 2 && quoted.startsWith("\"") && quoted.endsWith("\"")) {
            return quoted.substring(1, quoted.length - 1).takeIf { it.isNotEmpty() }
        }
        if (value.isEmpty() || value.length % 2 != 0 || !value.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            return null
        }
        val bytes = ByteArray(value.length / 2) { value.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
        return String(bytes, Charsets.UTF_8).takeIf { it.isNotEmpty() }
    }
}
