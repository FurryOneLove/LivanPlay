package com.shilapi.xcertplay.privileged

import android.content.Context
import android.net.wifi.WifiManager
import android.os.SystemClock
import com.shilapi.xcertplay.network.CarHotspotStatus
import com.shilapi.xcertplay.network.CarHotspotTethering
import java.io.InterruptedIOException
import java.net.NetworkInterface
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * What survives a process restart: the app switched the hotspot on, the Wi-Fi client was on before that, and which
 * boot and which `ap0` instance that hotspot was (a hotspot the user re-toggled while the process was dead is not ours).
 */
internal data class HotspotOwnershipState(
    val owned: Boolean = false,
    val wifiWasEnabled: Boolean? = null,
    val apIndex: Int? = null,
    val bootMillis: Long? = null,
)

internal interface HotspotOwnershipStore {
    fun load(): HotspotOwnershipState
    fun save(state: HotspotOwnershipState)
}

/** What to do when a wireless session that had been active ends. */
internal data class SessionEndPlan(val releaseHotspot: Boolean, val restoreWifi: Boolean)

internal fun planSessionEnd(owned: Boolean, wifiWasEnabled: Boolean?, wifiEnabledOrEnabling: Boolean): SessionEndPlan =
    SessionEndPlan(
        releaseHotspot = owned,
        restoreWifi = owned && wifiWasEnabled == true && !wifiEnabledOrEnabling,
    )

/** Counts new wireless starts and restarts: a release captured under an older epoch must not touch the new hotspot. */
internal class HotspotEpoch {
    private val value = AtomicInteger()
    fun current(): Int = value.get()
    fun advance(): Int = value.incrementAndGet()
    fun isCurrent(token: Int): Boolean = value.get() == token
}

/**
 * The result to record for a start that asked for the hotspot. A cancelled, timed-out or failed enable may still
 * bring the AP up, so it counts as ours when the AP is on afterwards ([apOnAfter]); a refused or unsupported one never does.
 */
internal fun effectiveStartResult(
    initiallyOn: Boolean?,
    result: CarHotspotTethering.Result,
    apOnAfter: Boolean?,
): CarHotspotTethering.Result {
    if (initiallyOn != false) return result
    val requested = result == CarHotspotTethering.Result.CANCELLED ||
        result == CarHotspotTethering.Result.TIMED_OUT || result == CarHotspotTethering.Result.FAILED
    return if (requested && apOnAfter == true) CarHotspotTethering.Result.READY else result
}

/** Whether the ownership after a reboot or restart still describes the AP that is up now. */
internal fun ownershipStillValid(
    state: HotspotOwnershipState,
    apOn: Boolean?,
    currentApIndex: Int?,
    currentBootMillis: Long,
    toleranceMillis: Long = 30_000L,
): Boolean = state.owned && apOn != false &&
    state.bootMillis != null && Math.abs(state.bootMillis - currentBootMillis) <= toleranceMillis &&
    state.apIndex != null && state.apIndex == currentApIndex

/**
 * Remembers whether the app itself switched the head unit's hotspot on. The hotspot is switched off
 * again only in that case, and only while nobody is connected to it: a hotspot the driver (or another
 * app) had running is never touched. Ownership accumulates: a later start that finds the hotspot
 * already on (our own, still running) keeps it; it ends only when the hotspot is switched off.
 * With a [store] the state also survives a process restart. Every method is atomic.
 */
internal class HotspotOwnershipTracker(private val store: HotspotOwnershipStore? = null) {
    private var state = HotspotOwnershipState()

    init {
        store?.let { state = runCatching { it.load() }.getOrDefault(HotspotOwnershipState()) }
    }

    val owned: Boolean @Synchronized get() = state.owned

    /** Wi-Fi client state before the app first switched the hotspot on; null when unknown. */
    val wifiWasEnabled: Boolean? @Synchronized get() = state.wifiWasEnabled

