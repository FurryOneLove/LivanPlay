package com.shilapi.xcertplay.privileged

/**
 * The head unit's own hotspot as the platform stores it (Android 9 `WifiConfiguration` terms).
 *
 * [band]: 0 = 2.4 GHz, 1 = 5 GHz, -1 = any; null when the source does not say.
 * [authType]: 0 = open, 1 = WPA_PSK, 4 = WPA2_PSK.
 * [passphrase]: null when the source knows the network is secured but does not hold the password.
 */
data class HotspotConfig(
    val ssid: String,
    val passphrase: String?,
    val band: Int?,
    val channel: Int,
    val hidden: Boolean,
    val authType: Int,
    val source: String,
) {
    val secured: Boolean get() = authType != AUTH_NONE

    /** True when the hotspot would start on 2.4 GHz: an explicit band, or a 2.4 GHz channel with no band. */
    val on24Ghz: Boolean get() = band == BAND_2_4 || ((band == null || band == BAND_ANY) && channel in 1..14)

    fun toMap(): Map<String, Any?> = linkedMapOf(
        "ssid" to ssid, "passphrase" to passphrase, "band" to band, "channel" to channel,
        "hidden" to hidden, "authType" to authType, "source" to source,
    )

    fun toJson(): String = MiniJson.write(toMap())

    companion object {
        const val AUTH_NONE = 0
        const val AUTH_WPA_PSK = 1
        const val AUTH_WPA2_PSK = 4
        const val BAND_2_4 = 0
        const val BAND_5 = 1
        const val BAND_ANY = -1

        fun fromJson(json: String): HotspotConfig? = MiniJson.parse(json)?.let(::fromMap)

        internal fun fromMap(map: Map<String, Any?>): HotspotConfig? {
            val ssid = map["ssid"] as? String ?: return null
            val auth = (map["authType"] as? Long)?.toInt() ?: return null
            return HotspotConfig(
                ssid = ssid,
                passphrase = map["passphrase"] as? String,
                band = (map["band"] as? Long)?.toInt(),
                channel = (map["channel"] as? Long)?.toInt() ?: 0,
                hidden = map["hidden"] as? Boolean ?: false,
                authType = auth,
                source = map["source"] as? String ?: "json",
            )
        }
    }
}
