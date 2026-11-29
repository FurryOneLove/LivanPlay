package com.shilapi.xcertplay.privileged

import com.shilapi.xcertplay.network.CarHotspotTethering.DisableResult
import com.shilapi.xcertplay.network.CarHotspotTethering.Result
import com.shilapi.xcertplay.network.CarHotspotTethering
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HotspotOwnershipTest {
    @Test fun idleHotspotWeSwitchedOnIsReleasedOnce() {
        val tracker = HotspotOwnershipTracker()
        tracker.recordStart(initiallyOn = false, result = Result.READY)
        assertTrue(tracker.takeIfIdle(0)); assertFalse(tracker.takeIfIdle(0))
    }

    @Test fun hotspotWithClientsOrUnknownCountKeepsItsOwner() {
        val tracker = HotspotOwnershipTracker()
        tracker.recordStart(false, Result.READY)
        assertFalse(tracker.takeIfIdle(1)); assertFalse(tracker.takeIfIdle(null))
        assertTrue(tracker.owned)
        assertTrue(tracker.takeIfIdle(0))
    }

    @Test fun someoneElsesHotspotIsNeverSwitchedOff() {
        val tracker = HotspotOwnershipTracker()
        tracker.recordStart(initiallyOn = true, result = Result.READY)
        assertFalse(tracker.takeIfIdle(0)); assertFalse(tracker.takeIfOwned())
        tracker.recordStart(initiallyOn = null, result = Result.READY)
        assertFalse(tracker.takeIfIdle(0))
    }

    @Test fun ownershipAccumulatesOverLaterStartsThatFindTheHotspotOn() {
        val tracker = HotspotOwnershipTracker()
        tracker.recordStart(false, Result.READY)
        tracker.recordStart(true, Result.READY)
        tracker.recordStart(null, Result.READY)
        assertTrue(tracker.owned)
    }

    @Test fun failedStartOfAnOffHotspotIsNotOwnership() {
        val tracker = HotspotOwnershipTracker()
        tracker.recordStart(false, Result.READY)
        tracker.recordStart(false, Result.TIMED_OUT)
        assertFalse(tracker.owned)
    }

    @Test fun restartTakesOwnershipRegardlessOfClients() {
        val tracker = HotspotOwnershipTracker()
        tracker.recordStart(false, Result.READY)
        assertTrue(tracker.takeIfOwned()); assertFalse(tracker.takeIfOwned())
    }

    @Test fun disableWaitsForTheHotspotToGoOff() {
        var on = true; var stops = 0
        val result = CarHotspotTethering.disable(1_000, { true }, { on }, { stops++; on = false })
        assertEquals(DisableResult.OFF, result); assertEquals(1, stops)
    }

    @Test fun disableOfAnAlreadyOffHotspotCallsNothing() {
        assertEquals(DisableResult.OFF, CarHotspotTethering.disable(1_000, { false }, { false }, { error("no") }))
    }

    @Test fun disableReportsMissingPermissionAndPlatformErrors() {
        assertEquals(DisableResult.PERMISSION_REQUIRED, CarHotspotTethering.disable(1_000, { false }, { true }, {}))
        assertEquals(DisableResult.PERMISSION_REQUIRED,
            CarHotspotTethering.disable(1_000, { true }, { true }, { throw SecurityException() }))
        assertEquals(DisableResult.UNSUPPORTED,
            CarHotspotTethering.disable(1_000, { true }, { true }, { throw NoSuchMethodException() }))
        assertEquals(DisableResult.FAILED,
            CarHotspotTethering.disable(1_000, { true }, { true }, { throw IllegalStateException() }))
        assertEquals(DisableResult.TIMED_OUT, CarHotspotTethering.disable(300, { true }, { true }, {}))
    }

    private class MemoryStore(var state: HotspotOwnershipState = HotspotOwnershipState()) : HotspotOwnershipStore {
        override fun load() = state
        override fun save(state: HotspotOwnershipState) { this.state = state }
    }

    @Test fun ownershipSurvivesAProcessRestart() {
        val store = MemoryStore()
        HotspotOwnershipTracker(store).recordStart(false, Result.READY, wifiEnabledBefore = true, apIndex = 7, bootMillis = 1_000L)
        val next = HotspotOwnershipTracker(store)
        assertTrue(next.owned); assertEquals(true, next.wifiWasEnabled)
        assertTrue(next.takeIfOwned())
        val after = HotspotOwnershipTracker(store)
        assertFalse(after.owned)
    }

    @Test fun staleOwnedWhileTheApIsOffIsClearedWithEverythingElse() {
        val store = MemoryStore(HotspotOwnershipState(true, true, 7, 1_000L))
        val tracker = HotspotOwnershipTracker(store)
        tracker.reconcile(apOn = false, currentApIndex = 7, currentBootMillis = 1_000L)
        assertFalse(tracker.owned); assertEquals(null, tracker.wifiWasEnabled)
        assertEquals(HotspotOwnershipState(), store.state)
    }

    @Test fun ownedWhileTheApIsStillOnIsKept() {
        val tracker = HotspotOwnershipTracker(MemoryStore(HotspotOwnershipState(true, false, 7, 1_000L)))
        tracker.reconcile(apOn = true, currentApIndex = 7, currentBootMillis = 20_000L)
        assertTrue(tracker.owned)
    }

    @Test fun ownershipIsDroppedWhenTheApIsADifferentOneOrTheBootChanged() {
        val state = HotspotOwnershipState(true, true, 7, 1_000L)
        assertFalse(ownershipStillValid(state, true, currentApIndex = 8, currentBootMillis = 1_000L))
        assertFalse(ownershipStillValid(state, true, currentApIndex = 7, currentBootMillis = 40_000L))
        assertFalse(ownershipStillValid(state, true, currentApIndex = null, currentBootMillis = 1_000L))
        assertFalse(ownershipStillValid(state.copy(apIndex = null), true, 7, 1_000L))
        assertTrue(ownershipStillValid(state, null, currentApIndex = 7, currentBootMillis = 1_029L))
    }

    @Test fun aRestartReleaseKeepsTheWifiMemoryAndTheNextStartDoesNotOverwriteIt() {
        val tracker = HotspotOwnershipTracker(MemoryStore())
        tracker.recordStart(false, Result.READY, wifiEnabledBefore = true)
        assertTrue(tracker.takeIfOwned())
        tracker.recordStart(false, Result.READY, wifiEnabledBefore = false)
        assertTrue(tracker.takeWifiRestore())
    }

    @Test fun cancelledOrTimedOutStartCountsAsOursOnlyWhenTheApCameUp() {
        assertEquals(Result.READY, effectiveStartResult(false, Result.CANCELLED, true))
        assertEquals(Result.READY, effectiveStartResult(false, Result.TIMED_OUT, true))
        assertEquals(Result.CANCELLED, effectiveStartResult(false, Result.CANCELLED, false))
        assertEquals(Result.CANCELLED, effectiveStartResult(false, Result.CANCELLED, null))
        assertEquals(Result.PERMISSION_REQUIRED, effectiveStartResult(false, Result.PERMISSION_REQUIRED, true))
        assertEquals(Result.UNSUPPORTED, effectiveStartResult(false, Result.UNSUPPORTED, true))
        assertEquals(Result.CANCELLED, effectiveStartResult(true, Result.CANCELLED, true))
    }

    @Test fun aReleaseFromAnOlderEpochIsNotCurrent() {
        val epoch = HotspotEpoch()
        val token = epoch.current()
        assertTrue(epoch.isCurrent(token))
        epoch.advance()
        assertFalse(epoch.isCurrent(token))
        assertTrue(epoch.isCurrent(epoch.current()))
    }

    @Test fun snapshotRestoreKeepsOwnershipAfterAFailedDisable() {
        val tracker = HotspotOwnershipTracker(MemoryStore())
        tracker.recordStart(false, Result.READY, true, 7, 1_000L)
        val snapshot = tracker.snapshot()
        assertTrue(tracker.takeIfOwned())
        tracker.restore(snapshot)
        assertTrue(tracker.owned); assertEquals(true, tracker.wifiWasEnabled)
    }

    @Test fun aHotspotTheUserTurnedOnIsNeverReleasedEvenAfterARestart() {
        val store = MemoryStore()
        HotspotOwnershipTracker(store).recordStart(true, Result.READY, wifiEnabledBefore = true)
        val next = HotspotOwnershipTracker(store)
        assertFalse(next.owned); assertFalse(next.takeIfOwned())
    }

    @Test fun wifiRestoreIsRememberedOnlyOnceAfterARelease() {
        val tracker = HotspotOwnershipTracker(MemoryStore())
        tracker.recordStart(false, Result.READY, wifiEnabledBefore = true)
        tracker.recordStart(true, Result.READY, wifiEnabledBefore = false)
        assertTrue(tracker.takeIfOwned()); assertTrue(tracker.takeWifiRestore()); assertFalse(tracker.takeWifiRestore())
    }

    @Test fun sessionEndReleasesOwnedHotspotAndRestoresWifiOnlyIfItWasOn() {
        assertEquals(SessionEndPlan(true, true), planSessionEnd(true, true, wifiEnabledOrEnabling = false))
        assertEquals(SessionEndPlan(true, false), planSessionEnd(true, true, wifiEnabledOrEnabling = true))
        assertEquals(SessionEndPlan(true, false), planSessionEnd(true, false, wifiEnabledOrEnabling = false))
        assertEquals(SessionEndPlan(true, false), planSessionEnd(true, null, wifiEnabledOrEnabling = false))
        assertEquals(SessionEndPlan(false, false), planSessionEnd(false, true, wifiEnabledOrEnabling = false))
    }
}
