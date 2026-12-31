package com.shilapi.xcertplay.car

import com.shilapi.xcertplay.iap2.body.Iap2BodyReader
import com.shilapi.xcertplay.transport.Iap2IdentificationClient
import com.shilapi.xcertplay.transport.Iap2IdentificationConfig
import com.shilapi.xcertplay.transport.Iap2VehicleStatus
import com.shilapi.xcertplay.transport.PascdEncoder
import com.shilapi.xcertplay.transport.VehicleEngine
import com.shilapi.xcertplay.transport.VehicleGear
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EcarxReadingsTest {
    private val drive = 0x00200220

    @Test fun theFillersOfADeadCarServiceAreNoReadings() {
        assertNull(EcarxSensorValues.metersPerSecond(-0.0028f))
        assertNull(EcarxSensorValues.metersPerSecond(Float.NaN))
        assertNull(EcarxSensorValues.metersPerSecond(101f))
        assertNull(EcarxSensorValues.metersPerSecond(null))
        assertNull(EcarxSensorValues.gear(-1))
        assertNull(EcarxSensorValues.rangeKm(-0.1f))
        val readings = EcarxReadings()
        readings.speed(-0.0028f, -1, 1_000)
        assertNull(readings.drain(1_000))
    }

    @Test fun gearsIncludingManualOnesAreNamed() {
        assertEquals(VehicleGear.PARK, EcarxSensorValues.gear(0x00200230))
        assertEquals(VehicleGear.REVERSE, EcarxSensorValues.gear(0x00200240))
        assertEquals(VehicleGear.NEUTRAL, EcarxSensorValues.gear(0x00200210))
        assertEquals(VehicleGear.DRIVE, EcarxSensorValues.gear(drive))
        assertEquals(VehicleGear.DRIVE, EcarxSensorValues.gear(0x0020020A))
    }

    @Test fun aStandingCarIsSentAsZeroAndEachSampleOnlyOnce() {
        val readings = EcarxReadings()
        readings.speed(0f, 0x00200230, 1_000)
        readings.speed(2.5f, drive, 1_250)
        val reading = readings.drain(1_300)!!
        assertEquals(listOf(0.0, 2.5), reading.samples.map { it.metersPerSecond })
        assertTrue(PascdEncoder.encode(reading)!!.startsWith("\$PASCD,1.000,C,D,0,2,0.00,0.000,0.25,2.500*"))
        assertNull(readings.drain(1_300))
    }

    @Test fun staleSpeedAndAnUnknownGearAreNotSent() {
        val readings = EcarxReadings()
        readings.speed(10f, drive, 1_000)
        assertNull(readings.drain(1_001 + EcarxReadings.MAX_SPEED_AGE_MILLIS))
        readings.speed(10f, -1, 9_000)
        assertNull(readings.drain(9_000))
    }

    @Test fun samplesAreBounded() {
        val readings = EcarxReadings()
        repeat(100) { readings.speed(it.toFloat(), drive, 1_000L + it) }
        val samples = readings.drain(1_100)!!.samples
        assertEquals(EcarxReadings.MAX_SAMPLES, samples.size)
        assertEquals(99.0, samples.last().metersPerSecond, 0.0)
    }

    @Test fun rangeExpiresAndAFillerReplacesIt() {
        val readings = EcarxReadings()
        readings.range(412.4f, 1_000)
        assertEquals(412, readings.rangeKm(2_000))
        assertNull(readings.rangeKm(1_001 + EcarxReadings.MAX_RANGE_AGE_MILLIS))
        readings.range(-1f, 3_000)
        assertNull(readings.rangeKm(3_000))
    }

    @Test fun aFuelCarReportsItsRangeAndNothingElectric() {
        val frame = Iap2VehicleStatus.update(EcarxCarData.fuelStatus(49))
        assertEquals(listOf(3, 6), Iap2BodyReader.of(frame).list().map { it.id })
        assertTrue(EcarxCarData.fuelStatus(49).rangeWarning)
        assertFalse(EcarxCarData.fuelStatus(50).rangeWarning)
    }

    @Test fun identificationDeclaresTheVehicleOnlyWhenAsked() {
        val config = Iap2IdentificationConfig(name = "test", modelIdentifier = "test", manufacturer = "test",
            serialNumber = "test", firmwareVersion = "1", hardwareVersion = "1", carPlayUsbInterfaceNumber = 3)
        fun ids(config: Iap2IdentificationConfig) =
            Iap2BodyReader.of(Iap2IdentificationClient.identificationInformation(config)).list().map { it.id }
        assertTrue(ids(config).none { it == 20 || it == 21 || it == 22 })
        val declared = ids(config.copy(vehicleStatusEnabled = true, vehicleEngine = VehicleEngine.GASOLINE))
        assertEquals(listOf(20, 21), declared.filter { it in 20..22 })
    }

    @Test fun reconnectsSlowDownAndStaySlow() {
        assertEquals(listOf(3_000L, 5_000L, 10_000L, 30_000L, 30_000L), (0..4).map(EcarxCarLink::retryDelayMillis))
    }
}
