package com.shilapi.xcertplay.orchestration

/**
 * Switch for the NCM packet-filter experiment on the head unit:
 * `setprop persist.livanplay.ncm_filter f` (0x000F), `e` (0x000E); empty or `0` is off.
 */
object NcmPacketFilterSetting {
    const val PROPERTY = "persist.livanplay.ncm_filter"
    const val ALL = 0x000F
    const val NO_PROMISCUOUS = 0x000E

    /** The filter to send, or null when the experiment is off or the text is not understood. */
    fun parse(value: String?): Int? = when (value?.trim()?.lowercase()) {
        "f" -> ALL
        "e" -> NO_PROMISCUOUS
        else -> null
    }

    /** Reads the system property through reflection; null on any failure. */
    fun read(): Int? = parse(readProperty(PROPERTY))

    /** Reads any system property through reflection; null on any failure. */
    fun readProperty(name: String): String? = runCatching {
        Class.forName("android.os.SystemProperties").getMethod("get", String::class.java, String::class.java)
            .invoke(null, name, "") as? String
    }.getOrNull()
}
