package com.shilapi.xcertplay.connect

/**
 * What a failed RFCOMM connect means while the Bluetooth link of the target iPhone is still up. Right
 * after pairing or a fresh ACL connect the phone is busy (SDP, PBAP, prompts) and refuses the iAP2
 * channel for a while: that is not "iPhone unreachable". Pure: the host feeds the link state and the
 * clock and acts on the decision.
 */
class WirelessLinkRetryPolicy(private val budgetMillis: Long = TOTAL_BUDGET_MILLIS) {
    sealed interface Decision {
        /** Try again after [delayMillis]; the attempt connects RFCOMM first and gives it [rfcommTimeoutMillis]. */
        data class Retry(val attempt: Int, val delayMillis: Long, val rfcommTimeoutMillis: Long) : Decision

        /** The link is gone: use the existing wait for the iPhone (with the hotspot release). */
        data object WaitForIphone : Decision

        /** The link stayed up for the whole budget and the phone still refuses: wait for a new link event. */
        data object Exhausted : Decision

        /** The link state cannot be read: today's behaviour (counted failures, timed restart). */
        data object Unreadable : Decision
    }

    /** Retries scheduled in this sequence; 0 means the next attempt is the first one. */
    var attempt = 0
        private set
    private var sequenceStartMillis = 0L

    /** True while the attempt that is about to run (or runs) is a retry. */
    val retrying: Boolean get() = attempt > 0

    /** RFCOMM connect timeout for the next attempt; null keeps the platform default of the first attempt. */
    val rfcommTimeoutMillis: Long? get() = if (retrying) RETRY_RFCOMM_TIMEOUT_MILLIS else null

    /** An RFCOMM connect failed with no iAP2 traffic; [link] was read right after it. */
    fun onUnreachable(link: IphoneWaitPolicy.Poll, nowMillis: Long): Decision = when (link) {
        IphoneWaitPolicy.Poll.UNAVAILABLE -> { reset(); Decision.Unreadable }
        IphoneWaitPolicy.Poll.NOT_CONNECTED -> { reset(); Decision.WaitForIphone }
        IphoneWaitPolicy.Poll.CONNECTED -> {
            if (attempt == 0) sequenceStartMillis = nowMillis
            val delay = delayFor(attempt + 1)
            if (nowMillis - sequenceStartMillis + delay > budgetMillis) {
                reset()
                Decision.Exhausted
            } else {
                attempt += 1
                Decision.Retry(attempt, delay, RETRY_RFCOMM_TIMEOUT_MILLIS)
            }
        }
    }

    fun reset() {
        attempt = 0
        sequenceStartMillis = 0L
    }

    companion object {
        /** Backoff before retry 1, 2, ...; the last value repeats. */
        val BACKOFF_MILLIS = longArrayOf(3_000, 5_000, 8_000, 13_000, 20_000, 30_000)
        const val TOTAL_BUDGET_MILLIS = 180_000L

        /**
         * Retries run RFCOMM alone (no hotspot to start in parallel), so a longer wait costs nothing; the first
         * attempt keeps the short platform timeout so that a refusing phone is noticed quickly.
         */
        const val RETRY_RFCOMM_TIMEOUT_MILLIS = 8_000L

        fun delayFor(retryNumber: Int): Long = BACKOFF_MILLIS[(retryNumber - 1).coerceIn(0, BACKOFF_MILLIS.size - 1)]
    }
}

/**
 * The settle delay: after a new bond the iPhone runs SDP / PBAP and shows prompts, after a plain ACL or
 * profile connect it still needs a moment before it serves the iAP2 RFCOMM channel. Remembers when the
 * link may be used. Pure; callers pass the clock.
 */
class WirelessSettleClock {
    enum class Cause(val label: String, val millis: Long) {
        BOND("new bond", AFTER_BOND_MILLIS),
        LINK("link connect", AFTER_LINK_MILLIS),
    }

    private var readyAtMillis = 0L
    private var cause: Cause? = null

    @Synchronized
    fun noteBond(nowMillis: Long) = note(Cause.BOND, nowMillis)

    @Synchronized
    fun noteLinkEdge(nowMillis: Long) = note(Cause.LINK, nowMillis)

    private fun note(newCause: Cause, nowMillis: Long) {
        val until = nowMillis + newCause.millis
        if (cause == null || until > readyAtMillis) {
            readyAtMillis = until
            cause = newCause
        }
    }

    /** Milliseconds left before the first RFCOMM may start; 0 when settled. */
    @Synchronized
    fun remainingMillis(nowMillis: Long): Long = (readyAtMillis - nowMillis).coerceAtLeast(0)

    @Synchronized
    fun cause(): Cause? = cause

    @Synchronized
    internal fun reset() {
        readyAtMillis = 0L
        cause = null
    }

    companion object {
        const val AFTER_BOND_MILLIS = 4_000L
        const val AFTER_LINK_MILLIS = 1_500L
    }
}

/** The settle clock the watch service and the host share (one process). */
object WirelessSettle {
    val clock = WirelessSettleClock()
}
