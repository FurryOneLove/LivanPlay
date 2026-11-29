package com.shilapi.xcertplay

import android.content.Context
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE)
class FixedVehicleSettingsTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private fun prefs() = context.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE)

    @Before fun clearPreferences() = prefs().edit().clear().apply()

    @Test fun locationReportingStaysOffWhateverAnOlderVersionSaved() {
        prefs().edit().putBoolean("location_reporting_enabled", true).commit()
        assertFalse(AirPlayPersistence.loadLocationReportingEnabled(context))
    }

    @Test fun theCarIsAlwaysLeftHandDrive() {
        prefs().edit().putBoolean("right_hand_drive", true).commit()
        assertFalse(AirPlayPersistence.loadRightHandDrive(context))
    }
}
