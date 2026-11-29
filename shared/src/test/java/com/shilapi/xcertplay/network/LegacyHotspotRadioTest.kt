package com.shilapi.xcertplay.network

import org.junit.Assert.*
import org.junit.Test

class LegacyHotspotRadioTest {
    @Test fun decodesDriverFrequencyWithoutUsingStationChannel() {
        assertEquals(5745, LegacyHotspotRadio.decodeFrequency(574500000, 1, null))
        assertEquals(5180, LegacyHotspotRadio.decodeFrequency(518, 7, null))
        assertEquals(2412, LegacyHotspotRadio.decodeFrequency(2412, 6, null))
    }
    @Test fun channelOnlyNeedsAnExplicitMatchingBand() {
        assertEquals(5745, LegacyHotspotRadio.decodeFrequency(149, 0, "5 GHz"))
        assertEquals(2484, LegacyHotspotRadio.decodeFrequency(14, 0, "2.4 GHz"))
        assertNull(LegacyHotspotRadio.decodeFrequency(149, 0, null))
        assertNull(LegacyHotspotRadio.decodeFrequency(149, 0, "2.4 GHz"))
        assertNull(LegacyHotspotRadio.decodeFrequency(6, 0, "5 GHz"))
    }
    @Test fun rejectsAutomaticMalformedAndOverflowValues() {
        for ((m,e) in listOf(0 to 0, -1 to 0, 5180 to -1, Int.MAX_VALUE to 9, 574500001 to 1, 5180 to 10))
            assertNull(LegacyHotspotRadio.decodeFrequency(m,e,null))
    }
    @Test fun channelChangesAndMissingReadsRestartSettling() {
        val tracker = LegacyHotspotRadio.Settled()
        assertNull(tracker.observe(5180, 0))
        assertNull(tracker.observe(5745, 1500))
        assertNull(tracker.observe(5745, 3000))
        assertEquals(5745, tracker.observe(5745, 3500))
        assertNull(tracker.observe(null, 4000))
        assertNull(tracker.observe(5745, 4500))
        assertEquals(5745, tracker.observe(5745, 6500))
    }
    @Test fun awaitSettledWithZeroSettleAcceptsTheFirstReading() {
        var pauses = 0
        val value = LegacyHotspotRadio.awaitSettled(timeoutMs = 4_000, pause = { pauses++ }, settleMs = 0) {
            LegacyHotspotRadio.Reading(5745, null)
        }
        assertEquals(5745, value)
        assertEquals(0, pauses)
    }
    @Test fun awaitSettledReturnsStableFrequencyAndMapsToChannel() {
        var now = 0L
        val value = LegacyHotspotRadio.awaitSettled(
            timeoutMs = 4_000, nowMs = { now }, pause = { now += it },
        ) { LegacyHotspotRadio.Reading(5745, null) }
        assertEquals(5745, value)
        assertEquals(149, wifiFrequencyMhzToChannel(value!!))
        assertEquals(
            149,
            observedManualHotspotChannel(0, null, null, null, radioFrequencyMHz = value),
        )
    }

    @Test fun awaitSettledGivesUpOnFlappingOrMissingReads() {
        var now = 0L
        var flip = false
        assertNull(
            LegacyHotspotRadio.awaitSettled(timeoutMs = 4_000, nowMs = { now }, pause = { now += it }) {
                flip = !flip
                LegacyHotspotRadio.Reading(if (flip) 5180 else 5745, null)
            },
        )
        now = 0L
        assertNull(LegacyHotspotRadio.awaitSettled(timeoutMs = 4_000, nowMs = { now }, pause = { now += it }) { LegacyHotspotRadio.Reading(null, "x") })
        assertEquals(0, observedManualHotspotChannel(0, null, null, null, radioFrequencyMHz = null))
    }

    @Test fun publicSourcesWinOverRadioReading() {
        assertEquals(36, observedManualHotspotChannel(36, null, null, null, radioFrequencyMHz = 5745))
        assertEquals(6, observedManualHotspotChannel(0, 2437, null, null, radioFrequencyMHz = 5745))
    }

    @Test fun permanentErrorStopsAfterOneReadWithoutPausing() {
        var reads = 0
        var pauses = 0
        val value = LegacyHotspotRadio.awaitSettled(timeoutMs = 4_000, pause = { pauses++ }) {
            reads++
            LegacyHotspotRadio.Reading(null, "driver frequency query errno=1", permanent = true)
        }
        assertNull(value)
        assertEquals(1, reads)
        assertEquals(0, pauses)
    }

    @Test fun transientErrorKeepsPolling() {
        var now = 0L
        var reads = 0
        LegacyHotspotRadio.awaitSettled(timeoutMs = 1_000, nowMs = { now }, pause = { now += it }) {
            reads++
            LegacyHotspotRadio.Reading(null, "invalid driver response")
        }
        assertTrue(reads > 1)
    }

    @Test fun invalidInterfaceIsPermanent() {
        val reading = LegacyHotspotRadio.read("eth0", null)
        assertTrue(reading.permanent)
        assertNull(reading.frequencyMHz)
    }

    @Test fun cancellationInterruptsPauseWithoutWaitingTheFullInterval() {
        val lock = Object()
        var closed = false
        var cancelled = false
        val started = System.nanoTime()
        val worker = Thread {
            LegacyHotspotRadio.awaitSettled(
                timeoutMs = 60_000, pollMs = 30_000, cancelled = { closed },
                pause = { ms -> synchronized(lock) { if (!closed) lock.wait(ms) } },
            ) { LegacyHotspotRadio.Reading(null, "x") }
            cancelled = true
        }
        worker.start()
        Thread.sleep(200)
        synchronized(lock) { closed = true; lock.notifyAll() }
        worker.join(5_000)
        assertTrue(cancelled)
        assertTrue((System.nanoTime() - started) / 1_000_000 < 5_000)
    }

    @Test fun onlyABareChannelWithoutBandIsPermanentlyUnreadable() {
        assertTrue(LegacyHotspotRadio.isAmbiguousChannel(36, 0, null))
        assertFalse(LegacyHotspotRadio.isAmbiguousChannel(36, 0, "5 GHz"))
        assertFalse(LegacyHotspotRadio.isAmbiguousChannel(5180, 6, null))
        assertFalse(LegacyHotspotRadio.isAmbiguousChannel(0, 0, null))
    }
}
