package com.shilapi.xcertplay.privileged

import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.io.IOException

/**
 * `/data/misc/wifi/softap.conf` as Android 9 `WifiApConfigStore` writes it with DataOutputStream:
 * int version (1..3), UTF ssid, [v>=2: int apBand, int apChannel], [v>=3: boolean hiddenSSID],
 * int authType, [authType != 0: UTF preSharedKey]. Bytes after that are ignored.
 */
object SoftApConfigParser {
    fun parse(bytes: ByteArray): HotspotConfig? = try {
        DataInputStream(ByteArrayInputStream(bytes)).use { input ->
            val version = input.readInt()
            if (version !in 1..3) return null
            val ssid = input.readUTF()
            var band = HotspotConfig.BAND_2_4
            var channel = 0
            if (version >= 2) {
                band = input.readInt()
                channel = input.readInt()
            }
            val hidden = if (version >= 3) input.readBoolean() else false
            val auth = input.readInt()
            if (auth != HotspotConfig.AUTH_NONE && auth != HotspotConfig.AUTH_WPA_PSK &&
                auth != HotspotConfig.AUTH_WPA2_PSK
            ) return null
            val psk = if (auth != HotspotConfig.AUTH_NONE) input.readUTF() else ""
            HotspotConfig(ssid, psk, band, channel, hidden, auth, "softap.conf")
        }
    } catch (_: IOException) {
        null
    }
}
