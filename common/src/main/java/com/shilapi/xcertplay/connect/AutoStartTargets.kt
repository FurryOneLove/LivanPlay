package com.shilapi.xcertplay.connect

/** Which iPhone may start CarPlay over Bluetooth on its own. Pure. */
object AutoStartTargets {
    /**
     * The explicitly chosen phone; with none chosen, the iPhone that last had an active session (unless
     * [bondedAddresses] is available and confirms that phone is no longer bonded); with neither, every bonded
     * device that looks like a wireless iPhone ([bondedCandidates]: the CarPlay iAP2 record or an "iPhone"
     * name), so a fresh install needs no choice. Empty when nothing qualifies: wireless then never starts by
     * itself.
     *
     * [bondedAddresses] must be null whenever Bluetooth is off or the bonded list could not be read reliably:
     * a temporary read failure must never be treated as an unbond.
     */
    fun select(
        chosen: String?,
        lastSession: String?,
        bondedCandidates: Collection<String> = emptyList(),
        bondedAddresses: Set<String>? = null,
    ): Set<String> {
        chosen?.takeIf { it.isNotBlank() }?.let { return setOf(it.uppercase()) }
        lastSession?.takeIf { it.isNotBlank() }?.let { last ->
            val normalized = last.uppercase()
            if (bondedAddresses == null || bondedAddresses.any { it.equals(normalized, ignoreCase = true) }) {
                return setOf(normalized)
            }
        }
        return bondedCandidates.filter { it.isNotBlank() }.mapTo(linkedSetOf()) { it.uppercase() }
    }

    /** A Bluetooth event of [address] counts only when it is one of the auto-start [targets]. */
    fun isTargetEvent(address: String?, targets: Set<String>): Boolean =
        address != null && address.uppercase() in targets

    /**
     * The address to remember when a session turns active: the one bonded iPhone that is connected over
     * Bluetooth right now, else the chosen phone, else nothing (several candidates are not a guess to make).
     */
    fun sessionPhone(chosen: String?, connectedIphones: Collection<String>): String? =
        connectedIphones.singleOrNull()?.uppercase() ?: chosen?.takeIf { it.isNotBlank() }?.uppercase()
}

/**
 * The head-unit setup must not run while CarPlay is open (disabling QDLink mid-session). A request that
 * finds CarPlay busy is retried by the next poll that finds it idle, once per boot.
 */
class DeferredSetup {
    private var pending = false
    private var retried = false

    /** True when the setup may run now. */
    @Synchronized
    fun onRequest(busy: Boolean): Boolean {
        if (!busy) return true
        if (!retried) pending = true
        return false
    }

    /** True when a deferred setup may run now. */
    @Synchronized
    fun onPoll(busy: Boolean): Boolean {
        if (!pending || busy) return false
        pending = false
        retried = true
        return true
    }
}
