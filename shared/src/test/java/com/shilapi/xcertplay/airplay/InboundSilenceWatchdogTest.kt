package com.shilapi.xcertplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InboundSilenceWatchdogTest {
    @Test
    fun staysQuietBeforeSessionIsActive() {
        val watchdog = InboundSilenceWatchdog(5_000)
        watchdog.onInbound(0)
        assertNull(watchdog.check(60_000))
    }

    @Test
    fun countsSilenceFromActivationNotFromOlderTraffic() {
        val watchdog = InboundSilenceWatchdog(5_000)
        watchdog.onInbound(0)
        watchdog.markActive(10_000)
        assertNull(watchdog.check(14_999))
        assertEquals(5_000L, watchdog.check(15_000))
    }

    @Test
    fun inboundTrafficResetsTheClock() {
        val watchdog = InboundSilenceWatchdog(5_000)
        watchdog.markActive(0)
        watchdog.onInbound(4_000)
        assertNull(watchdog.check(8_999))
        watchdog.onInbound(8_000)
        assertNull(watchdog.check(12_999))
        assertEquals(5_001L, watchdog.check(13_001))
    }

    @Test
    fun firesOnlyOnce() {
        val watchdog = InboundSilenceWatchdog(5_000)
        watchdog.markActive(0)
        assertEquals(6_000L, watchdog.check(6_000))
        assertNull(watchdog.check(7_000))
        watchdog.onInbound(8_000)
        assertNull(watchdog.check(20_000))
    }

    @Test
    fun staleTimestampDoesNotMoveClockBackwards() {
        val watchdog = InboundSilenceWatchdog(5_000)
        watchdog.markActive(10_000)
        watchdog.onInbound(1_000)
        assertEquals(5_000L, watchdog.check(15_000))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonPositiveThreshold() {
        InboundSilenceWatchdog(0)
    }
}
