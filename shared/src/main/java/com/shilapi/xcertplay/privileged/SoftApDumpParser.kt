package com.shilapi.xcertplay.privileged

/** What `dumpsys wifi` says about the running soft AP. Every field is null when the dump does not carry it. */
data class SoftApDump(
    val iface: String?,
    val ssid: String?,
    val band: Int?,
    val frequencyMhz: Int?,
    val clients: Int?,
    val countryCode: String? = null,
)

/**
 * Reads the "Dump of SoftApManager" block of the wifi service dump. On the IHU it reads
 * `mApInterfaceName: ap0`, `mCountryCode: CN`, `mApConfig.SSID: GEELY_000000`, `mApConfig.apBand: 1`,
 * `mApConfig.hiddenSSID: false`, `mNumAssociatedStations: 0` and `mReportedFrequency: -1`; the last one
 * means "not known" (the firmware does not report the frequency), never a frequency. Keys are matched
 * by name with `:`, `=` or blanks as separator, and a dump without that header is scanned as a whole.
 * The SSID is the raw text of the line: the dump does not quote it, so quotes belong to the name.
 */
object SoftApDumpParser {
    private val header = Regex("dump of softapmanager", RegexOption.IGNORE_CASE)
    private val anyHeader = Regex("^\\W*dump of ", RegexOption.IGNORE_CASE)

    fun parse(text: String, iface: String? = null): SoftApDump? {
        val blocks = blocks(text)
        val candidates = blocks.mapNotNull(::readBlock)
        if (candidates.isEmpty()) return null
        return candidates.firstOrNull { iface != null && it.iface == iface } ?: candidates.first()
    }

    private fun blocks(text: String): List<List<String>> {
        val lines = text.lines()
        val out = mutableListOf<List<String>>()
        var current: MutableList<String>? = null
        for (line in lines) {
            when {
                header.containsMatchIn(line) -> { current = mutableListOf(); out += current }
                current != null && anyHeader.containsMatchIn(line) -> current = null
                current != null -> current.add(line)
            }
        }
        return if (out.isEmpty()) listOf(lines) else out
    }

    private fun readBlock(lines: List<String>): SoftApDump? {
        fun value(vararg keys: String): String? {
            for (key in keys) {
                val pattern = Regex("(?i)\\b${Regex.escape(key)}\\b\\s*[:=]?\\s*(.*)")
                for (line in lines) pattern.find(line)?.groupValues?.get(1)?.trim()?.takeIf { it.isNotEmpty() }?.let { return it }
            }
            return null
        }
        fun int(vararg keys: String): Int? = value(*keys)?.takeWhile { it == '-' || it.isDigit() }?.toIntOrNull()
        val ssid = value("mApConfig.SSID", "mApConfig.ssid")
        val frequency = int("mReportedFrequency")?.takeIf { it > 0 }
        val clients = int("mNumAssociatedStations")
        val band = int("mApConfig.apBand")
        val iface = value("mApInterfaceName")?.takeWhile { !it.isWhitespace() }
        val country = value("mCountryCode")?.takeWhile { !it.isWhitespace() }
        if (ssid == null && frequency == null && clients == null && band == null) return null
        return SoftApDump(iface, ssid, band, frequency, clients, country)
    }
}
