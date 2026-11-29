package com.shilapi.xcertplay.airplay

/**
 * Policy for "the iPhone stopped sending anything". Pure: the caller supplies a monotonic clock.
 *
 * It stays quiet until [markActive], measures silence from the later of the last inbound activity
 * and the activation, and reports a timeout exactly once.
 */
internal class InboundSilenceWatchdog(private val thresholdMs: Long) {
    private var active = false
    private var fired = false
    private var lastInboundMs = 0L

    init { require(thresholdMs > 0) { "thresholdMs must be positive" } }

    @Synchronized
    fun onInbound(nowMs: Long) {
        if (nowMs > lastInboundMs) lastInboundMs = nowMs
    }

    /** The session is up; silence is counted from here at the earliest. */
    @Synchronized
    fun markActive(nowMs: Long) {
        if (active) return
        active = true
        if (nowMs > lastInboundMs) lastInboundMs = nowMs
    }

    /** Silence in ms when the threshold has just been crossed (once), otherwise null. */
    @Synchronized
    fun check(nowMs: Long): Long? {
        if (!active || fired) return null
        val silent = nowMs - lastInboundMs
        if (silent < thresholdMs) return null
        fired = true
        return silent
    }

    companion object {
        /** Heartbeat: we send a timing request every second and the iPhone answers each one. */
        const val HEARTBEAT_THRESHOLD_MS = 5_000L
        /** No timing exchange to lean on; only sparse control traffic and TCP keepalive remain. */
        const val NO_HEARTBEAT_THRESHOLD_MS = 10_000L
    }
}