    @Synchronized fun snapshot(): HotspotOwnershipState = state

    @Synchronized fun restore(snapshot: HotspotOwnershipState) = update(snapshot)

    private fun update(next: HotspotOwnershipState) {
        if (next == state) return
        state = next
        runCatching { store?.save(next) }
    }

    /** At process start: ownership survives only for the same boot and the same `ap0`; otherwise nothing is kept. */
    @Synchronized
    fun reconcile(apOn: Boolean?, currentApIndex: Int?, currentBootMillis: Long) {
        if (!ownershipStillValid(state, apOn, currentApIndex, currentBootMillis)) update(HotspotOwnershipState())
    }

    /**
     * [initiallyOn] is the state before the app asked for the hotspot; null when it could not be read.
     * [wifiEnabledBefore] is the Wi-Fi client state read before the start; a value already stored is not overwritten.
     */
    @Synchronized
    fun recordStart(
        initiallyOn: Boolean?,
        result: CarHotspotTethering.Result,
        wifiEnabledBefore: Boolean? = null,
        apIndex: Int? = null,
        bootMillis: Long? = null,
    ) {
        if (initiallyOn != false) return
        if (result != CarHotspotTethering.Result.READY) {
            update(state.copy(owned = false, apIndex = null, bootMillis = null))
            return
        }
        update(
            if (state.owned) state.copy(apIndex = apIndex ?: state.apIndex, bootMillis = bootMillis ?: state.bootMillis)
            else state.copy(
                owned = true,
                wifiWasEnabled = state.wifiWasEnabled ?: wifiEnabledBefore,
                apIndex = apIndex,
                bootMillis = bootMillis,
            ),
        )
    }

    /** True once, when the app owns the hotspot and no client is on it ([clients] 0; unknown counts as busy). */
    @Synchronized
    fun takeIfIdle(clients: Int?): Boolean {
        if (!state.owned || clients != 0) return false
        update(state.copy(owned = false, apIndex = null, bootMillis = null))
        return true
    }

    /** True once, when the app owns the hotspot (for a restart after a failed start, which has no clients). */
    @Synchronized
    fun takeIfOwned(): Boolean {
        if (!state.owned) return false
        update(state.copy(owned = false, apIndex = null, bootMillis = null))
        return true
    }

    /** True once after a release when the Wi-Fi client was on before the hotspot; clears the memory. */
    @Synchronized
    fun takeWifiRestore(): Boolean {
        val restore = state.wifiWasEnabled == true
        if (state.wifiWasEnabled != null) update(state.copy(wifiWasEnabled = null))
        return restore
    }

    @Synchronized fun release() = update(HotspotOwnershipState())
}

private class PrefsHotspotOwnershipStore(context: Context) : HotspotOwnershipStore {
    private val prefs = context.applicationContext.getSharedPreferences("livanplay_hotspot_ownership", Context.MODE_PRIVATE)

    override fun load() = HotspotOwnershipState(
        prefs.getBoolean("owned", false),
        if (prefs.contains("wifi_was_enabled")) prefs.getBoolean("wifi_was_enabled", false) else null,
        if (prefs.contains("ap_index")) prefs.getInt("ap_index", 0) else null,
        if (prefs.contains("boot_millis")) prefs.getLong("boot_millis", 0L) else null,
    )

    override fun save(state: HotspotOwnershipState) {
        prefs.edit().apply {
            putBoolean("owned", state.owned)
            state.wifiWasEnabled?.let { putBoolean("wifi_was_enabled", it) } ?: remove("wifi_was_enabled")
            state.apIndex?.let { putInt("ap_index", it) } ?: remove("ap_index")
            state.bootMillis?.let { putLong("boot_millis", it) } ?: remove("boot_millis")
        }.commit()
    }
}

object HotspotOwnership {
    private var tracker = HotspotOwnershipTracker()
    private var attached = false
    private val epoch = HotspotEpoch()

