package com.shilapi.xcertplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class CarDataSettingsTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun carDataIsSentOnlyAfterItsOwnSwitchIsTurnedOn() {
        assertFalse(AirPlayPersistence.loadCarSpeedToIphone(context))
        assertFalse(AirPlayPersistence.loadCarRangeToIphone(context))
        AirPlayPersistence.saveCarSpeedToIphone(context, true)
        assertTrue(AirPlayPersistence.loadCarSpeedToIphone(context))
        assertFalse(AirPlayPersistence.loadCarRangeToIphone(context))
        AirPlayPersistence.saveCarRangeToIphone(context, true)
        AirPlayPersistence.saveCarSpeedToIphone(context, false)
        assertFalse(AirPlayPersistence.loadCarSpeedToIphone(context))
        assertTrue(AirPlayPersistence.loadCarRangeToIphone(context))
    }

    @Test fun theCardBelongsToAdvancedOnly() {
        assertEquals(listOf(SettingsCategory.ADVANCED),
            SettingsInformationArchitecture.sectionsByCategory.filterValues { SettingsSection.CAR_DATA in it }.keys.toList())
    }
}
