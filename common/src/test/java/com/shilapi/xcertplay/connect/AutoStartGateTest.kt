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
        // Bluetooth was not connected at the stop: a later connection is a new decision.
        assertEquals(Decision.Launch(Mode.WIRELESS), gate.onBtEdge(true, false, false, true))
        now += minutes(1)
        gate.onUsbDetached()
        assertEquals(Decision.Launch(Mode.WIRED), gate.onUsbIphone(true, false))
    }

    @Test fun bluetoothBlockEndsWhenBluetoothReadsDisconnected() {
        val gate = gate()
        gate.onManualStop(usbPresent = false, btConnected = true)
        assertEquals(ignored(Reason.MANUAL_STOP), gate.onBtEdge(true, false, false, true))
        gate.onBtDisconnected()
        assertEquals(Decision.Launch(Mode.WIRELESS), gate.onBtEdge(true, false, false, true))
    }

    @Test fun unknownBluetoothStateCountsAsPresent() {
        val gate = gate()
        gate.onManualStop(usbPresent = false, btConnected = null)
        assertEquals(ignored(Reason.MANUAL_STOP), gate.onBtEdge(true, false, false, true))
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
}
