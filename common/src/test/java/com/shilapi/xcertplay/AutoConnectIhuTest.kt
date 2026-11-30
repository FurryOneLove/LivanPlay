package com.shilapi.xcertplay

import android.app.Service
import android.content.Context
import android.content.Intent
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.pm.PackageInfoCompat
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.privileged.HeadUnitSetupStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.mockito.Mockito.mock
import org.mockito.Mockito.`when`
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en-w600dp-h700dp")
class AutoConnectIhuTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun reset() {
        AutoConnectSettings.supportedOverride = null
        app.getSharedPreferences("diplay", 0).edit().clear().commit()
        app.getSharedPreferences("diplay_auto_start", 0).edit().clear().commit()
        CarPlayBackgroundSession.clear()
    }

    @After fun tearDown() {
        AutoConnectSettings.supportedOverride = null
    }

    private fun attach(vendor: Int = 1452): Intent {
        val device = mock(UsbDevice::class.java)
        `when`(device.vendorId).thenReturn(vendor)
        return Intent(UsbManager.ACTION_USB_DEVICE_ATTACHED).putExtra(UsbManager.EXTRA_DEVICE, device)
            .setClass(app, UsbAttachActivity::class.java)
    }

    private fun startedHosts() = generateSequence { shadowOf(app).nextStartedActivity }.toList()
        .filter { it.component?.className == CarPlayHostActivity::class.java.name }

    @Test fun trampolineForwardsOutsideTheHeadUnit() {
        AutoConnectSettings.supportedOverride = false
        Robolectric.buildActivity(UsbAttachActivity::class.java, attach()).setup()
        val hosts = startedHosts()
        assertEquals(1, hosts.size)
        assertEquals(UsbManager.ACTION_USB_DEVICE_ATTACHED, hosts.single().action)
        assertFalse(hosts.single().hasExtra(AutoStart.EXTRA_AUTO_START))
    }

    @Test fun trampolineDropsTheCableOnTheHeadUnitWhenAutoConnectIsOff() {
        AutoConnectSettings.supportedOverride = true
        AutoConnectSettings.save(app, false)
        Robolectric.buildActivity(UsbAttachActivity::class.java, attach()).setup()
        assertTrue(startedHosts().isEmpty())
    }

    @Test fun trampolineForwardsOnTheHeadUnitWhenAutoConnectIsOn() {
        AutoConnectSettings.supportedOverride = true
        Robolectric.buildActivity(UsbAttachActivity::class.java, attach()).setup()
        val hosts = startedHosts()
        assertEquals(1, hosts.size)
        assertTrue(hosts.single().getBooleanExtra(AutoStart.EXTRA_AUTO_START, false))
    }

    @Test fun trampolineHonoursAManualStopUntilTheCableIsPulled() {
        AutoConnectSettings.supportedOverride = true
        AutoStart.gate(app).onManualStop(usbPresent = true, btConnected = false)
        Robolectric.buildActivity(UsbAttachActivity::class.java, attach()).setup()
        assertTrue(startedHosts().isEmpty())
        AutoStart.gate(app).onUsbReading(false)
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(11))
        AutoStart.gate(app).onUsbReading(false)
        Robolectric.buildActivity(UsbAttachActivity::class.java, attach()).setup()
        assertEquals(1, startedHosts().size)
    }

    @Test fun watchServiceStartDoesNothingOutsideTheHeadUnit() {
        AutoConnectSettings.supportedOverride = false
        CarPlayWatchService.start(app)
        assertNull(shadowOf(app).nextStartedService)
    }

    @Test fun watchServiceStartsOnTheHeadUnit() {
        AutoConnectSettings.supportedOverride = true
        CarPlayWatchService.start(app)
        assertEquals(CarPlayWatchService::class.java.name, shadowOf(app).nextStartedService?.component?.className)
    }

    @Test fun bootReceiverKeepsItsOldBehaviourOutsideTheHeadUnit() {
        AutoConnectSettings.supportedOverride = false
        AirPlayPersistence.saveAutoStartOnBoot(app, false)
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertNull(shadowOf(app).nextStartedService)
        assertNull(shadowOf(app).nextStartedActivity)

        AirPlayPersistence.saveAutoStartOnBoot(app, true)
        BootReceiver().onReceive(app, Intent(Intent.ACTION_BOOT_COMPLETED))
        assertEquals(DiPlayActivity::class.java.name, shadowOf(app).nextStartedActivity.component?.className)
        // The update broadcast is ignored there.
        BootReceiver().onReceive(app, Intent(Intent.ACTION_MY_PACKAGE_REPLACED))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun bootAndUpdateStartTheWatcherWithSetupOnTheHeadUnit() {
        AutoConnectSettings.supportedOverride = true
        for (action in listOf(Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED)) {
            BootReceiver().onReceive(app, Intent(action))
            val started = shadowOf(app).nextStartedService
            assertEquals(CarPlayWatchService::class.java.name, started.component?.className)
            assertTrue(started.getBooleanExtra(CarPlayWatchService.EXTRA_RUN_SETUP, false))
        }
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun phoneBluetoothReceiverOnlyRevivesTheWatcherOnTheHeadUnit() {
        AutoConnectSettings.supportedOverride = true
        DiPlayPreferences.saveConnectOnPhoneBluetooth(app, true)
        PhoneBluetoothReceiver().onReceive(app, Intent(android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED))
        assertEquals(CarPlayWatchService::class.java.name, shadowOf(app).nextStartedService?.component?.className)
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test fun phoneBluetoothReceiverPassesTheEventReasonAndAddress() {
        AutoConnectSettings.supportedOverride = true
        val device = mock(android.bluetooth.BluetoothDevice::class.java)
        `when`(device.address).thenReturn("AA:BB:CC:DD:EE:FF")
        PhoneBluetoothReceiver().onReceive(app, Intent(android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED)
            .putExtra(android.bluetooth.BluetoothDevice.EXTRA_DEVICE, device))
        val started = shadowOf(app).nextStartedService
        assertEquals(CarPlayWatchService.REASON_BT_EVENT, started.getStringExtra(CarPlayWatchService.EXTRA_START_REASON))
        assertEquals("AA:BB:CC:DD:EE:FF", started.getStringExtra(CarPlayWatchService.EXTRA_BT_ADDRESS))
    }

    @Test fun hostPresenceCountsAndNeverGoesNegative() {
        while (CarPlayHostPresence.alive) CarPlayHostPresence.destroyed()
        CarPlayHostPresence.destroyed()
        assertFalse(CarPlayHostPresence.alive)
        CarPlayHostPresence.created()
        assertTrue(CarPlayHostPresence.busy())
        CarPlayHostPresence.destroyed()
        assertFalse(CarPlayHostPresence.busy())
    }

    @Test fun autoConnectIsOnByDefaultOnlyOnTheHeadUnit() {
        AutoConnectSettings.supportedOverride = false
        assertFalse(AutoConnectSettings.enabled(app))
        AutoConnectSettings.supportedOverride = true
        assertTrue(AutoConnectSettings.enabled(app))
        AutoConnectSettings.save(app, false)
        assertFalse(AutoConnectSettings.enabled(app))
    }

    @Test fun headUnitSettingsShowOneAutoConnectSwitchAndHideTheOldOnes() {
        AutoConnectSettings.supportedOverride = true
        val version = PackageInfoCompat.getLongVersionCode(app.packageManager.getPackageInfo(app.packageName, 0))
        HeadUnitSetupStore.markPrompted(app, version)
        val screen = Robolectric.buildActivity(
            DiPlayActivity::class.java,
            Intent(app, DiPlayActivity::class.java).putExtra("page", "settings"),
        ).setup().get()
        try {
            fun visibleIn(category: Int): List<CharSequence> {
                descendants(screen.window.decorView).first {
                    it.contentDescription == screen.getString(R.string.settings_open_category, screen.getString(category))
                }.performClick()
                return texts(screen).also { screen.onBackPressedDispatcher.onBackPressed() }
            }
            val overview = texts(screen)
            val connection = visibleIn(R.string.connection)
            fun count(list: List<CharSequence>, id: Int) = list.count { it == screen.getString(id) }
            assertEquals(1, count(overview, R.string.settings_auto_connect_title))
            assertEquals(1, count(connection, R.string.settings_auto_connect_title))
            assertEquals(0, count(overview, R.string.connect_when_diplay_opens))
            listOf(
                R.string.connect_when_diplay_opens, R.string.connect_when_iphone_bluetooth_connects,
                R.string.open_after_the_car_starts,
            ).forEach { assertEquals(screen.getString(it), 0, count(connection, it)) }
            assertTrue(connection.none { it.startsWith(screen.getString(R.string.default_connection_mode)) })
            // The root setup switches the USB confirmation on by itself: nothing to configure here.
            assertEquals(0, count(connection, R.string.usb_auto_confirm_title))
            assertEquals(0, count(connection, R.string.connection_setup))
        } finally {
            screen.finish()
        }
    }

    @Test fun otherHeadUnitsKeepTheOldControls() {
        AutoConnectSettings.supportedOverride = false
        val screen = Robolectric.buildActivity(
            DiPlayActivity::class.java,
            Intent(app, DiPlayActivity::class.java).putExtra("page", "settings"),
        ).setup().get()
        try {
            val overview = texts(screen)
            assertEquals(0, overview.count { it == screen.getString(R.string.settings_auto_connect_title) })
            assertEquals(1, overview.count { it == screen.getString(R.string.connect_when_diplay_opens) })
        } finally {
            screen.finish()
        }
    }

    private fun texts(screen: DiPlayActivity): List<CharSequence> =
        descendants(screen.window.decorView).filterIsInstance<TextView>().map { it.text }.toList()

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
