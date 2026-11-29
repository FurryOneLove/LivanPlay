package com.shilapi.xcertplay.privileged

/**
 * The running car hotspot's frequency, BSSID and client count. With root it asks the vendor hostapd
 * through the helper (`wifi-ap-status`), because the firmware's wifi dump does not report the frequency
 * (`mReportedFrequency: -1`). Without root, or when hostapd says nothing, the wifi service dump
 * is used. Background callers pass a [root] that never raises a prompt.
 */
class ApStatusReader(
    private val root: (mayPrompt: Boolean) -> PrivilegedShell?,
    private val helper: HelperClient,
    private val dump: (iface: String?) -> SoftApDump?,
    private val log: (String) -> Unit = {},
) {
    /** [expectedSsid]: a status that names another network is not trusted. */
    fun read(iface: String?, expectedSsid: String? = null): ApStatus? {
        val fromRoot = readRoot(iface)?.takeIf { sameNetwork(it.ssid, expectedSsid) }
        if (fromRoot?.frequencyMhz != null && fromRoot.clients != null) return fromRoot
        val fromDump = runCatching { dump(iface) }.getOrNull()?.takeIf { sameNetwork(it.ssid, expectedSsid) }
            ?.let { ApStatus(it.frequencyMhz, null, null, it.ssid, it.clients) }
        if (fromRoot == null) return fromDump
        if (fromDump == null) return fromRoot
        return ApStatus(
            fromRoot.frequencyMhz ?: fromDump.frequencyMhz, fromRoot.channel, fromRoot.bssid,
            fromRoot.ssid ?: fromDump.ssid, fromRoot.clients ?: fromDump.clients,
        )
    }

    private fun readRoot(iface: String?): ApStatus? {
        val shell = runCatching { root(false) }.getOrNull()?.takeIf { it.kind == PrivilegedShell.Kind.ROOT } ?: return null
        try {
            val answer = helper.call(shell, "wifi-ap-status", iface)
            if (answer?.ok != true) log("hotspot status: root helper gave nothing (${answer?.error ?: "no answer"})")
            return answer?.apStatus()
        } finally {
            shell.close()
        }
    }

    private fun sameNetwork(actual: String?, expected: String?): Boolean = expected == null || actual == null || actual == expected
}
