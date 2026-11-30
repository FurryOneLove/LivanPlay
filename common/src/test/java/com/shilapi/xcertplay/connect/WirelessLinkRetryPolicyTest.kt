package com.shilapi.xcertplay.connect

import com.shilapi.xcertplay.connect.IphoneWaitPolicy.Poll
import com.shilapi.xcertplay.connect.WirelessLinkRetryPolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WirelessLinkRetryPolicyTest {
    @Test fun connectedLinkRetriesWithTheBackoffAndTheLongTimeout() {
        val policy = WirelessLinkRetryPolicy()
        assertNull(policy.rfcommTimeoutMillis)
        assertFalse(policy.retrying)
        var now = 0L
        val delays = mutableListOf<Long>()
        repeat(6) { index ->
            val decision = policy.onUnreachable(Poll.CONNECTED, now) as Decision.Retry
            assertEquals(index + 1, decision.attempt)
            assertEquals(8_000L, decision.rfcommTimeoutMillis)
            delays += decision.delayMillis
            now += decision.delayMillis + 8_000
        }
        assertEquals(listOf(3_000L, 5_000L, 8_000L, 13_000L, 20_000L, 30_000L), delays)
        assertTrue(policy.retrying)
        assertEquals(8_000L, policy.rfcommTimeoutMillis)
    }

    @Test fun lastBackoffRepeatsUntilTheBudgetIsSpent() {
        val policy = WirelessLinkRetryPolicy()
        var now = 0L
        var retries = 0
        while (true) {
            val decision = policy.onUnreachable(Poll.CONNECTED, now)
            if (decision !is Decision.Retry) {
                assertEquals(Decision.Exhausted, decision)
                break
            }
            retries += 1
            if (retries > 6) assertEquals(30_000L, decision.delayMillis)
            now += decision.delayMillis + 8_000
        }
        assertTrue(retries in 6..10)
        assertTrue(now <= WirelessLinkRetryPolicy.TOTAL_BUDGET_MILLIS + 40_000)
        assertFalse(policy.retrying)
    }

    @Test fun lostLinkGoesToTheWaitAndStartsOver() {
        val policy = WirelessLinkRetryPolicy()
        policy.onUnreachable(Poll.CONNECTED, 0)
        assertEquals(Decision.WaitForIphone, policy.onUnreachable(Poll.NOT_CONNECTED, 11_000))
        assertFalse(policy.retrying)
        assertEquals(3_000L, (policy.onUnreachable(Poll.CONNECTED, 50_000) as Decision.Retry).delayMillis)
    }

    @Test fun unreadableLinkKeepsTodaysBehaviour() {
        val policy = WirelessLinkRetryPolicy()
        policy.onUnreachable(Poll.CONNECTED, 0)
        assertEquals(Decision.Unreadable, policy.onUnreachable(Poll.UNAVAILABLE, 11_000))
        assertFalse(policy.retrying)
        assertNull(policy.rfcommTimeoutMillis)
    }

    @Test fun resetEndsTheSequence() {
        val policy = WirelessLinkRetryPolicy()
        policy.onUnreachable(Poll.CONNECTED, 0)
        policy.reset()
        assertEquals(1, (policy.onUnreachable(Poll.CONNECTED, 100_000) as Decision.Retry).attempt)
    }

    @Test fun newBondSettlesForFourSeconds() {
        val clock = WirelessSettleClock()
        assertEquals(0, clock.remainingMillis(1_000))
        clock.noteBond(1_000)
        assertEquals(4_000, clock.remainingMillis(1_000))
        assertEquals(1_000, clock.remainingMillis(4_000))
        assertEquals(0, clock.remainingMillis(5_000))
        assertEquals(WirelessSettleClock.Cause.BOND, clock.cause())
    }

    @Test fun plainLinkEdgeSettlesForOneAndAHalfSeconds() {
        val clock = WirelessSettleClock()
        clock.noteLinkEdge(10_000)
        assertEquals(1_500, clock.remainingMillis(10_000))
        assertEquals(WirelessSettleClock.Cause.LINK, clock.cause())
    }

    @Test fun aLinkEdgeInsideTheBondWindowDoesNotShortenIt() {
        val clock = WirelessSettleClock()
        clock.noteBond(0)
        clock.noteLinkEdge(1_000)
        assertEquals(3_000, clock.remainingMillis(1_000))
        assertEquals(WirelessSettleClock.Cause.BOND, clock.cause())
        // A later edge that ends after the bond window extends it.
        clock.noteLinkEdge(3_500)
        assertEquals(1_500, clock.remainingMillis(3_500))
    }
}
