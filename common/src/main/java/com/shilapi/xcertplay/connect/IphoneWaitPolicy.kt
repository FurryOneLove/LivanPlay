package com.shilapi.xcertplay.connect

/**
 * Decides what the head unit does while the paired iPhone is out of range. After [UNREACHABLE_BEFORE_WAIT]
 * RFCOMM connect failures in a row it stops timed restarts (each one switches the car hotspot on and pages
 * Bluetooth) and waits until the iPhone shows up on Bluetooth. Pure: the host feeds events and acts on the result.
 */
class IphoneWaitPolicy {
    enum class Failure { IPHONE_UNREACHABLE, OTHER }

    enum class Poll { CONNECTED, NOT_CONNECTED, UNAVAILABLE }

    enum class Action {
        /** Restart on the normal backoff. */
        NORMAL_RETRY,
        /** Stop timed restarts, give the hotspot back, wait for the iPhone. */
        ENTER_WAIT,
        /** The iPhone is on Bluetooth: restart wireless now. */
        RETRY_NOW,
        KEEP_WAITING,
        /** Connection state cannot be read: one full wireless restart. */
        FULL_RETRY_FALLBACK,
    }

    var consecutiveUnreachable = 0
        private set
    var waiting = false
        private set
    private var waitingSinceMillis = 0L

    /** An active session just ended: one unreachable result is enough to wait. */
    private var phoneLeft = false

    /** The last poll; a wake needs a change to CONNECTED, so a phone that stays connected but refuses RFCOMM does not loop. */
    private var lastPoll: Poll? = null

    fun onFailure(kind: Failure, nowMillis: Long): Action {
        if (kind != Failure.IPHONE_UNREACHABLE) {
            reset()
            return Action.NORMAL_RETRY
        }
        consecutiveUnreachable += 1
        if (consecutiveUnreachable < (if (phoneLeft) 1 else UNREACHABLE_BEFORE_WAIT)) return Action.NORMAL_RETRY
        if (!waiting) {
            waiting = true
            waitingSinceMillis = nowMillis
        }
        return Action.ENTER_WAIT
    }

    /** An attempt got past the RFCOMM connect. */
    fun onRfcommConnected() {
        consecutiveUnreachable = 0
        phoneLeft = false
        lastPoll = null
    }

    /** A wireless session that had been active ended; call after [onFailure] for the same event. */
    fun onSessionEnded() {
        phoneLeft = true
    }

    /** ACL or profile "connected" for [address]; [targets] are the upper-case addresses the controller may pick. */
    fun onDeviceConnected(address: String?, targets: Set<String>): Action {
        if (!waiting || address == null) return Action.KEEP_WAITING
        if (targets.none { it.equals(address, ignoreCase = true) }) return Action.KEEP_WAITING
        waiting = false
        lastPoll = Poll.CONNECTED
        return Action.RETRY_NOW
    }

    fun onPoll(result: Poll, nowMillis: Long): Action {
        if (!waiting) return Action.KEEP_WAITING
        val previous = lastPoll
        lastPoll = if (result == Poll.UNAVAILABLE) null else result
        val waited = nowMillis - waitingSinceMillis
        if (result == Poll.CONNECTED && previous != Poll.CONNECTED) {
            waiting = false
            return Action.RETRY_NOW
        }
        val fallbackAfter = if (result == Poll.UNAVAILABLE) FALLBACK_RETRY_MILLIS else SLOW_FALLBACK_RETRY_MILLIS
        if (waited >= fallbackAfter) {
            waiting = false
            return Action.FULL_RETRY_FALLBACK
        }
        return Action.KEEP_WAITING
    }

    /** Leaves the wait without touching the counter: a failed wake attempt goes straight back to waiting. */
    fun leaveWait() {
        waiting = false
    }

    fun reset() {
        waiting = false
        consecutiveUnreachable = 0
        phoneLeft = false
        lastPoll = null
    }

    companion object {
        const val UNREACHABLE_BEFORE_WAIT = 2
        const val POLL_MILLIS = 30_000L
        /** Link state unreadable. */
        const val FALLBACK_RETRY_MILLIS = 180_000L

        /** Link state readable but no wake came (not connected, or connected and refusing). */
        const val SLOW_FALLBACK_RETRY_MILLIS = 300_000L
    }
}
