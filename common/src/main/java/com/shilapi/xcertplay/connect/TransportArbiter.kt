package com.shilapi.xcertplay.connect

/**
 * Decides when the host changes between the cable and the wireless link. USB wins over Bluetooth:
 * an iPhone cable switches a wireless session to wired at once; a removed cable switches back to
 * wireless only after [DETACH_DELAY_MILLIS] and only if no iPhone is on the bus by then (the iPhone
 * re-enumerates by itself while a wired session starts, which must not look like unplugging).
 * After the driver pressed "Disconnect" nothing switches by itself until [userStarted].
 */
class TransportArbiter(private val stop: UserStop = PROCESS_USER_STOP) {
    enum class Transport { WIRED, WIRELESS }

    enum class Action { NONE, SWITCH_TO_WIRED, SCHEDULE_DETACH_CHECK, RECHECK_LATER, SWITCH_TO_WIRELESS }

    /** Whether the driver pressed "Disconnect"; lives as long as the process, not the Activity. */
    class UserStop {
        @Volatile
        var stopped = false
    }

    val userStopped: Boolean get() = stop.stopped

    fun userStopped() { stop.stopped = true }

    fun userStarted() { stop.stopped = false }

    /** [current] is the transport of the running or starting session; null when none. */
    fun onAttached(isIphone: Boolean, current: Transport?): Action =
        if (isIphone && !userStopped && current == Transport.WIRELESS) Action.SWITCH_TO_WIRED else Action.NONE

    /**
     * Every iPhone detach during a wired session is checked after [DETACH_DELAY_MILLIS], also one that
     * comes while the controller re-enumerates ([reenumerating] is only a reason to look again later:
     * a real unplug during that phase must not be lost).
     */
    fun onDetached(isIphone: Boolean, current: Transport?): Action = when {
        !isIphone || userStopped -> Action.NONE
        current != Transport.WIRED -> Action.NONE
        else -> Action.SCHEDULE_DETACH_CHECK
    }

    /**
     * Runs [DETACH_DELAY_MILLIS] after a detach. While the controller re-enumerates the phone may be
     * about to come back, so the answer is [Action.RECHECK_LATER] (the host does that a few times).
     */
    fun afterDetachDelay(iphoneOnBus: Boolean, current: Transport?, reenumerating: Boolean, wirelessPossible: Boolean): Action = when {
        iphoneOnBus || userStopped || current != Transport.WIRED -> Action.NONE
        reenumerating -> Action.RECHECK_LATER
        wirelessPossible -> Action.SWITCH_TO_WIRELESS
        else -> Action.NONE
    }

    companion object {
        /** The best link to start now: an iPhone on the cable wins, otherwise Bluetooth plus the car hotspot. */
        fun initialTransport(usbIphonePresent: Boolean): Transport =
            if (usbIphonePresent) Transport.WIRED else Transport.WIRELESS

        const val DETACH_DELAY_MILLIS = 5_000L
        const val MAX_RECHECKS = 3

        /** One per process: a recreated Activity must not forget that the driver disconnected. */
        val PROCESS_USER_STOP = UserStop()
    }
}
