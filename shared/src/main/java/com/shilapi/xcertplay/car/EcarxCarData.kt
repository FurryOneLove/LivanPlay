package com.shilapi.xcertplay.car

import android.content.Context
import android.os.SystemClock
import com.shilapi.xcertplay.transport.Iap2LocationProvider
import com.shilapi.xcertplay.transport.VehicleEngine
import com.shilapi.xcertplay.transport.VehicleGear
import com.shilapi.xcertplay.transport.VehicleSpeedReading
import com.shilapi.xcertplay.transport.VehicleSpeedSample
import com.shilapi.xcertplay.transport.VehicleSpeedSource
import com.shilapi.xcertplay.transport.VehicleStatusProvider
import com.shilapi.xcertplay.transport.VehicleStatusSnapshot

/** Collects readings between two sends; holds no Android types, so it is tested as it is. */
internal class EcarxReadings {
    private val samples = ArrayDeque<VehicleSpeedSample>()
    private var gear: VehicleGear? = null
    private var reads = 0
    private var rejected = 0
    private var rangeKm: Int? = null
    private var rangeAt = 0L

    @Synchronized
    fun speed(rawSpeed: Float?, rawGear: Int?, nowMillis: Long) {
        reads++
        gear = EcarxSensorValues.gear(rawGear)
        val speed = EcarxSensorValues.metersPerSecond(rawSpeed)
        if (speed == null) {
            rejected++
            return
        }
        if (samples.size == MAX_SAMPLES) samples.removeFirst()
        samples.addLast(VehicleSpeedSample(nowMillis, speed))
    }

    /** The samples since the last call; none while the gear is unknown, which the sentence cannot say. */
    @Synchronized
    fun drain(nowMillis: Long): VehicleSpeedReading? {
        val fresh = samples.filter { nowMillis - it.elapsedMillis <= MAX_SPEED_AGE_MILLIS }
        samples.clear()
        val gear = gear ?: return null
        return if (fresh.isEmpty()) null else VehicleSpeedReading(gear, fresh)
    }

    @Synchronized
    fun range(raw: Float?, nowMillis: Long) {
        rangeKm = EcarxSensorValues.rangeKm(raw)
        rangeAt = nowMillis
    }

    @Synchronized
    fun rangeKm(nowMillis: Long): Int? = rangeKm?.takeIf { nowMillis - rangeAt <= MAX_RANGE_AGE_MILLIS }

    @Synchronized
    fun clearSpeed() {
        samples.clear()
        gear = null
        reads = 0
        rejected = 0
    }

    @Synchronized
    fun describe(): String = "reads=$reads rejected=$rejected gear=${gear ?: "unknown"}"

    companion object {
        const val MAX_SAMPLES = 20
        const val MAX_SPEED_AGE_MILLIS = 5_000L
        const val MAX_RANGE_AGE_MILLIS = 60_000L
    }
}

/**
 * Wheel speed, gear and range of an ECARX IHU601/602 car for the iPhone. The speed is polled, not subscribed to:
 * a listener fires on a change only, and the iPhone should also hear 0 m/s at a red light.
 */
class EcarxCarData private constructor(context: Context) : VehicleSpeedSource, VehicleStatusProvider {
    private val link = EcarxCarLink.get(context)
    private val readings = EcarxReadings()
    private var speedWanted = false // link thread
    private var rangeWanted = false // link thread

    private val pollSpeed = object : Runnable {
        override fun run() {
            if (!speedWanted) return
            link.sensors()?.let {
                readings.speed(it.value(EcarxSensorValues.SPEED), it.event(EcarxSensorValues.GEAR), SystemClock.elapsedRealtime())
            }
            link.handler.postDelayed(this, SPEED_POLL_MILLIS)
        }
    }

    private val pollRange = object : Runnable {
        override fun run() {
            if (!rangeWanted) return
            val sensors = link.sensors()
            sensors?.let { readings.range(it.value(EcarxSensorValues.RANGE), SystemClock.elapsedRealtime()) }
            link.handler.postDelayed(this, if (sensors == null) RANGE_WAIT_MILLIS else RANGE_POLL_MILLIS)
        }
    }

    /** Reads the range until [stopRange]; identification declares it only once there is a reading. */
    fun startRange() {
        link.handler.post {
            if (rangeWanted) return@post
            rangeWanted = true
            pollRange.run()
        }
    }

    fun stopRange() {
        link.handler.post {
            rangeWanted = false
            link.handler.removeCallbacks(pollRange)
        }
    }

    override fun start() {
        link.handler.post {
            if (speedWanted) return@post
            speedWanted = true
            readings.clearSpeed()
            pollSpeed.run()
        }
    }

    override fun stop() {
        link.handler.post {
            speedWanted = false
            link.handler.removeCallbacks(pollSpeed)
        }
    }

    override fun drain(): VehicleSpeedReading? = readings.drain(SystemClock.elapsedRealtime())

    override fun status(): String = "car=${link.state} ${readings.describe()}"

    override fun snapshot(): VehicleStatusSnapshot? =
        readings.rangeKm(SystemClock.elapsedRealtime())?.let(::fuelStatus)

    /**
     * No position for the iPhone: LivanPlay does not send the head unit's location. Only `$PASCD` goes, beside
     * the iPhone's own GPS.
     */
    object NoPosition : Iap2LocationProvider {
        override fun start(): Boolean = false
        override fun stop() = Unit
        override fun latestNmea(): String? = null
    }

    companion object {
        private const val SPEED_POLL_MILLIS = 250L
        private const val RANGE_POLL_MILLIS = 15_000L
        private const val RANGE_WAIT_MILLIS = 1_000L
        private const val LOW_RANGE_KM = 50

        @Volatile private var shared: EcarxCarData? = null

        fun get(context: Context): EcarxCarData = shared ?: synchronized(this) {
            shared ?: EcarxCarData(context.applicationContext).also { shared = it }
        }

        fun stopRangeIfRunning() {
            shared?.stopRange()
        }

        internal fun fuelStatus(rangeKm: Int) = VehicleStatusSnapshot(
            rangeKm = rangeKm,
            rangeWarning = rangeKm < LOW_RANGE_KM,
            batteryPercent = 0.0,
            currentChargeWh = null,
            maxChargeWh = null,
            maxRangeKm = 0,
            engine = VehicleEngine.GASOLINE,
        )
    }
}
