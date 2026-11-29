package com.shilapi.xcertplay

import org.junit.Assert.*
import org.junit.Test

class WirelessStartupRetryBudgetTest {
    @Test fun stopsAfterFiveRetriesWithExistingBackoff() {
        val budget = WirelessStartupRetryBudget()
        assertEquals(listOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L), List(5) { budget.nextDelayMillis() })
        assertNull(budget.nextDelayMillis())
        assertEquals(5, budget.retries)
        budget.manualRetry()
        assertEquals(2_000L, budget.nextDelayMillis())
    }

    @Test fun onlyContinuousVideoSessionResetsBudget() {
        val budget = WirelessStartupRetryBudget()
        budget.nextDelayMillis()
        val one = Any()
        assertFalse(budget.resetIfStable(one, 120_000))
        assertTrue(budget.firstFrame(one, 100))
        assertFalse(budget.firstFrame(one, 200))
        assertFalse(budget.resetIfStable(one, 60_099))
        budget.disconnected()
        assertFalse(budget.resetIfStable(one, 60_100))
        val two = Any()
        assertTrue(budget.firstFrame(two, 70_000))
        assertFalse(budget.resetIfStable(one, 130_000))
        assertTrue(budget.resetIfStable(two, 130_000))
        assertEquals(0, budget.retries)
    }
}

class WirelessStartupRetryStepTest {
    @Test fun headUnitBudgetAllowsExactlyOneRetry() {
        val budget = WirelessStartupRetryBudget.forPlatform(ecarxIhu = true)
        assertEquals(2_000L, budget.nextDelayMillis())
        assertNull(budget.nextDelayMillis())
        assertEquals(5, List(5) { WirelessStartupRetryBudget.forPlatform(false).nextDelayMillis() }.filterNotNull().size)
    }

    @Test fun retryStepDependsOnTheFailure() {
        val tcp = com.shilapi.xcertplay.network.WirelessStartupFailure.FIRST_TCP_TIMEOUT
        val notReady = com.shilapi.xcertplay.network.WirelessStartupFailure.HOTSPOT_NOT_READY
        assertEquals(StartupRetryStep.REREAD_CREDENTIALS, startupRetryStep(tcp, true, false, true))
        assertEquals(StartupRetryStep.RESTART_OWN_HOTSPOT, startupRetryStep(notReady, true, true, true))
        assertEquals(StartupRetryStep.NONE, startupRetryStep(notReady, true, false, true))
        assertEquals(StartupRetryStep.NONE, startupRetryStep(tcp, false, true, true))
        assertEquals(StartupRetryStep.NONE, startupRetryStep(null, true, true, true))
        assertEquals(StartupRetryStep.NONE, startupRetryStep(tcp, true, false, false))
    }
}
