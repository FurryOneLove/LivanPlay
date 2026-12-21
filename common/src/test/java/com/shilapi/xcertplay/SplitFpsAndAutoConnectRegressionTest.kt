package com.shilapi.xcertplay

import android.content.Context
import com.shilapi.xcertplay.airplay.AirPlayConfig
import com.shilapi.xcertplay.airplay.AirPlayDisplayConfig
import com.shilapi.xcertplay.airplay.AirPlayInfoPlist
import com.shilapi.xcertplay.orchestration.CarPlayTransport
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class SplitFpsAndAutoConnectRegressionTest {
    private val context: Context get() = RuntimeEnvironment.getApplication()
    private val prefs get() = context.getSharedPreferences("xcertplay_airplay", Context.MODE_PRIVATE)

    @Before
    fun setUp() {
        prefs.edit().clear().commit()
        context.getSharedPreferences("diplay", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("diplay_auto_start", Context.MODE_PRIVATE).edit().clear().commit()
        context.getSharedPreferences("diplay_auto_start_phone", Context.MODE_PRIVATE).edit().clear().commit()
        CarPlayBackgroundSession.clear()
        AutoConnectSettings.supportedOverride = null
        com.shilapi.xcertplay.connect.WirelessSettle.clock.reset()
    }

    @After
    fun tearDown() {
        CarPlayBackgroundSession.clear()
        AutoConnectSettings.supportedOverride = null
        com.shilapi.xcertplay.connect.WirelessSettle.clock.reset()
    }

    // --- Split FPS defaults, independence & migration ---

    @Test
    fun freshInstallDefaultsTo60UsbAnd30WifiOnEcarxAnd30BothElsewhere() {
        assertEquals(60, AirPlayPersistence.loadFpsForTransport(context, CarPlayTransport.WIRED, isEcarxIhu = true))
        assertEquals(30, AirPlayPersistence.loadFpsForTransport(context, CarPlayTransport.WIRELESS, isEcarxIhu = true))

        prefs.edit().clear().commit()
        assertEquals(30, AirPlayPersistence.loadFpsForTransport(context, CarPlayTransport.WIRED, isEcarxIhu = false))
        assertEquals(30, AirPlayPersistence.loadFpsForTransport(context, CarPlayTransport.WIRELESS, isEcarxIhu = false))
    }

    @Test
    fun usbAndWifiFpsAreSavedIndependently() {
        AirPlayPersistence.saveWiredFps(context, 30)
        AirPlayPersistence.saveWirelessFps(context, 60)

        assertEquals(30, AirPlayPersistence.loadWiredFps(context))
        assertEquals(60, AirPlayPersistence.loadWirelessFps(context))

        AirPlayPersistence.saveWiredFps(context, 60)
        assertEquals(60, AirPlayPersistence.loadWiredFps(context))
        assertEquals(60, AirPlayPersistence.loadWirelessFps(context))

        AirPlayPersistence.saveWirelessFps(context, 30)
        assertEquals(60, AirPlayPersistence.loadWiredFps(context))
        assertEquals(30, AirPlayPersistence.loadWirelessFps(context))
    }

    @Test
    fun migrationPreservesExplicitLegacy30FpsForBothTransportsAndIsIdempotent() {
        prefs.edit().putInt("display_fps", 30).commit()

        assertEquals(30, AirPlayPersistence.loadFpsForTransport(context, CarPlayTransport.WIRED, isEcarxIhu = true))
        assertEquals(30, AirPlayPersistence.loadFpsForTransport(context, CarPlayTransport.WIRELESS, isEcarxIhu = true))

        // Changing one transport after migration must not re-run legacy migration.
        AirPlayPersistence.saveWiredFps(context, 60)
        assertEquals(60, AirPlayPersistence.loadFpsForTransport(context, CarPlayTransport.WIRED, isEcarxIhu = true))
        assertEquals(30, AirPlayPersistence.loadFpsForTransport(context, CarPlayTransport.WIRELESS, isEcarxIhu = true))
    }

    @Test
    fun migrationPreservesExplicitLegacy60FpsForBothTransportsAndIsIdempotent() {
        prefs.edit().putInt("display_fps", 60).commit()

        assertEquals(60, AirPlayPersistence.loadFpsForTransport(context, CarPlayTransport.WIRED, isEcarxIhu = true))
        assertEquals(60, AirPlayPersistence.loadFpsForTransport(context, CarPlayTransport.WIRELESS, isEcarxIhu = true))

        // Saving Wi-Fi to 30 keeps USB at 60 and does not re-trigger migration.
        AirPlayPersistence.saveWirelessFps(context, 30)
        assertEquals(60, AirPlayPersistence.loadFpsForTransport(context, CarPlayTransport.WIRED, isEcarxIhu = true))
        assertEquals(30, AirPlayPersistence.loadFpsForTransport(context, CarPlayTransport.WIRELESS, isEcarxIhu = true))
    }

    @Test
    fun savingOneTransportBeforeFirstLoadStillMigratesOtherTransportFromLegacyKey() {
        prefs.edit().putInt("display_fps", 60).commit()

        AirPlayPersistence.saveWiredFps(context, 30)
        assertEquals(30, AirPlayPersistence.loadFpsForTransport(context, CarPlayTransport.WIRED, isEcarxIhu = true))
        assertEquals(60, AirPlayPersistence.loadFpsForTransport(context, CarPlayTransport.WIRELESS, isEcarxIhu = true))
    }

    @Test
    fun airPlayInfoPlistDeclaresMaxFpsMatchingSelectedTransport() {
        AirPlayPersistence.saveWiredFps(context, 60)
        AirPlayPersistence.saveWirelessFps(context, 30)

        fun declaredMaxFps(transport: CarPlayTransport): Int {
            val fps = AirPlayPersistence.loadFpsForTransport(context, transport, isEcarxIhu = true)
            val cfg = AirPlayConfig(
                deviceName = "LivanPlay",
                deviceId = "02:00:00:00:00:02",
                btMac = "02:00:00:00:00:02",
                sourceVersion = "950.7.1",
                main = AirPlayDisplayConfig(widthPixels = 1920, heightPixels = 720, fps = fps),
            )
            @Suppress("UNCHECKED_CAST")
            val displays = AirPlayInfoPlist.build(cfg)["displays"] as List<Map<String, Any?>>
            return displays.single()["maxFPS"] as Int
        }

        assertEquals(60, declaredMaxFps(CarPlayTransport.WIRED))
        assertEquals(30, declaredMaxFps(CarPlayTransport.WIRELESS))

        // Switching transport settings dynamically reflects in next AirPlay declaration.
        AirPlayPersistence.saveWirelessFps(context, 60)
        AirPlayPersistence.saveWiredFps(context, 30)
        assertEquals(30, declaredMaxFps(CarPlayTransport.WIRED))
        assertEquals(60, declaredMaxFps(CarPlayTransport.WIRELESS))
    }

    // --- P1: CarPlayBackgroundSession ownership & initial-start guard ---

    @Test
    fun backgroundSessionCanControlAllowsInitialStartAndCurrentOwnerButBlocksForeignOwner() {
        val hostA = Any()
        val hostB = Any()

        // No session yet: either fresh host may start CarPlay.
        assertFalse(CarPlayBackgroundSession.hasSession())
        assertFalse(CarPlayBackgroundSession.isOwner(hostA))
        assertTrue(CarPlayBackgroundSession.canControl(hostA))

        // Store a session owned by hostA.
        val controller = org.mockito.Mockito.mock(com.shilapi.xcertplay.orchestration.CarPlayController::class.java)
        val sink = org.mockito.Mockito.mock(com.shilapi.xcertplay.media.AndroidMediaSink::class.java)
        val display = CarPlaySessionDisplay(1920, 720, 0, true, true, 1920, 720)
        CarPlayBackgroundSession.store(controller, sink, 1920, 720, hostA, display) { it() }

        assertTrue(CarPlayBackgroundSession.isOwner(hostA))
        assertTrue(CarPlayBackgroundSession.canControl(hostA))
        assertFalse(CarPlayBackgroundSession.isOwner(hostB))
        assertFalse(CarPlayBackgroundSession.canControl(hostB))

        // During restart (keepOwner = true), hostA stays in control and hostB remains blocked.
        CarPlayBackgroundSession.clear(controller, keepOwner = true)
        assertTrue(CarPlayBackgroundSession.isOwner(hostA))
        assertTrue(CarPlayBackgroundSession.canControl(hostA))
        assertFalse(CarPlayBackgroundSession.canControl(hostB))

        // Full clear restores initial-start state.
        CarPlayBackgroundSession.clear()
        assertTrue(CarPlayBackgroundSession.canControl(hostB))
    }

    // --- P2: AutoStart unbond clears last-session phone without touching explicit choice ---

    @Test
    fun unbondClearsLastSessionPhoneWithoutAffectingExplicitChoice() {
        assertTrue(AutoStart.adoptNewlyBonded(context, "aa:bb:cc:dd:ee:01"))
        assertEquals("AA:BB:CC:DD:EE:01", AutoStart.lastSessionPhone(context))

        // Unbonding a different device does not clear it.
        assertFalse(AutoStart.onDeviceUnbonded(context, "AA:BB:CC:DD:EE:99"))
        assertEquals("AA:BB:CC:DD:EE:01", AutoStart.lastSessionPhone(context))

        // Unbonding the remembered device clears it.
        assertTrue(AutoStart.onDeviceUnbonded(context, "aa:bb:cc:dd:ee:01"))
        assertEquals(null, AutoStart.lastSessionPhone(context))

        // Explicit choice is untouched.
        DiPlayPreferences.savePhone(context, "11:22:33:44:55:66", "My iPhone")
        AutoStart.onDeviceUnbonded(context, "11:22:33:44:55:66")
        assertEquals("11:22:33:44:55:66", DiPlayPreferences.phoneAddress(context))
    }

    // --- P1: CarPlayHostActivity initial wait & manual retry without controller ---

    @Test
    fun initialWaitWithoutControllerDoesNotHangOnConnectOrManualRetry() {
        val activity = org.robolectric.Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        try {
            activity.setTheme(android.R.style.Theme_Material_NoActionBar)
            val retryBtn = android.widget.Button(activity).apply { visibility = android.view.View.VISIBLE }
            org.robolectric.util.ReflectionHelpers.setField(activity, "startupRetryButton", retryBtn)
            org.robolectric.util.ReflectionHelpers.setField(activity, "wirelessEnabled", true)
            org.robolectric.util.ReflectionHelpers.setField(activity, "wirelessPermissionsReady", true)
            org.robolectric.util.ReflectionHelpers.setField(activity, "microphonePermissionResolved", true)
            // controller is null and CarPlayBackgroundSession has NO owner (initial launch before first connect).
            assertFalse(CarPlayBackgroundSession.hasSession())
            assertFalse(CarPlayBackgroundSession.isOwner(activity))
            assertTrue(CarPlayBackgroundSession.canControl(activity))

            // Enter wait directly as happens when BT link probe returns NOT_CONNECTED on first start.
            org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(
                activity,
                "enterIphoneWaitDirectly",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(
                    com.shilapi.xcertplay.connect.IphoneWaitPolicy.Poll::class.java,
                    com.shilapi.xcertplay.connect.IphoneWaitPolicy.Poll.NOT_CONNECTED,
                ),
            )
            val waitPolicy = org.robolectric.util.ReflectionHelpers.getField<com.shilapi.xcertplay.connect.IphoneWaitPolicy>(
                activity, "iphoneWait",
            )
            assertTrue(waitPolicy.waiting)

            // When iPhone connects, applyIphoneWaitAction must NOT silently return due to !isOwner(this).
            org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(
                activity,
                "applyIphoneWaitAction",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(
                    com.shilapi.xcertplay.connect.IphoneWaitPolicy.Action::class.java,
                    com.shilapi.xcertplay.connect.IphoneWaitPolicy.Action.RETRY_NOW,
                ),
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(String::class.java, "Bluetooth ACL_CONNECTED"),
            )
            assertEquals(android.view.View.GONE, retryBtn.visibility)
            assertTrue(
                org.robolectric.util.ReflectionHelpers.getField<Boolean>(activity, "wirelessLinkConfirmedByEvent"),
            )

            // Foreign owner must still block applyIphoneWaitAction!
            org.robolectric.util.ReflectionHelpers.setField(activity, "wirelessLinkConfirmedByEvent", false)
            retryBtn.visibility = android.view.View.VISIBLE
            org.robolectric.util.ReflectionHelpers.setField(CarPlayBackgroundSession, "owner", Any())
            org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(
                activity,
                "applyIphoneWaitAction",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(
                    com.shilapi.xcertplay.connect.IphoneWaitPolicy.Action::class.java,
                    com.shilapi.xcertplay.connect.IphoneWaitPolicy.Action.RETRY_NOW,
                ),
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(String::class.java, "Bluetooth ACL_CONNECTED"),
            )
            assertEquals(android.view.View.VISIBLE, retryBtn.visibility)
            assertFalse(
                org.robolectric.util.ReflectionHelpers.getField<Boolean>(activity, "wirelessLinkConfirmedByEvent"),
            )
        } finally {
            org.robolectric.util.ReflectionHelpers.getField<android.os.Handler>(activity, "mainHandler")
                .removeCallbacksAndMessages(null)
            org.robolectric.util.ReflectionHelpers.getField<java.util.concurrent.ExecutorService>(activity, "teardownExecutor")
                .shutdownNow()
            org.robolectric.util.ReflectionHelpers.getField<java.util.concurrent.ExecutorService>(activity, "airPlayCommandExecutor")
                .shutdownNow()
        }
    }

    @Test
    fun hostCreateAirPlayConfigSelectsFpsByActualTransportAndLogsDiagnostics() {
        AirPlayPersistence.saveWiredFps(context, 60)
        AirPlayPersistence.saveWirelessFps(context, 30)

        val activity = org.robolectric.Robolectric.buildActivity(CarPlayHostActivity::class.java).get()
        try {
            org.robolectric.util.ReflectionHelpers.setField(
                activity, "airPlayIdentity", com.shilapi.xcertplay.airplay.AirPlayIdentity.generate(),
            )
            val sizeClass = Class.forName("com.shilapi.xcertplay.CarPlayHostActivity\$DisplaySize")
            val size = sizeClass.getDeclaredConstructor(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .apply { isAccessible = true }.newInstance(1920, 720)
            val createConfig = activity.javaClass.getDeclaredMethod(
                "createAirPlayConfig", sizeClass, CarPlayTransport::class.java,
            ).apply { isAccessible = true }

            val wiredCfg = createConfig.invoke(activity, size, CarPlayTransport.WIRED) as AirPlayConfig
            assertEquals(60, wiredCfg.main.fps)
            val wiredReport = DisplayDiagnosticSnapshot.report(activity)
            assertTrue(wiredReport.contains("transport=wired"))
            assertTrue(wiredReport.contains("savedUsbFps=60"))
            assertTrue(wiredReport.contains("savedWifiFps=30"))
            assertTrue(wiredReport.contains("selectedFps=60"))
            assertTrue(wiredReport.contains("maxFPS=60"))

            val wirelessCfg = createConfig.invoke(activity, size, CarPlayTransport.WIRELESS) as AirPlayConfig
            assertEquals(30, wirelessCfg.main.fps)
            val wirelessReport = DisplayDiagnosticSnapshot.report(activity)
            assertTrue(wirelessReport.contains("transport=wireless"))
            assertTrue(wirelessReport.contains("savedUsbFps=60"))
            assertTrue(wirelessReport.contains("savedWifiFps=30"))
            assertTrue(wirelessReport.contains("selectedFps=30"))
            assertTrue(wirelessReport.contains("maxFPS=30"))
        } finally {
            org.robolectric.util.ReflectionHelpers.getField<android.os.Handler>(activity, "mainHandler")
                .removeCallbacksAndMessages(null)
            org.robolectric.util.ReflectionHelpers.getField<java.util.concurrent.ExecutorService>(activity, "teardownExecutor")
                .shutdownNow()
            org.robolectric.util.ReflectionHelpers.getField<java.util.concurrent.ExecutorService>(activity, "airPlayCommandExecutor")
                .shutdownNow()
        }
    }

    // --- P1: CarPlayWatchService delayed wireless settle cancellation & budget preservation ---

    @Test
    fun watchServiceCancelsStalePendingWirelessLaunchWithoutSpendingBudgetOrFlippingMode() {
        AutoConnectSettings.supportedOverride = true
        AutoConnectSettings.save(context, true)
        AirPlayPersistence.saveWirelessEnabled(context, false)
        // Configure manual hotspot so wirelessPossible() is true when a phone is chosen.
        AirPlayPersistence.saveWirelessHotspotMode(context, com.shilapi.xcertplay.orchestration.WirelessHotspotMode.MANUAL)
        AirPlayPersistence.saveManualHotspotSsid(context, "LivanAP")
        AirPlayPersistence.saveManualHotspotPassphrase(context, "12345678")
        DiPlayPreferences.savePhone(context, "AA:BB:CC:DD:EE:01", "Test iPhone")

        val service = org.robolectric.Robolectric.buildService(CarPlayWatchService::class.java).create().get()
        try {
            // Replace worker with main-looper handler so we can control delayed callbacks deterministically.
            val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
            org.robolectric.util.ReflectionHelpers.setField(service, "worker", mainHandler)

            // 1. Schedule a delayed wireless launch via bond settle (4000 ms).
            val now = android.os.SystemClock.elapsedRealtime()
            com.shilapi.xcertplay.connect.WirelessSettle.clock.noteBond(now)
            org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(
                service,
                "applyBluetooth",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(
                    com.shilapi.xcertplay.connect.IphoneWaitPolicy.Poll::class.java,
                    com.shilapi.xcertplay.connect.IphoneWaitPolicy.Poll.CONNECTED,
                ),
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(String::class.java, "bond"),
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(String::class.java, "AA:BB:CC:DD:EE:01"),
            )
            // Must be pending, budget NOT yet spent, and wirelessEnabled NOT prematurely flipped!
            assertTrue(org.robolectric.util.ReflectionHelpers.getField<Any?>(service, "pendingWirelessLaunch") != null)
            assertTrue(AutoStart.gate(context).blocked().launches.isEmpty())
            assertFalse(AirPlayPersistence.loadWirelessEnabled(context))

            // 2. Bluetooth disconnects during settle -> cancels pending launch, budget stays 0.
            org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(
                service,
                "applyBluetooth",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(
                    com.shilapi.xcertplay.connect.IphoneWaitPolicy.Poll::class.java,
                    com.shilapi.xcertplay.connect.IphoneWaitPolicy.Poll.NOT_CONNECTED,
                ),
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(String::class.java, "acl"),
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(String::class.java, null),
            )
            assertTrue(org.robolectric.util.ReflectionHelpers.getField<Any?>(service, "pendingWirelessLaunch") == null)
            org.robolectric.shadows.ShadowLooper.idleMainLooper(5_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
            assertTrue(AutoStart.gate(context).blocked().launches.isEmpty())
            assertFalse(AirPlayPersistence.loadWirelessEnabled(context))

            // 3. Re-arm settle, then disable auto-connect before settle expires -> dropped, budget stays 0.
            com.shilapi.xcertplay.connect.WirelessSettle.clock.noteBond(android.os.SystemClock.elapsedRealtime())
            org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(
                service,
                "applyBluetooth",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(
                    com.shilapi.xcertplay.connect.IphoneWaitPolicy.Poll::class.java,
                    com.shilapi.xcertplay.connect.IphoneWaitPolicy.Poll.CONNECTED,
                ),
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(String::class.java, "acl"),
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(String::class.java, "AA:BB:CC:DD:EE:01"),
            )
            assertTrue(org.robolectric.util.ReflectionHelpers.getField<Any?>(service, "pendingWirelessLaunch") != null)
            AutoConnectSettings.save(context, false)
            org.robolectric.shadows.ShadowLooper.idleMainLooper(5_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
            assertTrue(AutoStart.gate(context).blocked().launches.isEmpty())
            assertFalse(AirPlayPersistence.loadWirelessEnabled(context))

            // 4. Re-arm settle, then manual stop during settle -> dropped, budget stays 0.
            AutoConnectSettings.save(context, true)
            org.robolectric.util.ReflectionHelpers.setField(
                service, "lastBluetooth", com.shilapi.xcertplay.connect.IphoneWaitPolicy.Poll.NOT_CONNECTED,
            )
            com.shilapi.xcertplay.connect.WirelessSettle.clock.noteBond(android.os.SystemClock.elapsedRealtime())
            org.robolectric.util.ReflectionHelpers.callInstanceMethod<Unit>(
                service,
                "applyBluetooth",
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(
                    com.shilapi.xcertplay.connect.IphoneWaitPolicy.Poll::class.java,
                    com.shilapi.xcertplay.connect.IphoneWaitPolicy.Poll.CONNECTED,
                ),
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(String::class.java, "acl"),
                org.robolectric.util.ReflectionHelpers.ClassParameter.from(String::class.java, "AA:BB:CC:DD:EE:01"),
            )
            AutoStart.gate(context).onManualStop(usbPresent = false, btConnected = true)
            org.robolectric.shadows.ShadowLooper.idleMainLooper(5_000L, java.util.concurrent.TimeUnit.MILLISECONDS)
            assertTrue(AutoStart.gate(context).blocked().launches.isEmpty())
            assertFalse(AirPlayPersistence.loadWirelessEnabled(context))
        } finally {
            service.onDestroy()
        }
    }
}
