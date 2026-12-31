package com.shilapi.xcertplay.car

import com.shilapi.xcertplay.transport.VehicleGear
import kotlin.math.roundToInt

/**
 * What the ECARX `ISensor` interface reports on IHU601/602, and how to tell a reading from a filler.
 *
 * Without a live car service the interface still answers, with fillers: speed -0.0028, gear 0xFFFFFFFF,
 * odometer -0.1. A value that cannot be real is therefore null, never zero and never the last good one.
 */
internal object EcarxSensorValues {
    /** `getSensorLatestValue`, m/s. */
    const val SPEED = 0x00100100
    /** `getSensorLatestValue`, km. */
    const val RANGE = 0x00100800
    /** `getSensorEvent`. */
    const val GEAR = 0x00200200

    private const val GEAR_NEUTRAL = 0x00200210
    private const val GEAR_DRIVE = 0x00200220
    private const val GEAR_PARK = 0x00200230
    private const val GEAR_REVERSE = 0x00200240
    private val FORWARD_GEARS = 0x00200201..0x0020020A

    private const val MAX_METERS_PER_SECOND = 100f
    private const val MAX_RANGE_KM = 3_000f

    fun metersPerSecond(raw: Float?): Double? =
        raw?.takeIf { it.isFinite() && it in 0f..MAX_METERS_PER_SECOND }?.toDouble()

    fun rangeKm(raw: Float?): Int? = raw?.takeIf { it.isFinite() && it in 0f..MAX_RANGE_KM }?.roundToInt()

    fun gear(event: Int?): VehicleGear? = when (event) {
        null -> null
        GEAR_PARK -> VehicleGear.PARK
        GEAR_REVERSE -> VehicleGear.REVERSE
        GEAR_NEUTRAL -> VehicleGear.NEUTRAL
        GEAR_DRIVE, in FORWARD_GEARS -> VehicleGear.DRIVE
        else -> null
    }
}
