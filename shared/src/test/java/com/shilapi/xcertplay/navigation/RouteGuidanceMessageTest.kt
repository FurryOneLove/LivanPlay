package com.shilapi.xcertplay.navigation

import org.junit.Assert.assertEquals
import org.junit.Test

class RouteGuidanceMessageTest {
    private fun guidance(type: Int, drivingSide: Int = 0, distance: Int = 120) =
        RouteGuidance(distanceMeters = distance, type = type, drivingSide = drivingSide, road = "Тверская улица")

    @Test
    fun namesTheManeuversLivanDimKnows() {
        val names = mapOf(
            1 to "LEFT", 20 to "LEFT", 2 to "RIGHT", 21 to "RIGHT",
            47 to "HARD_LEFT", 48 to "HARD_RIGHT",
            13 to "SLIGHT_LEFT", 49 to "SLIGHT_LEFT", 14 to "SLIGHT_RIGHT", 50 to "SLIGHT_RIGHT",
            22 to "EXIT_LEFT", 23 to "EXIT_RIGHT", 52 to "FORK_LEFT", 53 to "FORK_RIGHT",
            6 to "ENTER_ROUNDABOUT", 28 to "ENTER_ROUNDABOUT", 46 to "ENTER_ROUNDABOUT", 7 to "LEAVE_ROUNDABOUT",
            10 to "FINISH", 12 to "FINISH", 24 to "FINISH", 25 to "FINISH", 27 to "FINISH",
            15 to "BOARD_FERRY", 16 to "LEAVE_FERRY",
            3 to "STRAIGHT", 5 to "STRAIGHT", 0 to "STRAIGHT", 99 to "STRAIGHT",
        )
        names.forEach { (type, name) -> assertEquals("type $type", name, RouteGuidanceMessage.maneuverName(type, 0)) }
    }

    @Test
    fun aUTurnFollowsTheDrivingSide() {
        assertEquals("UTURN_LEFT", RouteGuidanceMessage.maneuverName(4, 0))
        assertEquals("UTURN_RIGHT", RouteGuidanceMessage.maneuverName(4, 1))
        assertEquals("UTURN_LEFT", RouteGuidanceMessage.maneuverName(26, 0))
    }

    @Test
    fun carriesEveryFieldOfTheContract() {
        val message = RouteGuidanceMessage.from(
            guidance(type = 2, drivingSide = 1).copy(remainingSeconds = 600, remainingMeters = 5400, arrivalEpochSeconds = 1_700),
            nowEpochSeconds = 1_000,
        )
        assertEquals(RouteGuidanceMessage("RIGHT", 2, 120, 5400, 600, 1_700, "Тверская улица", 1), message)
    }

    @Test
    fun unknownValuesAreMinusOneWithNoFallback() {
        val message = RouteGuidanceMessage.from(guidance(type = 1, distance = 800), nowEpochSeconds = 1_000)
        assertEquals(-1, message.distanceToDestination)
        assertEquals(-1, message.timeToDestination)
        assertEquals(-1L, message.arrivalTime)
        assertEquals(800, message.distanceToManeuver)
        val noDistance = RouteGuidanceMessage.from(guidance(type = 1, distance = -5), nowEpochSeconds = 1_000)
        assertEquals(-1, noDistance.distanceToManeuver)
    }

    @Test
    fun timeToDestinationPrefersTheRemainingTimeThenTheArrivalTime() {
        val remaining = RouteGuidanceMessage.from(
            guidance(type = 1).copy(remainingSeconds = 300, arrivalEpochSeconds = 1_900), nowEpochSeconds = 1_000)
        assertEquals(300, remaining.timeToDestination)
        val arrival = RouteGuidanceMessage.from(guidance(type = 1).copy(arrivalEpochSeconds = 1_900), nowEpochSeconds = 1_000)
        assertEquals(900, arrival.timeToDestination)
        val late = RouteGuidanceMessage.from(guidance(type = 1).copy(arrivalEpochSeconds = 900), nowEpochSeconds = 1_000)
        assertEquals(0, late.timeToDestination)
    }

    @Test
    fun theDrivingSideIsPassedAsParsedOrMinusOne() {
        assertEquals(0, RouteGuidanceMessage.from(guidance(type = 1, drivingSide = 0), 0).drivingSide)
        assertEquals(1, RouteGuidanceMessage.from(guidance(type = 1, drivingSide = 1), 0).drivingSide)
        assertEquals(-1, RouteGuidanceMessage.from(guidance(type = 1, drivingSide = 7), 0).drivingSide)
    }
}