    /** Every hotspot start, release and restart runs here, one at a time. */
    private val sequencer = Executors.newSingleThreadExecutor { task ->
        Thread(task, "hotspot-sequencer").apply { isDaemon = true }
    }

    /** A cancelled start may still bring the AP up a moment later: the next release looks once more. */
    @Volatile private var pendingStart = false
    @Volatile private var pendingWifiBefore: Boolean? = null

    private fun bootMillis(): Long = System.currentTimeMillis() - SystemClock.elapsedRealtime()

    private fun apIndex(): Int? = runCatching { NetworkInterface.getByName("ap0")?.index }.getOrNull()

    /** Loads the persisted ownership once per process; ownership of a hotspot we cannot vouch for is dropped. */
    @Synchronized
    fun attach(context: Context) {
        if (attached) return
        attached = true
        tracker = HotspotOwnershipTracker(PrefsHotspotOwnershipStore(context))
        tracker.reconcile(runCatching { CarHotspotStatus.isEnabled(context) }.getOrNull(), apIndex(), bootMillis())
    }

    val owned: Boolean get() = tracker.owned

    /** A new wireless start or restart: releases queued or running under an older epoch back off. */
    fun newEpoch() { epoch.advance() }

    private fun <T> serialized(block: () -> T): T {
        val future = sequencer.submit(Callable { block() })
        try {
            return future.get()
        } catch (error: ExecutionException) {
            throw error.cause ?: error
        } catch (error: InterruptedException) {
            future.cancel(false)
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Interrupted while waiting for the hotspot sequencer")
        }
    }

    private fun awaitIdle(timeoutMillis: Long) {
        runCatching { sequencer.submit {}.get(timeoutMillis, TimeUnit.MILLISECONDS) }
    }

    /** The Wi-Fi client state to hand to [recordStart]; read it before asking for the hotspot. */
    fun wifiClientEnabled(context: Context): Boolean? = runCatching {
        wifiEnabledOrEnabling(context.applicationContext.getSystemService(WifiManager::class.java)!!)
    }.getOrNull()

    private fun wifiEnabledOrEnabling(wifi: WifiManager): Boolean =
        wifi.wifiState == WifiManager.WIFI_STATE_ENABLED || wifi.wifiState == WifiManager.WIFI_STATE_ENABLING

    /**
     * Starts the hotspot through [enable] and records ownership, serialized with the releases. A release still
     * running is given up to three seconds to finish first. Blocking.
     */
    fun startHotspot(context: Context, enable: () -> CarHotspotTethering.Result): CarHotspotTethering.Result {
        attach(context)
        epoch.advance()
        awaitIdle(3_000)
        return serialized {
            val wifiBefore = wifiClientEnabled(context)
            val initiallyOn = runCatching { CarHotspotStatus.isEnabled(context) }.getOrNull()
            val result = enable()
            recordStart(context, initiallyOn, result, wifiBefore)
            result
        }
    }

    private fun recordStart(context: Context, initiallyOn: Boolean?, result: CarHotspotTethering.Result, wifiBefore: Boolean?) {
        pendingStart = false
        var effective = result
        if (initiallyOn == false && result != CarHotspotTethering.Result.READY) {
            val on = runCatching { CarHotspotStatus.isEnabled(context) }.getOrNull()
            effective = effectiveStartResult(initiallyOn, result, on)
            pendingStart = effective != CarHotspotTethering.Result.READY && result in setOf(
                CarHotspotTethering.Result.CANCELLED, CarHotspotTethering.Result.TIMED_OUT, CarHotspotTethering.Result.FAILED)
            pendingWifiBefore = wifiBefore
        }
        val owning = initiallyOn == false && effective == CarHotspotTethering.Result.READY
        tracker.recordStart(initiallyOn, effective, wifiBefore, if (owning) apIndex() else null, if (owning) bootMillis() else null)
    }

