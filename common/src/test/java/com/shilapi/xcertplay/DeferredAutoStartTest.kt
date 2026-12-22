package com.shilapi.xcertplay

import android.bluetooth.BluetoothManager
import android.content.Intent
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class DeferredAutoStartTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val usb get() = shadowOf(app.getSystemService(UsbManager::class.java))
    private fun phone(path: String) = Mockito.mock(UsbDevice::class.java).also {
        Mockito.`when`(it.vendorId).thenReturn(1452)
        Mockito.`when`(it.deviceName).thenReturn(path)
    }
    private fun wired(device: UsbDevice) = Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED)
        .putExtra(AutoStart.EXTRA_AUTO_START, true).putExtra(UsbManager.EXTRA_DEVICE, device)

    @Before fun setup() {
        AutoConnectSettings.supportedOverride = true
        AutoConnectSettings.save(app, true)
        AutoStart.userStarted(app)
    }

    @After fun reset() { AutoConnectSettings.supportedOverride = null }

    @Test fun cableMustStillBePresentAndMatchTheOriginalDevice() {
        val device = phone("/dev/bus/usb/001/001")
        val request = wired(device)
        assertFalse(AutoStart.deferredLaunchAllowed(app, request, emptySet()))
        usb.addOrUpdateUsbDevice(device, true)
        assertTrue(AutoStart.deferredLaunchAllowed(app, request, emptySet()))
        assertFalse(AutoStart.deferredLaunchAllowed(app, wired(phone("/dev/bus/usb/001/002")), emptySet()))
        CarPlayHostPresence.created()
        try {
            assertFalse(AutoStart.deferredLaunchAllowed(app, request, emptySet()))
        } finally {
            CarPlayHostPresence.destroyed()
        }
    }

    @Test fun wirelessRequestCannotOverrideUsbOrSurviveMissingPhone() {
        val request = Intent().putExtra(AutoStart.EXTRA_AUTO_START, true)
        val address = "AA:BB:CC:DD:EE:01"
        val targets = setOf(address)
        val adapter = app.getSystemService(BluetoothManager::class.java)!!.adapter!!
        shadowOf(adapter).setEnabled(true)
        val phoneLink = shadowOf(adapter.getRemoteDevice(address))
        DiPlayPreferences.savePhone(app, address, "Phone")
        AirPlayPersistence.saveWirelessHotspotMode(app, WirelessHotspotMode.MANUAL)
        AirPlayPersistence.saveManualHotspotSsid(app, "LivanAP")
        AirPlayPersistence.saveManualHotspotPassphrase(app, "12345678")
        phoneLink.setConnected(true)
        assertTrue(AutoStart.deferredLaunchAllowed(app, request, targets))
        assertFalse(AutoStart.deferredLaunchAllowed(app, request, setOf("AA:BB:CC:DD:EE:02")))
        phoneLink.setConnected(false)
        assertFalse(AutoStart.deferredLaunchAllowed(app, request, targets))
        phoneLink.setConnected(true)
        usb.addOrUpdateUsbDevice(phone("/dev/bus/usb/001/001"), true)
        assertFalse(AutoStart.deferredLaunchAllowed(app, request, targets))
        assertTrue(AutoStart.deferredLaunchAllowed(app, Intent(), emptySet()))
    }
}
