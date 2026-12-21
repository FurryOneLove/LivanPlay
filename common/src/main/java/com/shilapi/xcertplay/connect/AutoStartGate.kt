package com.shilapi.xcertplay.connect

/**
 * Decides whether a passive trigger (iPhone on the cable, paired iPhone on Bluetooth) may start
 * CarPlay by itself. Pure: all state is in the [AutoStartStore], the clock and boot count are injected.
 *
 * Rules:
 *  - a manual stop (Recents swipe, Disconnect) suppresses auto-start only for the links that were
 *    present at that moment (an unknown Bluetooth state counts as present; a wired host counts as
 *    a present cable). The USB block ends when the iPhone has been off the USB list for 10 s, the
 *    Bluetooth block when it has read disconnected for 120 s in a row; both end on a new boot and
 *    when the driver starts CarPlay by hand. Bluetooth edges are ignored for 60 s after a stop;
 *  - at most [MAX_LAUNCHES] automatic launches in [WINDOW_MILLIS] without the session becoming active;
 *  - a launch less than [MIN_INTERVAL_MILLIS] after the previous one is a duplicate trigger;
 *  - the cable wins over Bluetooth.
 */
class AutoStartGate(
    private val store: AutoStartStore,
    private val elapsedRealtime: () -> Long,
    private val bootCount: () -> Int,
) {
    enum class Mode { WIRED, WIRELESS }

    enum class Reason { DISABLED, HOST_ALIVE, MANUAL_STOP, BUDGET_EXHAUSTED, RECENT_LAUNCH, WIRELESS_NOT_READY }

    sealed interface Decision {
        data class Launch(val mode: Mode) : Decision
        data class Ignore(val reason: Reason) : Decision
    }

    @Synchronized
    fun onUsbIphone(enabled: Boolean, hostAlive: Boolean): Decision {
        val now = elapsedRealtime()
        var state = current()
        val resolved = resolveUsbReturn(state, now)
        if (resolved != state) state = resolved.also(store::save)
        return decide(state, enabled, hostAlive, state.blockedUsb, Mode.WIRED)
    }

    /** A Bluetooth NOT_CONNECTED to CONNECTED change of the paired iPhone, or one already connected at start. */
    @Synchronized
    fun onBtEdge(enabled: Boolean, hostAlive: Boolean, usbPresent: Boolean, wirelessPossible: Boolean): Decision {
        val now = elapsedRealtime()
        var state = current()
        var resolved = resolveBtReturn(state, now)
        if (usbPresent) resolved = resolveUsbReturn(resolved, now)
        if (resolved != state) state = resolved.also(store::save)
        // Right after a manual stop the iPhone's link flaps: no edge counts.
        if (enabled && !hostAlive && recentManualStop(state, now)) return Decision.Ignore(Reason.MANUAL_STOP)
        if (usbPresent) return decide(state, enabled, hostAlive, state.blockedUsb, Mode.WIRED)
        if (!wirelessPossible && enabled && !hostAlive) return Decision.Ignore(Reason.WIRELESS_NOT_READY)
        return decide(state, enabled, hostAlive, state.blockedBluetooth, Mode.WIRELESS)
    }

    /**
     * Pure preview of [onBtEdge] without consuming the launch budget or recording a launch timestamp.
     * Used before a delayed wireless settle so cancelled launches do not spend budget slots.
     */
    @Synchronized
    fun previewBtEdge(enabled: Boolean, hostAlive: Boolean, usbPresent: Boolean, wirelessPossible: Boolean): Decision {
        val now = elapsedRealtime()
        var state = resolveBtReturn(current(), now)
        if (usbPresent) state = resolveUsbReturn(state, now)
        if (enabled && !hostAlive && recentManualStop(state, now)) return Decision.Ignore(Reason.MANUAL_STOP)
        if (usbPresent) return decide(state, enabled, hostAlive, state.blockedUsb, Mode.WIRED, commit = false)
        if (!wirelessPossible && enabled && !hostAlive) return Decision.Ignore(Reason.WIRELESS_NOT_READY)
        return decide(state, enabled, hostAlive, state.blockedBluetooth, Mode.WIRELESS, commit = false)
    }

    private fun recentManualStop(state: AutoStartState, now: Long = elapsedRealtime()): Boolean {
        return state.lastManualStopAt != AutoStartState.NEVER && now >= state.lastManualStopAt &&
            now - state.lastManualStopAt < BT_IGNORE_AFTER_STOP_MILLIS
    }

    private fun resolveUsbReturn(state: AutoStartState, now: Long): AutoStartState {
        if (state.usbDownSince == AutoStartState.NEVER) return state
        val expired = state.blockedUsb && now >= state.usbDownSince && now - state.usbDownSince >= USB_ABSENT_MILLIS
        return state.copy(
            usbDownSince = AutoStartState.NEVER,
            blockedUsb = state.blockedUsb && !expired,
        )
    }

    private fun resolveBtReturn(state: AutoStartState, now: Long): AutoStartState {
        if (state.btDownSince == AutoStartState.NEVER) return state
        val expired = state.blockedBluetooth && now >= state.btDownSince && now - state.btDownSince >= BT_ABSENT_MILLIS
        return state.copy(
            btDownSince = AutoStartState.NEVER,
            blockedBluetooth = state.blockedBluetooth && !expired,
        )
    }

    private fun decide(
        state: AutoStartState, enabled: Boolean, hostAlive: Boolean, blocked: Boolean, mode: Mode,
        commit: Boolean = true,
    ): Decision {
        if (!enabled) return Decision.Ignore(Reason.DISABLED)
        if (hostAlive) return Decision.Ignore(Reason.HOST_ALIVE)
        if (blocked) return Decision.Ignore(Reason.MANUAL_STOP)
        val now = elapsedRealtime()
        val recent = state.launches.filter { now >= it && now - it < WINDOW_MILLIS }
        if (recent.size >= MAX_LAUNCHES) return Decision.Ignore(Reason.BUDGET_EXHAUSTED)
        // A cable plugged in right after a Bluetooth launch is not a duplicate: it must switch to wired.
        val cableAfterWireless = mode == Mode.WIRED && state.lastLaunchMode == MODE_WIRELESS
        if (!cableAfterWireless && state.lastLaunchAt != AutoStartState.NEVER && now >= state.lastLaunchAt &&
            now - state.lastLaunchAt < MIN_INTERVAL_MILLIS) return Decision.Ignore(Reason.RECENT_LAUNCH)
        if (commit) {
            store.save(state.copy(
                launches = recent + now, lastLaunchAt = now,
                lastLaunchMode = if (mode == Mode.WIRED) MODE_WIRED else MODE_WIRELESS,
            ))
        }
        return Decision.Launch(mode)
    }

    /**
     * [btConnected] is null when the state cannot be read; that counts as present. [wired] is true
     * when the stopped host or session ran over the cable (or was starting that way): the iPhone may
     * be re-enumerating and missing from the device list at this instant. [sessionOrHostExisted] is
     * false for a Recents swipe of a task that held no CarPlay: that sets no block.
     */
    @Synchronized
    fun onManualStop(
        usbPresent: Boolean, btConnected: Boolean?, wired: Boolean = false, sessionOrHostExisted: Boolean = true,
    ) {
        if (!sessionOrHostExisted) return
        store.save(current().copy(
            blockedUsb = usbPresent || wired, blockedBluetooth = btConnected != false,
            btDownSince = AutoStartState.NEVER, usbDownSince = AutoStartState.NEVER,
            lastManualStopAt = elapsedRealtime(),
        ))
    }

    /**
     * One reading of the USB device list. The block ends only when the iPhone has been missing for
     * [USB_ABSENT_MILLIS] in a row: a wired start re-enumerates and the phone vanishes for a moment.
     */
    @Synchronized
    fun onUsbReading(present: Boolean) {
        val state = current()
        val now = elapsedRealtime()
        if (present) {
            val next = resolveUsbReturn(state, now)
            if (next != state) store.save(next)
            return
        }
        val since = if (state.usbDownSince == AutoStartState.NEVER || now < state.usbDownSince) now else state.usbDownSince
        val clear = state.blockedUsb && now - since >= USB_ABSENT_MILLIS
        val next = state.copy(usbDownSince = since, blockedUsb = state.blockedUsb && !clear)
        if (next != state) store.save(next)
    }

    /**
     * One reading of the target iPhone's Bluetooth link. A connected reading resets the run; the block
     * ends only after [BT_ABSENT_MILLIS] of unbroken "not connected", counted from the first one: the
     * link drops and returns briefly after a Recents swipe.
     */
    @Synchronized
    fun onBtState(connected: Boolean) {
        val state = current()
        val now = elapsedRealtime()
        if (connected) {
            val next = resolveBtReturn(state, now)
            if (next != state) store.save(next)
            return
        }
        val since = if (state.btDownSince == AutoStartState.NEVER || now < state.btDownSince) now else state.btDownSince
        val clear = state.blockedBluetooth && now - since >= BT_ABSENT_MILLIS
        val next = state.copy(btDownSince = since, blockedBluetooth = state.blockedBluetooth && !clear)
        if (next != state) store.save(next)
    }

    /** Whether a launch made earlier and waiting (behind the factory camera) may still go ahead. */
    @Synchronized
    fun stillAllowed(enabled: Boolean, mode: Mode): Boolean {
        val state = current()
        return enabled && !(if (mode == Mode.WIRED) state.blockedUsb else state.blockedBluetooth)
    }

    @Synchronized
    fun onSessionActive() {
        val state = current()
        if (state.launches.isNotEmpty() || state.lastLaunchAt != AutoStartState.NEVER) {
            store.save(state.copy(launches = emptyList(), lastLaunchAt = AutoStartState.NEVER, lastLaunchMode = 0))
        }
    }

    /** The driver pressed Connect, opened CarPlay or plugged in by hand: everything starts over. */
    @Synchronized
    fun onUserStarted() {
        val state = current()
        val clean = state.copy(blockedUsb = false, blockedBluetooth = false, launches = emptyList(),
            lastLaunchAt = AutoStartState.NEVER, lastLaunchMode = 0, btDownSince = AutoStartState.NEVER, usbDownSince = AutoStartState.NEVER)
        if (clean != state) store.save(clean)
    }

    @Synchronized
    fun budgetExhausted(): Boolean {
        val now = elapsedRealtime()
        return current().launches.count { now >= it && now - it < WINDOW_MILLIS } >= MAX_LAUNCHES
    }

    @Synchronized
    fun blocked(): AutoStartState = current()

    /** Loads the state; a different boot count means every block and the budget are stale. */
    private fun current(): AutoStartState {
        val state = store.load()
        val boot = bootCount()
        if (boot == AutoStartState.UNKNOWN_BOOT || boot == state.bootCount) return state
        return AutoStartState(bootCount = boot).also(store::save)
    }

    companion object {
        const val MAX_LAUNCHES = 3
        const val WINDOW_MILLIS = 15 * 60_000L
        const val MIN_INTERVAL_MILLIS = 15_000L
        const val BT_ABSENT_MILLIS = 120_000L
        const val BT_IGNORE_AFTER_STOP_MILLIS = 60_000L
        const val USB_ABSENT_MILLIS = 10_000L
        private const val MODE_WIRED = 1
        private const val MODE_WIRELESS = 2
    }
}
