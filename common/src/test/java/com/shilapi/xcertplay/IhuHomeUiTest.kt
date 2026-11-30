package com.shilapi.xcertplay

import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ApplicationInfo
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.content.pm.PackageInfoCompat
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.privileged.HeadUnitSetupStore
import com.shilapi.xcertplay.setup.SetupGuide
import com.shilapi.xcertplay.privileged.RootAvailability
import com.shilapi.xcertplay.privileged.RootStatus
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
import org.robolectric.util.ReflectionHelpers

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], qualifiers = "en-w1000dp-h700dp")
class IhuHomeUiTest {
    private val app get() = RuntimeEnvironment.getApplication()

    @Before fun reset() {
        AutoConnectSettings.supportedOverride = null
        RootStatus.override = null
        for (name in listOf("diplay", "diplay_auto_start", "diplay_auto_start_phone")) {
            app.getSharedPreferences(name, 0).edit().clear().commit()
        }
        CarPlayBackgroundSession.clear()
    }

    @After fun tearDown() {
        AutoConnectSettings.supportedOverride = null
        RootStatus.override = null
    }

    /** The first resume of a version would start the root setup thread; these tests look at the screen only. */
    private fun skipSetupRun() {
        val version = PackageInfoCompat.getLongVersionCode(app.packageManager.getPackageInfo(app.packageName, 0))
        HeadUnitSetupStore.markPrompted(app, version)
    }

    private fun open(page: String? = null): DiPlayActivity {
        val intent = Intent(app, DiPlayActivity::class.java).apply { page?.let { putExtra("page", it) } }
        val screen = Robolectric.buildActivity(DiPlayActivity::class.java, intent).setup().get()
        // A fresh install: the authentication files of the test environment must not hide the wizard.
        ReflectionHelpers.setField(screen, "setupError", null)
        rerender(screen)
        return screen
    }

    private fun texts(screen: DiPlayActivity): List<String> =
        descendants(screen.window.decorView).filterIsInstance<TextView>().map { it.text.toString() }.toList()

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private fun count(screen: DiPlayActivity, id: Int) = texts(screen).count { it == screen.getString(id) }

    private fun rerender(screen: DiPlayActivity) {
        ReflectionHelpers.callInstanceMethod<Unit>(screen, "render")
    }

    // --- No wizard, no choices ---

    @Test fun aFreshHeadUnitOpensHomeNotTheWizard() {
        AutoConnectSettings.supportedOverride = true
        skipSetupRun()
        val screen = open()
        try {
            assertEquals("home", ReflectionHelpers.getField<String>(screen, "page"))
            assertEquals(0, count(screen, R.string.setup_connection_title))
            assertTrue(texts(screen).none { it.startsWith("Step 1") || it.contains(screen.getString(R.string.setup_skip)) })
        } finally {
            screen.finish()
        }
    }

    @Test fun theWizardCannotBeReachedOnTheHeadUnit() {
        AutoConnectSettings.supportedOverride = true
        skipSetupRun()
        val screen = open()
        try {
            for (target in listOf("setup", "connection")) {
                ReflectionHelpers.setField(screen, "page", target)
                rerender(screen)
                assertEquals("home", ReflectionHelpers.getField<String>(screen, "page"))
            }
            ReflectionHelpers.callInstanceMethod<Unit>(screen, "openSetupGuide", ReflectionHelpers.ClassParameter.from(Boolean::class.javaPrimitiveType, true))
            assertEquals("home", ReflectionHelpers.getField<String>(screen, "page"))
        } finally {
            screen.finish()
        }
    }

    @Test fun headUnitHomeShowsStatusSwitchConnectAndSettingsOnly() {
        AutoConnectSettings.supportedOverride = true
        skipSetupRun()
        val screen = open()
        try {
            assertEquals(1, count(screen, R.string.ihu_status_waiting))
            assertEquals(1, count(screen, R.string.ihu_connect))
            assertEquals(1, count(screen, R.string.settings_auto_connect_title))
            assertEquals(1, count(screen, R.string.settings))
            listOf(
                R.string.choose_iphone, R.string.connect_with_usb, R.string.connect_phone,
                R.string.hotspot_hint_manual, R.string.open_car_hotspot_settings, R.string.setup_guide,
                R.string.existing_wifi_hint, R.string.hotspot_hint_p2p,
            ).forEach { assertEquals(screen.getString(it), 0, count(screen, it)) }
            assertTrue(texts(screen).none { it.startsWith(screen.getString(R.string.choose_iphone_prefix)) })
        } finally {
            screen.finish()
        }
    }

