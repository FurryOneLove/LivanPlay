package com.shilapi.xcertplay.connect

import com.shilapi.xcertplay.connect.AutoStartGate.Decision
import com.shilapi.xcertplay.connect.AutoStartGate.Mode
import com.shilapi.xcertplay.connect.AutoStartGate.Reason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoStartGateTest {
    private var now = 1_000_000L
    private var boot = 76
    private val store = InMemoryAutoStartStore()
    private fun gate(s: AutoStartStore = store) = AutoStartGate(s, { now }, { boot })

    private fun ignored(reason: Reason) = Decision.Ignore(reason)
    private fun minutes(n: Long) = n * 60_000L

    @Test fun disabledIgnoresEveryTrigger() {
        val gate = gate()
        assertEquals(ignored(Reason.DISABLED), gate.onUsbIphone(enabled = false, hostAlive = false))
        assertEquals(ignored(Reason.DISABLED), gate.onBtEdge(false, false, usbPresent = false, wirelessPossible = true))
    }

    @Test fun aliveHostIgnoresTriggers() {
        val gate = gate()
        assertEquals(ignored(Reason.HOST_ALIVE), gate.onUsbIphone(true, hostAlive = true))
        assertEquals(ignored(Reason.HOST_ALIVE), gate.onBtEdge(true, true, false, true))
    }

    @Test fun cableLaunchesWiredAndBluetoothLaunchesWireless() {
        assertEquals(Decision.Launch(Mode.WIRED), gate().onUsbIphone(true, false))
        now += minutes(1)
        assertEquals(Decision.Launch(Mode.WIRELESS), gate().onBtEdge(true, false, usbPresent = false, wirelessPossible = true))
    }

    @Test fun wireless_needsReadyConfiguration() {
        assertEquals(ignored(Reason.WIRELESS_NOT_READY), gate().onBtEdge(true, false, false, wirelessPossible = false))
    }

    @Test fun wiredWinsOverWireless() {
        assertEquals(Decision.Launch(Mode.WIRED), gate().onBtEdge(true, false, usbPresent = true, wirelessPossible = true))
    }

    @Test fun manualStopBlocksOnlyThePresentLinksUntilTheyDrop() {
        val gate = gate()
        gate.onManualStop(usbPresent = true, btConnected = false)
        assertEquals(ignored(Reason.MANUAL_STOP), gate.onUsbIphone(true, false))
        // Bluetooth was not connected at the stop: a later connection (after the 60 s flap guard) is a new decision.
        now += AutoStartGate.BT_IGNORE_AFTER_STOP_MILLIS
        assertEquals(Decision.Launch(Mode.WIRELESS), gate.onBtEdge(true, false, false, true))
        now += minutes(1)
        gate.onUsbReading(false)
        now += 10_000
        gate.onUsbReading(false)
        assertEquals(Decision.Launch(Mode.WIRED), gate.onUsbIphone(true, false))
    }

    @Test fun bluetoothBlockEndsWhenBluetoothReadsDisconnected() {
        val gate = gate()
        gate.onManualStop(usbPresent = false, btConnected = true)
        assertEquals(ignored(Reason.MANUAL_STOP), gate.onBtEdge(true, false, false, true))
        gate.onBtState(false)
        now += AutoStartGate.BT_ABSENT_MILLIS
        gate.onBtState(false)
        assertEquals(Decision.Launch(Mode.WIRELESS), gate.onBtEdge(true, false, false, true))
    }

    @Test fun unknownBluetoothStateCountsAsPresent() {
        val gate = gate()
        gate.onManualStop(usbPresent = false, btConnected = null)
        assertEquals(ignored(Reason.MANUAL_STOP), gate.onBtEdge(true, false, false, true))
    }

    // --- 1: the Bluetooth block survives a transient drop ---

    @Test fun aBriefBluetoothDropDoesNotClearTheBlock() {
        val gate = gate()
        gate.onManualStop(usbPresent = false, btConnected = true)
        gate.onBtState(false)
        now += 30_000
        gate.onBtState(false)
        now += 60_000
        gate.onBtState(true) // came back: the run is broken
        assertTrue(gate.blocked().blockedBluetooth)
        now += 61_000
        assertEquals(ignored(Reason.MANUAL_STOP), gate.onBtEdge(true, false, false, true))
        // A second drop restarts the 120 s count from its own first reading.
        gate.onBtState(false)
        now += 119_000
        gate.onBtState(false)
        assertTrue(gate.blocked().blockedBluetooth)
        now += 1_000
        gate.onBtState(false)
        assertFalse(gate.blocked().blockedBluetooth)
    }

    @Test fun bluetoothBlockClearsAfter120SecondsFromTheFirstDisconnect() {
        val gate = gate()
        gate.onManualStop(false, true)
        now += AutoStartGate.BT_IGNORE_AFTER_STOP_MILLIS
        gate.onBtState(false)
        now += AutoStartGate.BT_ABSENT_MILLIS - 1
        gate.onBtState(false)
        assertTrue(gate.blocked().blockedBluetooth)
        now += 1
        gate.onBtState(false)
        assertFalse(gate.blocked().blockedBluetooth)
        assertEquals(Decision.Launch(Mode.WIRELESS), gate.onBtEdge(true, false, false, true))
    }

    @Test fun bluetoothEdgesAreIgnoredForSixtySecondsAfterAManualStop() {
        val gate = gate()
        gate.onManualStop(usbPresent = false, btConnected = false)
        now += 59_000
        assertEquals(ignored(Reason.MANUAL_STOP), gate.onBtEdge(true, false, false, true))
        assertEquals(ignored(Reason.MANUAL_STOP), gate.onBtEdge(true, false, usbPresent = true, wirelessPossible = true))
        now += 1_000
        assertEquals(Decision.Launch(Mode.WIRELESS), gate.onBtEdge(true, false, false, true))
    }

    // --- 2: the USB block and wired re-enumeration ---

    @Test fun wiredStopBlocksUsbEvenWhenThePhoneIsMissingFromTheList() {
        val gate = gate()
        gate.onManualStop(usbPresent = false, btConnected = false, wired = true)
        assertEquals(ignored(Reason.MANUAL_STOP), gate.onUsbIphone(true, false))
    }

    @Test fun usbBlockNeedsTenSecondsOfContinuousAbsence() {
        val gate = gate()
        gate.onManualStop(usbPresent = true, btConnected = false)
        gate.onUsbReading(false)
        now += 9_999
        gate.onUsbReading(false)
        assertTrue(gate.blocked().blockedUsb)
        // Re-attached: the absence run is cancelled.
        gate.onUsbReading(true)
        now += 5_000
        gate.onUsbReading(false)
        now += 9_999
        gate.onUsbReading(false)
        assertTrue(gate.blocked().blockedUsb)
        now += 1
        gate.onUsbReading(false)
        assertFalse(gate.blocked().blockedUsb)
    }

    @Test fun anAttachCancelsTheUsbAbsenceRun() {
        val gate = gate()
        gate.onManualStop(true, false)
        gate.onUsbReading(false)
        now += 8_000
        assertEquals(ignored(Reason.MANUAL_STOP), gate.onUsbIphone(true, false))
        now += 8_000
        gate.onUsbReading(false)
        assertTrue(gate.blocked().blockedUsb)
    }

    // --- 4: stale baseline is not an edge (service-side); the gate keeps the rest of the stop state ---

    @Test fun manualStopResetsTheDownRunsAndStateSurvivesReload() {
        val gate = gate()
        gate.onBtState(false); gate.onUsbReading(false)
        gate.onManualStop(true, true)
        val state = AutoStartState.decode(store.load().encode())
        assertEquals(AutoStartState.NEVER, state.btDownSince)
        assertEquals(AutoStartState.NEVER, state.usbDownSince)
        assertEquals(now, state.lastManualStopAt)
    }

    // --- 8: dedupe exception ---

    @Test fun aCablePluggedRightAfterABluetoothLaunchIsNotADuplicate() {
        val gate = gate()
        assertEquals(Decision.Launch(Mode.WIRELESS), gate.onBtEdge(true, false, false, true))
        now += 3_000
        assertEquals(Decision.Launch(Mode.WIRED), gate.onUsbIphone(true, false))
        // ... but a second cable event right after that is.
        now += 2_000
        assertEquals(ignored(Reason.RECENT_LAUNCH), gate.onUsbIphone(true, false))
    }

    @Test fun aBluetoothEventRightAfterAWiredLaunchIsStillADuplicate() {
        val gate = gate()
        assertEquals(Decision.Launch(Mode.WIRED), gate.onUsbIphone(true, false))
        now += 3_000
        assertEquals(ignored(Reason.RECENT_LAUNCH), gate.onBtEdge(true, false, false, true))
    }

    @Test fun wiredAfterWirelessStillCountsAgainstTheBudget() {
        val gate = gate()
        gate.onBtEdge(true, false, false, true); now += 3_000
        gate.onUsbIphone(true, false); now += 20_000
        gate.onUsbIphone(true, false); now += 20_000
        assertEquals(ignored(Reason.BUDGET_EXHAUSTED), gate.onUsbIphone(true, false))
    }

    @Test fun twoGateInstancesOverOneStoreAgree() {
        val a = gate(); val b = gate()
        a.onManualStop(true, true)
        assertEquals(ignored(Reason.MANUAL_STOP), b.onUsbIphone(true, false))
    }

    // --- 10: a swipe with nothing running sets no block ---

    @Test fun aSwipeWithoutASessionOrHostSetsNoBlock() {
        val gate = gate()
        gate.onManualStop(usbPresent = true, btConnected = true, wired = true, sessionOrHostExisted = false)
        assertFalse(gate.blocked().blockedUsb)
        assertFalse(gate.blocked().blockedBluetooth)
        assertEquals(Decision.Launch(Mode.WIRED), gate.onUsbIphone(true, false))
    }

    @Test fun aSwipeWithASessionBlocks() {
        val gate = gate()
        gate.onManualStop(usbPresent = true, btConnected = true, sessionOrHostExisted = true)
        assertTrue(gate.blocked().blockedUsb)
        assertTrue(gate.blocked().blockedBluetooth)
    }

    // --- camera-deferred launches (5) and failed launches (3) ---

    @Test fun aDeferredLaunchIsAllowedOnlyWhileEnabledAndNotBlocked() {
        val gate = gate()
        assertTrue(gate.stillAllowed(true, Mode.WIRED))
        assertFalse(gate.stillAllowed(false, Mode.WIRED))
        gate.onManualStop(usbPresent = true, btConnected = false)
        assertFalse(gate.stillAllowed(true, Mode.WIRED))
        assertTrue(gate.stillAllowed(true, Mode.WIRELESS))
    }

    @Test fun aLaunchCountsOnceAgainstTheBudgetEvenIfItFails() {
        val gate = gate()
        gate.onBtEdge(true, false, false, true)
        assertEquals(1, gate.blocked().launches.size)
        now += 20_000
        gate.onBtEdge(true, false, false, true)
        assertFalse(gate.budgetExhausted())
    }

    // --- 3: target selection, 6: deferred setup ---

    @Test fun targetIsTheChosenPhoneThenTheLastSessionPhoneThenNone() {
        assertEquals(setOf("AA:BB"), AutoStartTargets.select("aa:bb", "CC:DD"))
        assertEquals(setOf("CC:DD"), AutoStartTargets.select(null, "cc:dd"))
        assertEquals(setOf("CC:DD"), AutoStartTargets.select(" ", "CC:DD"))
        assertTrue(AutoStartTargets.select(null, null).isEmpty())
        assertTrue(AutoStartTargets.select("", "").isEmpty())
    }

    @Test fun aBluetoothEventCountsOnlyForATarget() {
        val targets = AutoStartTargets.select("aa:bb", null)
        assertTrue(AutoStartTargets.isTargetEvent("AA:BB", targets))
        assertFalse(AutoStartTargets.isTargetEvent("CC:DD", targets))
        assertFalse(AutoStartTargets.isTargetEvent(null, targets))
        assertFalse(AutoStartTargets.isTargetEvent("AA:BB", emptySet()))
    }

    @Test fun aBluetoothEventStartIsStillSubjectToTheStopGuardAndBlock() {
        val gate = gate()
        gate.onManualStop(usbPresent = false, btConnected = true)
        now += 10_000 // the link flaps back within the guard
        assertEquals(ignored(Reason.MANUAL_STOP), gate.onBtEdge(true, false, false, true))
        now += 61_000 // past the guard, the block still holds
        assertEquals(ignored(Reason.MANUAL_STOP), gate.onBtEdge(true, false, false, true))
    }

    @Test fun sessionPhoneIsTheUniqueConnectedIphoneElseTheChosenOne() {
        assertEquals("AA:BB", AutoStartTargets.sessionPhone(null, listOf("aa:bb")))
        assertEquals("AA:BB", AutoStartTargets.sessionPhone("CC:DD", listOf("AA:BB")))
        assertEquals("CC:DD", AutoStartTargets.sessionPhone("cc:dd", listOf("AA:BB", "EE:FF")))
        assertEquals(null, AutoStartTargets.sessionPhone(null, listOf("AA:BB", "EE:FF")))
        assertEquals(null, AutoStartTargets.sessionPhone(null, emptyList()))
    }

    @Test fun setupWaitsForAnIdlePollOnceAndNeverRunsMidSession() {
        val setup = DeferredSetup()
        assertFalse(setup.onRequest(busy = true))
        assertFalse(setup.onPoll(busy = true))
        assertTrue(setup.onPoll(busy = false))
        assertFalse(setup.onPoll(busy = false))
        // A second busy request in the same boot is not retried again.
        assertFalse(setup.onRequest(busy = true))
        assertFalse(setup.onPoll(busy = false))
        assertTrue(DeferredSetup().onRequest(busy = false))
    }

    @Test fun manualStopEndsOnNewBootOrManualConnect() {
        val gate = gate()
        gate.onManualStop(true, true)
        boot = 77
        assertEquals(Decision.Launch(Mode.WIRED), gate.onUsbIphone(true, false))

        now += minutes(1)
        gate.onManualStop(true, true)
        gate.onUserStarted()
        assertEquals(Decision.Launch(Mode.WIRED), gate.onUsbIphone(true, false))
    }

    @Test fun fourthLaunchInFifteenMinutesIsBlockedAndSessionActiveResets() {
        val gate = gate()
        repeat(3) {
            assertEquals(Decision.Launch(Mode.WIRED), gate.onUsbIphone(true, false))
            now += 20_000
        }
        assertTrue(gate.budgetExhausted())
        assertEquals(ignored(Reason.BUDGET_EXHAUSTED), gate.onUsbIphone(true, false))
        gate.onSessionActive()
        assertFalse(gate.budgetExhausted())
        assertEquals(Decision.Launch(Mode.WIRED), gate.onUsbIphone(true, false))
    }

    @Test fun budgetRecoversAfterTheWindow() {
        val gate = gate()
        repeat(3) { gate.onUsbIphone(true, false); now += 20_000 }
        assertEquals(ignored(Reason.BUDGET_EXHAUSTED), gate.onUsbIphone(true, false))
        now += AutoStartGate.WINDOW_MILLIS
        assertEquals(Decision.Launch(Mode.WIRED), gate.onUsbIphone(true, false))
    }

    @Test fun budgetAlsoResetsOnManualConnectAndNewBoot() {
        val gate = gate()
        repeat(3) { gate.onUsbIphone(true, false); now += 20_000 }
        gate.onUserStarted()
        assertFalse(gate.budgetExhausted())
        repeat(3) { gate.onUsbIphone(true, false); now += 20_000 }
        boot = 80
        assertFalse(gate.budgetExhausted())
    }

    @Test fun aSecondTriggerRightAfterALaunchIsADuplicate() {
        val gate = gate()
        assertEquals(Decision.Launch(Mode.WIRED), gate.onUsbIphone(true, false))
        now += 2_000
        assertEquals(ignored(Reason.RECENT_LAUNCH), gate.onUsbIphone(true, false))
    }

    @Test fun stateSurvivesReloadFromTheStore() {
        val first = gate()
        repeat(3) { first.onUsbIphone(true, false); now += 20_000 }
        first.onManualStop(true, true)
        val reloaded = gate(InMemoryAutoStartStore(AutoStartState.decode(store.load().encode())))
        assertTrue(reloaded.budgetExhausted())
        assertEquals(ignored(Reason.MANUAL_STOP), reloaded.onUsbIphone(true, false))
    }

    @Test fun malformedStoredStateReadsAsEmpty() {
        assertEquals(AutoStartState(), AutoStartState.decode("garbage"))
        assertEquals(AutoStartState(), AutoStartState.decode(null))
    }

    // --- P2: block expiry on reconnect without an intermediate negative poll ---

    @Test fun bluetoothBlockExpiresOnReconnectWithoutIntermediatePoll() {
        val gate = gate()
        gate.onManualStop(usbPresent = false, btConnected = true)
        gate.onBtState(false)
        // 121 seconds pass with no poll in between; Bluetooth reconnects directly.
        now += AutoStartGate.BT_ABSENT_MILLIS + 1_000L
        gate.onBtState(true)
        assertFalse(gate.blocked().blockedBluetooth)
        assertEquals(Decision.Launch(Mode.WIRELESS), gate.onBtEdge(true, false, false, true))
    }

    @Test fun bluetoothBlockExpiresDirectlyInOnBtEdgeAtExact120sBoundary() {
        val gate = gate()
        gate.onManualStop(usbPresent = false, btConnected = true)
        gate.onBtState(false)
        now += AutoStartGate.BT_ABSENT_MILLIS
        assertEquals(Decision.Launch(Mode.WIRELESS), gate.onBtEdge(true, false, false, true))
        assertFalse(gate.blocked().blockedBluetooth)
    }

    @Test fun bluetoothBlockStaysActiveAt119999msOnReconnect() {
        val gate = gate()
        gate.onManualStop(usbPresent = false, btConnected = true)
        gate.onBtState(false)
        now += AutoStartGate.BT_ABSENT_MILLIS - 1L
        gate.onBtState(true)
        assertTrue(gate.blocked().blockedBluetooth)
        assertEquals(ignored(Reason.MANUAL_STOP), gate.onBtEdge(true, false, false, true))
    }

    @Test fun usbBlockExpiresOnReattachWithoutIntermediatePoll() {
        val gate = gate()
        gate.onManualStop(usbPresent = true, btConnected = false)
        gate.onUsbReading(false)
        // 11 seconds pass with no negative poll in between; USB re-attaches directly.
        now += AutoStartGate.USB_ABSENT_MILLIS + 1_000L
        assertEquals(Decision.Launch(Mode.WIRED), gate.onUsbIphone(true, false))
        assertFalse(gate.blocked().blockedUsb)
    }

    @Test fun usbBlockExpiresAtExact10sBoundaryAndSurvivesProcessRestart() {
        val gate = gate()
        gate.onManualStop(usbPresent = true, btConnected = false)
        gate.onUsbReading(false)
        val reloaded = gate(InMemoryAutoStartStore(AutoStartState.decode(store.load().encode())))
        now += AutoStartGate.USB_ABSENT_MILLIS
        reloaded.onUsbReading(true)
        assertFalse(reloaded.blocked().blockedUsb)
        assertEquals(Decision.Launch(Mode.WIRED), reloaded.onUsbIphone(true, false))
    }

    @Test fun usbBlockStaysActiveAt9999msOnReattachForReenumerationProtection() {
        val gate = gate()
        gate.onManualStop(usbPresent = true, btConnected = false)
        gate.onUsbReading(false)
        now += AutoStartGate.USB_ABSENT_MILLIS - 1L
        assertEquals(ignored(Reason.MANUAL_STOP), gate.onUsbIphone(true, false))
        assertTrue(gate.blocked().blockedUsb)
    }

    @Test fun previewBtEdgeDoesNotConsumeBudgetOrLastLaunchTimestamp() {
        val gate = gate()
        assertEquals(Decision.Launch(Mode.WIRELESS), gate.previewBtEdge(true, false, false, true))
        assertTrue(gate.blocked().launches.isEmpty())
        assertEquals(AutoStartState.NEVER, gate.blocked().lastLaunchAt)
        // Actual launch still succeeds immediately after preview.
        assertEquals(Decision.Launch(Mode.WIRELESS), gate.onBtEdge(true, false, false, true))
        assertEquals(1, gate.blocked().launches.size)
    }

    // --- P2: stale last-session phone fallback vs explicit choice ---

    @Test fun unbondedLastSessionFallsBackToRemainingBondedCandidates() {
        val targets = AutoStartTargets.select(
            chosen = null,
            lastSession = "AA:BB:CC:DD:EE:01",
            bondedCandidates = listOf("AA:BB:CC:DD:EE:02", "AA:BB:CC:DD:EE:03"),
            bondedAddresses = setOf("AA:BB:CC:DD:EE:02", "AA:BB:CC:DD:EE:03"),
        )
        assertEquals(setOf("AA:BB:CC:DD:EE:02", "AA:BB:CC:DD:EE:03"), targets)
    }

    @Test fun unreadableBondedListDoesNotDiscardLastSessionPhone() {
        val targets = AutoStartTargets.select(
            chosen = null,
            lastSession = "AA:BB:CC:DD:EE:01",
            bondedCandidates = listOf("AA:BB:CC:DD:EE:02"),
            bondedAddresses = null,
        )
        assertEquals(setOf("AA:BB:CC:DD:EE:01"), targets)
    }

    @Test fun stillBondedLastSessionRemainsPreferredOverOtherCandidates() {
        val targets = AutoStartTargets.select(
            chosen = null,
            lastSession = "aa:bb:cc:dd:ee:01",
            bondedCandidates = listOf("AA:BB:CC:DD:EE:01", "AA:BB:CC:DD:EE:02"),
            bondedAddresses = setOf("AA:BB:CC:DD:EE:01", "AA:BB:CC:DD:EE:02"),
        )
        assertEquals(setOf("AA:BB:CC:DD:EE:01"), targets)
    }

    @Test fun explicitChosenPhoneNeverFallsBackToOtherCandidates() {
        val targets = AutoStartTargets.select(
            chosen = "AA:BB:CC:DD:EE:99",
            lastSession = "AA:BB:CC:DD:EE:01",
            bondedCandidates = listOf("AA:BB:CC:DD:EE:02"),
            bondedAddresses = setOf("AA:BB:CC:DD:EE:02"),
        )
        assertEquals(setOf("AA:BB:CC:DD:EE:99"), targets)
    }
}
