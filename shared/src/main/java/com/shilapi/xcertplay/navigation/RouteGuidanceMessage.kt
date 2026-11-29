package com.shilapi.xcertplay.navigation

/**
 * One route update as the `ru.who.livanplay.ROUTE_GUIDANCE` broadcast carries it (contract version 1,
 * docs/ROUTE_GUIDANCE_BROADCAST.md). An unknown number is -1; the receiver decides what to show.
 */
internal data class RouteGuidanceMessage(
    val maneuver: String,
    val maneuverType: Int,
    val distanceToManeuver: Int,
    val distanceToDestination: Int,
    val timeToDestination: Int,
    val arrivalTime: Long,
    val road: String,
    /** 0 right-hand traffic, 1 left-hand, -1 unknown. */
    val drivingSide: Int,
) {
    companion object {
        const val UNKNOWN = -1

        fun from(guidance: RouteGuidance, nowEpochSeconds: Long): RouteGuidanceMessage {
            val seconds = guidance.remainingSeconds
                ?: guidance.arrivalEpochSeconds?.let { it - nowEpochSeconds }
            return RouteGuidanceMessage(
                maneuver = maneuverName(guidance.type, guidance.drivingSide),
                maneuverType = if (guidance.type >= 0) guidance.type else UNKNOWN,
                distanceToManeuver = if (guidance.distanceMeters >= 0) guidance.distanceMeters else UNKNOWN,
                distanceToDestination = guidance.remainingMeters?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: UNKNOWN,
                timeToDestination = seconds?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: UNKNOWN,
                arrivalTime = guidance.arrivalEpochSeconds ?: UNKNOWN.toLong(),
                road = guidance.road,
                drivingSide = if (guidance.drivingSide in 0..1) guidance.drivingSide else UNKNOWN,
            )
        }

        /**
         * Apple's RouteGuidanceManeuverType as a coarse name. Ramps and highway changes share the
         * slight-turn names. [drivingSide] 1 is left-hand traffic, where a U-turn goes right.
         */
        fun maneuverName(appleType: Int, drivingSide: Int): String = when (appleType) {
            1, 20 -> "LEFT"
            2, 21 -> "RIGHT"
            47 -> "HARD_LEFT"
            48 -> "HARD_RIGHT"
            13, 49 -> "SLIGHT_LEFT"
            14, 50 -> "SLIGHT_RIGHT"
            22 -> "EXIT_LEFT"
            23 -> "EXIT_RIGHT"
            52 -> "FORK_LEFT"
            53 -> "FORK_RIGHT"
            4, 18, 19, 26 -> if (drivingSide == 1) "UTURN_RIGHT" else "UTURN_LEFT"
            // "Take the Nth exit" is announced before the roundabout, like entering it.
            6, in 28..46 -> "ENTER_ROUNDABOUT"
            7 -> "LEAVE_ROUNDABOUT"
            10, 12, 24, 25, 27 -> "FINISH"
            15, 17 -> "BOARD_FERRY"
            16 -> "LEAVE_FERRY"
            else -> "STRAIGHT"
        }
    }
}