    @Test fun statusLineFollowsTheSession() {
        AutoConnectSettings.supportedOverride = true
        skipSetupRun()
        val screen = open()
        try {
            val status = ReflectionHelpers.getField<TextView>(screen, "status")
            assertEquals(screen.getString(R.string.ihu_status_waiting), status.text.toString())
            assertEquals(screen.getString(R.string.ihu_status_waiting),
                ReflectionHelpers.callInstanceMethod<String>(screen, "ihuStatusText"))
        } finally {
            screen.finish()
        }
    }

    @Test fun otherHeadUnitsKeepTheirHome() {
        AutoConnectSettings.supportedOverride = false
        val screen = open("home")
        try {
            assertEquals(1, count(screen, R.string.connect_phone))
            assertEquals(1, count(screen, R.string.choose_iphone))
            assertEquals(1, count(screen, R.string.connect_with_usb))
            assertEquals(0, count(screen, R.string.ihu_connect))
            assertEquals(0, count(screen, R.string.ihu_status_waiting))
        } finally {
            screen.finish()
        }
    }

    @Test fun theWizardOpensOnLaunchOnlyOutsideTheHeadUnit() {
        assertTrue(SetupGuide.shouldOpenOnLaunch(seen = false, phoneChosen = false, headUnit = false))
        assertFalse(SetupGuide.shouldOpenOnLaunch(seen = false, phoneChosen = false, headUnit = true))
        assertFalse(SetupGuide.shouldOpenOnLaunch(seen = true, phoneChosen = false, headUnit = false))
    }

    @Test fun headUnitSettingsHaveNoConnectionSetupHotspotOrIphoneChoice() {
        AutoConnectSettings.supportedOverride = true
        skipSetupRun()
        val screen = open("settings")
        try {
            val overview = texts(screen)
            assertEquals(0, overview.count { it == screen.getString(R.string.setup_guide) })
            assertEquals(0, overview.count { it == screen.getString(R.string.setup_guide_description) })
            descendants(screen.window.decorView).first {
                it.contentDescription == screen.getString(R.string.settings_open_category, screen.getString(R.string.connection))
            }.performClick()
            val connection = texts(screen)
            listOf(
                R.string.connection_setup, R.string.open_connection_setup, R.string.settings_choose_iphone_action,
                R.string.built_in_car_hotspot, R.string.auto_car_hotspot_title, R.string.btn_auto_apply_permissions,
                R.string.wireless_connection_help, R.string.usb_auto_confirm_title,
            ).forEach { assertEquals(screen.getString(it), 0, connection.count { text -> text == screen.getString(it) }) }
            assertTrue(connection.none { it.startsWith(screen.getString(R.string.choose_iphone_prefix)) })
            assertEquals(1, connection.count { it == screen.getString(R.string.settings_auto_connect_title) })
        } finally {
            screen.finish()
        }
    }

    // --- Connect now ---

    @Test fun connectStartsWirelessWithoutACable() {
        AutoConnectSettings.supportedOverride = true
        skipSetupRun()
        AirPlayPersistence.saveWirelessEnabled(app, false)
        val screen = open()
        try {
            descendants(screen.window.decorView).first { it is TextView && it.text == screen.getString(R.string.ihu_connect) }.performClick()
            assertTrue(AirPlayPersistence.loadWirelessEnabled(app))
            val started = generateSequence { shadowOf(app).nextStartedActivity }.toList()
            assertTrue(started.any { it.component?.className == CarPlayHostActivity::class.java.name })
        } finally {
            screen.finish()
        }
    }