    /**
     * The core of every release, on the sequencer. Skips everything when a newer start began ([token] stale).
     * [restoreWifi] turns the Wi-Fi client back on afterwards if it was on before the hotspot and is not on now.
     */
    private fun release(
        context: Context, token: Int, take: () -> Boolean, restoreWifi: Boolean, awaitPending: Boolean,
        reason: String, log: (String) -> Unit,
    ): Boolean {
        if (!epoch.isCurrent(token)) { log("$reason: skipped, a new start began"); return false }
        if (awaitPending && !tracker.owned && pendingStart) {
            var waited = 0
            while (waited < 5_000 && epoch.isCurrent(token) && runCatching { CarHotspotStatus.isEnabled(context) }.getOrNull() != true) {
                runCatching { Thread.sleep(250) }
                waited += 250
            }
            if (epoch.isCurrent(token) && runCatching { CarHotspotStatus.isEnabled(context) }.getOrNull() == true) {
                tracker.recordStart(false, CarHotspotTethering.Result.READY, pendingWifiBefore, apIndex(), bootMillis())
            }
            pendingStart = false
        }
        val snapshot = tracker.snapshot()
        if (!take()) return false
        val released = runCatching {
            CarHotspotTethering.disable(context, log = log) == CarHotspotTethering.DisableResult.OFF
        }.getOrDefault(false)
        if (!released) {
            tracker.restore(snapshot)
            log("$reason: hotspot released=false wifiRestored=false")
            return false
        }
        var restored = false
        val wifi = runCatching { context.applicationContext.getSystemService(WifiManager::class.java) }.getOrNull()
        if (restoreWifi && wifi != null && tracker.wifiWasEnabled == true) {
            // The system usually brings wlan0 back by itself after the AP stops: give it a moment first.
            var waited = 0
            while (waited < 1_500 && epoch.isCurrent(token) && !runCatching { wifiEnabledOrEnabling(wifi) }.getOrDefault(false)) {
                runCatching { Thread.sleep(250) }
                waited += 250
            }
            if (epoch.isCurrent(token)) {
                val plan = planSessionEnd(true, true, runCatching { wifiEnabledOrEnabling(wifi) }.getOrDefault(false))
                if (plan.restoreWifi) restored = runCatching { @Suppress("DEPRECATION") wifi.setWifiEnabled(true) }.getOrDefault(false)
                tracker.takeWifiRestore()
            }
        }
        log("$reason: hotspot released=true wifiRestored=$restored")
        return true
    }

    /**
     * Switches the hotspot off if the app switched it on and [clients] says nobody is connected, then restores Wi-Fi.
     * Blocking. True when it did; with clients (or an unknown count) it keeps the ownership and returns false.
     */
    fun releaseIfIdle(context: Context, clients: () -> Int?, log: (String) -> Unit = {}): Boolean {
        attach(context)
        val token = epoch.current()
        return serialized {
            release(context, token, { tracker.owned && tracker.takeIfIdle(clients()) }, true, false, "car hotspot release", log)
        }
    }

    /**
     * The phone is gone: queues the release of the hotspot the app switched on, and the Wi-Fi restore. Returns at once;
     * it does nothing if a new wireless start begins before it runs.
     */
    fun releaseIfOwnedAsync(context: Context, reason: String, log: (String) -> Unit = {}) {
        attach(context)
        val token = epoch.current()
        runCatching {
            sequencer.execute {
                runCatching { release(context, token, { tracker.takeIfOwned() }, true, true, reason, log) }
            }
        }
    }

    /** For a failed start: switches our own hotspot off so the next attempt starts it afresh; Wi-Fi memory stays. Blocking. */
    fun restartIfOwned(context: Context, log: (String) -> Unit = {}): Boolean {
        attach(context)
        val token = epoch.current()
        return serialized {
            release(context, token, { tracker.takeIfOwned() }, false, false, "car hotspot restart", log)
        }
    }
}
