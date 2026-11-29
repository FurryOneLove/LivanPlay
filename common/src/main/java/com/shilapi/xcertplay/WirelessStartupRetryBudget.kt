package com.shilapi.xcertplay

import com.shilapi.xcertplay.network.WirelessStartupFailure
import com.shilapi.xcertplay.network.WirelessStartupPolicy

internal class WirelessStartupRetryBudget(private val maxRetries: Int = WirelessStartupPolicy.MAX_STARTUP_RETRIES) {
    var retries = 0
        private set
    private var frameSession: Any? = null
    private var firstFrameMillis = 0L

    fun nextDelayMillis(): Long? {
        if (retries >= maxRetries) return null
        return (2_000L * (1L shl retries++)).coerceAtMost(30_000L)
    }

    fun firstFrame(session: Any, nowMillis: Long): Boolean {
        if (frameSession === session) return false
        frameSession = session
        firstFrameMillis = nowMillis
        return true
    }

    fun resetIfStable(session: Any, nowMillis: Long): Boolean {
        if (frameSession !== session || nowMillis - firstFrameMillis < WirelessStartupPolicy.STABLE_SESSION_MILLIS) return false
        retries = 0
        return true
    }

    fun disconnected() { frameSession = null }
    fun manualRetry() { retries = 0; disconnected() }

    companion object {
        /** One retry on the head unit: a second identical failure is not going to fix itself. */
        fun forPlatform(ecarxIhu: Boolean) =
            WirelessStartupRetryBudget(if (ecarxIhu) 1 else WirelessStartupPolicy.MAX_STARTUP_RETRIES)
    }
}

/** What to do silently before the one retry of a failed wireless start. */
internal enum class StartupRetryStep { NONE, REREAD_CREDENTIALS, RESTART_OWN_HOTSPOT }

internal fun startupRetryStep(
    failure: WirelessStartupFailure?,
    ecarxIhu: Boolean,
    hotspotIsOurs: Boolean,
    manualHotspot: Boolean,
): StartupRetryStep = when {
    !ecarxIhu -> StartupRetryStep.NONE
    // The car hotspot credentials are only read in manual mode; other modes have nothing to re-read.
    failure == WirelessStartupFailure.FIRST_TCP_TIMEOUT && manualHotspot -> StartupRetryStep.REREAD_CREDENTIALS
    failure == WirelessStartupFailure.HOTSPOT_NOT_READY && hotspotIsOurs -> StartupRetryStep.RESTART_OWN_HOTSPOT
    else -> StartupRetryStep.NONE
}