    @Test fun connectStartsWiredWithAnIphoneOnTheCable() {
        AutoConnectSettings.supportedOverride = true
        skipSetupRun()
        AirPlayPersistence.saveWirelessEnabled(app, true)
        val device = mock(UsbDevice::class.java)
        `when`(device.vendorId).thenReturn(1452)
        `when`(device.deviceName).thenReturn("/dev/bus/usb/001/002")
        shadowOf(app.getSystemService(UsbManager::class.java)).addOrUpdateUsbDevice(device, true)
        val screen = open()
        try {
            descendants(screen.window.decorView).first { it is TextView && it.text == screen.getString(R.string.ihu_connect) }.performClick()
            assertFalse(AirPlayPersistence.loadWirelessEnabled(app))
            val started = generateSequence { shadowOf(app).nextStartedActivity }.toList()
            assertTrue(started.any { it.component?.className == CarPlayHostActivity::class.java.name })
        } finally {
            screen.finish()
        }
    }

    // --- Root card ---

    private fun installMagisk() {
        val pm = shadowOf(app.packageManager)
        val magisk = RootStatus.MAGISK_PACKAGE
        val activity = ActivityInfo().apply {
            name = "com.topjohnwu.magisk.ui.MainActivity"; packageName = magisk
            applicationInfo = ApplicationInfo().apply { packageName = magisk }
        }
        val resolve = android.content.pm.ResolveInfo().apply { activityInfo = activity }
        pm.addResolveInfoForIntent(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER).setPackage(magisk), resolve)
    }

    private fun cardTitles(screen: DiPlayActivity) = listOf(
        R.string.ihu_root_refused_title, R.string.ihu_root_missing_title,
    ).sumOf { count(screen, it) }

    @Test fun refusedRootWithMagiskShowsOneCardThatOpensMagisk() {
        AutoConnectSettings.supportedOverride = true
        skipSetupRun()
        installMagisk()
        RootStatus.override = RootAvailability.REFUSED
        val screen = open()
        try {
            assertEquals(1, cardTitles(screen))
            assertEquals(1, count(screen, R.string.ihu_root_magisk_text))
            assertEquals(0, count(screen, R.string.ihu_root_manager_text))
            descendants(screen.window.decorView).first { it is TextView && it.text == screen.getString(R.string.ihu_root_open_magisk) }
                .performClick()
            val started = shadowOf(screen).nextStartedActivity
            assertNotNull(started)
            assertEquals(RootStatus.MAGISK_PACKAGE, started.component?.packageName ?: started.`package`)
        } finally {
            screen.finish()
        }
    }

    @Test fun refusedRootWithoutMagiskNamesTheRootManagerOnly() {
        AutoConnectSettings.supportedOverride = true
        skipSetupRun()
        RootStatus.override = RootAvailability.REFUSED
        val screen = open()
        try {
            assertEquals(1, cardTitles(screen))
            assertEquals(1, count(screen, R.string.ihu_root_manager_text))
            assertEquals(0, count(screen, R.string.ihu_root_open_magisk))
        } finally {
            screen.finish()
        }
    }

    @Test fun noRootShowsTheManualCardAndSaysWirelessNeedsRoot() {
        AutoConnectSettings.supportedOverride = true
        skipSetupRun()
        RootStatus.override = RootAvailability.MISSING
        val screen = open()
        try {
            assertEquals(1, cardTitles(screen))
            assertEquals(1, count(screen, R.string.ihu_root_missing_title))
            assertEquals(1, count(screen, R.string.ihu_root_missing_text))
            assertEquals(0, count(screen, R.string.ihu_root_open_magisk))
            // The home still offers the same actions beside the card.
            assertEquals(1, count(screen, R.string.ihu_connect))
        } finally {
            screen.finish()
        }
    }

    @Test fun grantedOrUntriedRootShowsNoCard() {
        AutoConnectSettings.supportedOverride = true
        skipSetupRun()
        for (state in listOf(RootAvailability.AVAILABLE, RootAvailability.UNKNOWN)) {
            RootStatus.override = state
            val screen = open()
            try {
                assertEquals(state.name, 0, cardTitles(screen))
            } finally {
                screen.finish()
            }
        }
    }

    @Test fun otherHeadUnitsNeverShowTheRootCard() {
        AutoConnectSettings.supportedOverride = false
        RootStatus.override = RootAvailability.REFUSED
        val screen = open("home")
        try {
            assertEquals(0, cardTitles(screen))
        } finally {
            screen.finish()
        }
    }
}
