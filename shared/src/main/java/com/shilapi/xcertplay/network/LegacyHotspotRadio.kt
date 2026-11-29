package com.shilapi.xcertplay.network

/** Read-only, ordinary-UID fallback for drivers with Wireless Extensions (not an AP setter). */
internal object LegacyHotspotRadio {
    /** [permanent] marks failures that cannot change by waiting (wrong interface, EPERM, no driver support). */
    data class Reading(val frequencyMHz: Int?, val error: String?, val permanent: Boolean = false)

    private val PERMANENT_ERRNOS = setOf(1, 13, 95) // EPERM, EACCES, EOPNOTSUPP

    fun read(interfaceName: String, band: String?): Reading {
        if (!interfaceName.matches(Regex("(?:ap|wlan|swlan|softap)[0-9]+")))
            return Reading(null, "invalid AP interface", permanent = true)
        val raw = try { LegacyHotspotNative.query(interfaceName) }
        catch (_: LinkageError) { return Reading(null, "driver reader unavailable", permanent = true) }
        if (raw.size != 3) return Reading(null, "invalid driver response")
        if (raw[0] != 0) return Reading(null, "driver frequency query errno=${raw[0]}", raw[0] in PERMANENT_ERRNOS)
        val frequency = decodeFrequency(raw[1], raw[2], band)
        return if (frequency == null) Reading(null, "unrecognized driver frequency", permanent = isAmbiguousChannel(raw[1], raw[2], band))
        else Reading(frequency, null)
    }

    /** A bare channel number with no band to place it in: waiting will not make it decodable. */
    internal fun isAmbiguousChannel(mantissa: Int, exponent: Int, band: String?): Boolean =
        band == null && exponent == 0 && mantissa in 1..999

    // iw_freq uses mantissa * 10^exponent Hz; some drivers return a channel number instead.
    // A channel alone is ambiguous, so require the reservation's explicit band in that case.
    fun decodeFrequency(mantissa: Int, exponent: Int, band: String?): Int? {
        if (mantissa <= 0 || exponent !in 0..9) return null
        if (exponent == 0 && mantissa < 1000) return when {
            band == "2.4 GHz" && mantissa in 1..13 -> 2407 + mantissa * 5
            band == "2.4 GHz" && mantissa == 14 -> 2484
            band == "5 GHz" && mantissa in 32..177 -> 5000 + mantissa * 5
            else -> null
        }
        var hz = mantissa.toLong()
        repeat(exponent) { hz *= 10 }
        if (hz % 1_000_000 != 0L) return null
        val mhz = hz / 1_000_000
        return mhz.toInt().takeIf {
            mhz in 2412..2472 && (mhz - 2412) % 5 == 0L || mhz == 2484L ||
                mhz in 5160..5885 && (mhz - 5000) % 5 == 0L
        }
    }

    /**
     * Polls [read] until the frequency has been stable for the [Settled] window, [timeoutMs] runs out
     * a permanent failure is read or [cancelled] turns true. Returns null when nothing settled, so callers keep reporting 0.
     * Clock and pausing are injected so the wait is testable without a driver.
     */
    fun awaitSettled(
        timeoutMs: Long,
        pollMs: Long = 250,
        nowMs: () -> Long = { System.nanoTime() / 1_000_000 },
        pause: (Long) -> Unit = { Thread.sleep(it) },
        cancelled: () -> Boolean = { false },
        /** How long the frequency must stay unchanged; 0 accepts the first reading (hotspot already serving). */
        settleMs: Long = Settled.DEFAULT_SETTLE_MS,
        read: () -> Reading,
    ): Int? {
        val tracker = Settled(settleMs)
        val deadline = nowMs() + timeoutMs
        while (!cancelled()) {
            val reading = read()
            if (reading.permanent && reading.frequencyMHz == null) return null
            tracker.observe(reading.frequencyMHz, nowMs())?.let { return it }
            if (nowMs() >= deadline) return null
            pause(pollMs)
        }
        return null
    }

    class Settled(private val settleMs: Long = DEFAULT_SETTLE_MS) {
        companion object { const val DEFAULT_SETTLE_MS = 2_000L }
        private var frequency: Int? = null
        private var since = 0L
        fun observe(value: Int?, nowMs: Long): Int? {
            if (value != frequency) { frequency = value; since = nowMs }
            return value?.takeIf { nowMs - since >= settleMs }
        }
    }
}

private object LegacyHotspotNative {
    init { System.loadLibrary("local_hotspot_radio") }
    external fun query(interfaceName: String): IntArray
}
