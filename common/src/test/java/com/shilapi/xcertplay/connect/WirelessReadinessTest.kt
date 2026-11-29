package com.shilapi.xcertplay.connect

import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WirelessReadinessTest {
    private fun configured(mode: WirelessHotspotMode, ssid: String = "", pass: String = "", wifi: String = "", wifiPass: String = "") =
        WirelessReadiness.configured(mode, ssid, pass, wifi, wifiPass)

    @Test fun manualModeNeedsAHotspotName() {
        assertFalse(configured(WirelessHotspotMode.MANUAL))
        assertTrue(configured(WirelessHotspotMode.MANUAL, ssid = "GEELY_000000", pass = "12345678"))
        assertFalse(configured(WirelessHotspotMode.MANUAL, ssid = "GEELY_000000", pass = "short"))
    }

    @Test fun existingWifiModeChecksTheNetworkNotTheHotspot() {
        assertFalse(configured(WirelessHotspotMode.EXISTING_WIFI, ssid = "GEELY"))
        assertTrue(configured(WirelessHotspotMode.EXISTING_WIFI, wifi = "Home", wifiPass = "12345678"))
    }

    @Test fun otherModesNeedNoSavedCredentials() {
        assertTrue(configured(WirelessHotspotMode.WIFI_P2P))
        assertTrue(configured(WirelessHotspotMode.LOCAL_ONLY_HOTSPOT))
    }

    @Test fun switchNeedsBothAPhoneAndAConfiguration() {
        assertTrue(WirelessReadiness.possible(true, true))
        assertFalse(WirelessReadiness.possible(true, false))
        assertFalse(WirelessReadiness.possible(false, true))
    }
}
