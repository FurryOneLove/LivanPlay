package com.shilapi.xcertplay.navigation

import java.io.ByteArrayOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteGuidanceOutputTest {
    private val events = mutableListOf<RouteGuidanceEvent>()
    private val logs = mutableListOf<String>()
    private val output = RouteGuidanceOutput({ events += it }, { logs += it })

    private fun feedRoute() {
        output.accept(
            RouteGuidanceState.ROUTE_GUIDANCE_MANEUVER_UPDATE,
            tlvs(tlv(0x01, 0, 7), tlv(0x03, 2), tlv(0x08, 0)),
        )
        output.accept(
            RouteGuidanceState.ROUTE_GUIDANCE_UPDATE,
            tlvs(tlv(0x01, 1), tlv(0x0a, 0, 0, 0, 150), tlv(0x0d, 0, 7)),
        )
    }

    @Test fun aRouteIsSentAtOnceAndLogged() {
        feedRoute()
        output.tick(0, 1_000)
        assertTrue(events.single() is RouteGuidanceEvent.Live)
        assertEquals(listOf("route broadcast: live maneuver=RIGHT toManeuver=150"), logs)
    }

    @Test fun anUnchangedRouteIsRepeatedEveryTwoSeconds() {
        feedRoute()
        output.tick(0, 1_000)
        output.tick(1_000, 1_001)
        assertEquals(1, events.size)
        output.tick(2_000, 1_002)
        assertEquals(2, events.size)
        output.tick(3_000, 1_003)
        assertEquals(2, events.size)
        output.tick(4_000, 1_004)
        assertEquals(3, events.size)
    }

    @Test fun nothingIsSentWithoutARoute() {
        output.tick(0, 1_000)
        output.tick(5_000, 1_005)
        assertTrue(events.isEmpty())
        assertTrue(logs.isEmpty())
    }

    private fun distance(meters: Int) = output.accept(
        RouteGuidanceState.ROUTE_GUIDANCE_UPDATE,
        tlvs(tlv(0x01, 1), tlv(0x0a, 0, 0, meters ushr 8, meters and 0xff), tlv(0x0d, 0, 7)),
    )

    private fun lastDistance() = (events.last() as RouteGuidanceEvent.Live).message.distanceToManeuver

    @Test fun aChangedManeuverIsSentImmediately() {
        feedRoute()
        output.tick(0, 1_000)
        output.accept(
            RouteGuidanceState.ROUTE_GUIDANCE_MANEUVER_UPDATE,
            tlvs(tlv(0x01, 0, 7), tlv(0x03, 3), tlv(0x08, 0)),
        )
        output.tick(100, 1_000)
        assertEquals(2, events.size)
        assertEquals(
            false,
            (events[0] as RouteGuidanceEvent.Live).message.maneuver == (events[1] as RouteGuidanceEvent.Live).message.maneuver,
        )
    }

    @Test fun aBurstOfDistanceChangesIsSentAtMostEveryHalfSecond() {
        feedRoute()
        output.tick(0, 1_000)
        for (t in 50..1_000 step 50) {
            distance(150 - t / 50)
            output.tick(t.toLong(), 1_000)
        }
        // Sent at 0, 500 and 1000 ms: 20 changes, 3 events.
        assertEquals(3, events.size)
        assertEquals(150 - 10, (events[1] as RouteGuidanceEvent.Live).message.distanceToManeuver)
    }

    @Test fun theFinalDistanceIsDeliveredOnTheNextTick() {
        feedRoute()
        output.tick(0, 1_000)
        distance(80)
        output.tick(100, 1_000)
        assertEquals(1, events.size)
        output.tick(600, 1_000)
        assertEquals(2, events.size)
        assertEquals(80, lastDistance())
    }

    @Test fun aRouteThatEndsStillClearsOnce() {
        feedRoute()
        output.tick(0, 1_000)
        output.clearRoute()
        output.tick(1_000, 1_001)
        output.tick(2_000, 1_002)
        assertEquals(listOf(true, false), events.map { it is RouteGuidanceEvent.Live })
        assertEquals("route broadcast: live=false", logs.last())
    }

    private fun tlv(type: Int, vararg value: Int): ByteArray = ByteArrayOutputStream().apply {
        val length = value.size + 4
        write(length ushr 8); write(length); write(type ushr 8); write(type)
        value.forEach(::write)
    }.toByteArray()

    private fun tlvs(vararg values: ByteArray): ByteArray = ByteArrayOutputStream().apply { values.forEach(::write) }.toByteArray()
}
