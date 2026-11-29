package com.shilapi.xcertplay.connect

/**
 * Decides whether a passive trigger (iPhone on the cable, paired iPhone on Bluetooth) may start
 * CarPlay by itself. Pure: all state is in the [AutoStartStore], the clock and boot count are injected.
 *
 * Rules:
 *  - a manual stop (Recents swipe, Disconnect) suppresses auto-start only for the links that were
 *    present at that moment (an unknown Bluetooth state counts as present). The USB block ends when
 *    the cable is pulled, the Bluetooth block when Bluetooth reads disconnected; both end on a new
 *    boot and when the driver starts CarPlay by hand;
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
        val state = current()
        return decide(state, enabled, hostAlive, state.blockedUsb, Mode.WIRED)
    }

    /** A Bluetooth NOT_CONNECTED to CONNECTED change of the paired iPhone, or one already connected at start. */
    @Synchronized
    fun onBtEdge(enabled: Boolean, hostAlive: Boolean, usbPresent: Boolean, wirelessPossible: Boolean): Decision {
        val state = current()
        if (usbPresent) return decide(state, enabled, hostAlive, state.blockedUsb, Mode.WIRED)
        if (!wirelessPossible && enabled && !hostAlive) return Decision.Ignore(Reason.WIRELESS_NOT_READY)
        return decide(state, enabled, hostAlive, state.blockedBluetooth, Mode.WIRELESS)
    }

    private fun decide(
        state: AutoStartState, enabled: Boolean, hostAlive: Boolean, blocked: Boolean, mode: Mode,
    ): Decision {
        if (!enabled) return Decision.Ignore(Reason.DISABLED)
        if (hostAlive) return Decision.Ignore(Reason.HOST_ALIVE)
        if (blocked) return Decision.Ignore(Reason.MANUAL_STOP)
        val now = elapsedRealtime()
        val recent = state.launches.filter { now >= it && now - it < WINDOW_MILLIS }
        if (recent.size >= MAX_LAUNCHES) return Decision.Ignore(Reason.BUDGET_EXHAUSTED)
        if (state.lastLaunchAt != AutoStartState.NEVER && now >= state.lastLaunchAt &&
            now - state.lastLaunchAt < MIN_INTERVAL_MILLIS) return Decision.Ignore(Reason.RECENT_LAUNCH)
        store.save(state.copy(launches = recent + now, lastLaunchAt = now))
        return Decision.Launch(mode)
    }

    /** [btConnected] is null when the state cannot be read; that counts as present. */
    @Synchronized
    fun onManualStop(usbPresent: Boolean, btConnected: Boolean?) {
        store.save(current().copy(blockedUsb = usbPresent, blockedBluetooth = btConnected != false))
    }

    @Synchronized
    fun onUsbDetached() {
        val state = current()
        if (state.blockedUsb) store.save(state.copy(blockedUsb = false))
    }

    @Synchronized
    fun onBtDisconnected() {
        val state = current()
        if (state.blockedBluetooth) store.save(state.copy(blockedBluetooth = false))
    }

    @Synchronized
    fun onSessionActive() {
        val state = current()
        if (state.launches.isNotEmpty() || state.lastLaunchAt != AutoStartState.NEVER) {
            store.save(state.copy(launches = emptyList(), lastLaunchAt = AutoStartState.NEVER))
        }
    }

    /** The driver pressed Connect, opened CarPlay or plugged in by hand: everything starts over. */
    @Synchronized
    fun onUserStarted() {
        val state = current()
        val clean = state.copy(blockedUsb = false, blockedBluetooth = false, launches = emptyList(), lastLaunchAt = AutoStartState.NEVER)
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
    }
}
