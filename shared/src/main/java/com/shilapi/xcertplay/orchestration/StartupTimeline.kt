package com.shilapi.xcertplay.orchestration

/**
 * Milliseconds from the start of a connection attempt to each start-up milestone, reported as one
 * `STARTUP_TIMING` line when the first video frame is rendered. A milestone keeps the first time
 * it was marked. The clock is injectable so tests do not depend on wall time.
 */
class StartupTimeline(private val clockMillis: () -> Long = { System.nanoTime() / 1_000_000L }) {
    private val lock = Any()
    private var startedAt = -1L
    private var wireless = false
    private var emitted = false
    private val marks = HashMap<String, Long>()
    private val labels = HashMap<String, String>()

    /** Starts a new attempt and forgets the previous one. */
    fun begin(wireless: Boolean) = synchronized(lock) {
        startedAt = clockMillis()
        this.wireless = wireless
        emitted = false
        marks.clear()
        labels.clear()
    }

    /** Records [name] once per attempt; ignored before [begin]. */
    fun mark(name: String) = synchronized(lock) {
        if (startedAt >= 0 && name !in marks) marks[name] = clockMillis() - startedAt
    }

    /** Records a non-time value, such as where the hotspot channel was read from. */
    fun label(name: String, value: String) = synchronized(lock) {
        if (startedAt >= 0 && name !in labels) labels[name] = value
    }

    /** Marks a milestone when a diagnostic log line announces it. */
    fun onLog(message: String) {
        for ((needle, name) in LOG_MILESTONES) {
            if (message.contains(needle)) {
                mark(name)
                return
            }
        }
    }

    /**
     * Marks `firstFrame` and returns the report line, once per attempt; null when no attempt began
     * or the line was already taken. [extras] are appended as `name=value`.
     */
    fun takeLine(extras: Map<String, String> = emptyMap()): String? = synchronized(lock) {
        if (startedAt < 0 || emitted) return null
        emitted = true
        if ("firstFrame" !in marks) marks["firstFrame"] = clockMillis() - startedAt
        val fields = if (wireless) WIRELESS_FIELDS else WIRED_FIELDS
        buildString {
            append("STARTUP_TIMING transport=").append(if (wireless) "wireless" else "wired")
            for (field in fields) {
                append(' ').append(field).append('=')
                append(marks[field]?.toString() ?: labels[field] ?: "-")
            }
            for ((name, value) in extras) append(' ').append(name).append('=').append(value)
        }
    }

    companion object {
        val WIRED_FIELDS = listOf(
            "usbVisible", "perm", "reenum", "usbmux", "iap2Ready", "authOk", "startSession",
            "ncmFirstIn", "ncmOutReady", "tcp", "setup", "firstFrame",
        )
        val WIRELESS_FIELDS = listOf(
            "hotspotReady", "freqSource", "rfcomm", "iap2Ready", "authOk", "wifiCfg",
            "startSession", "tcp", "setup", "firstFrame",
        )

        private val LOG_MILESTONES = listOf(
            "wired iPhone discovered" to "usbVisible",
            "wired iPhone USB permission already granted" to "perm",
            "wired iPhone USB permission granted" to "perm",
            "wired USBMUX host opened" to "usbmux",
            "wireless RFCOMM connected" to "rfcomm",
            "iAP2 CSM channel opened" to "iap2Ready",
            "iap2 authentication accepted" to "authOk",
            "iap2 tx=0x5703" to "wifiCfg",
            "iap2 tx=0x4301" to "startSession",
            "airplay TCP accepted" to "tcp",
            "airplay SETUP response" to "setup",
        )
    }
}
