package com.shilapi.xcertplay.connect

import android.bluetooth.BluetoothAdapter
import android.content.Context
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.AutoStart
import com.shilapi.xcertplay.DiPlayPreferences
import com.shilapi.xcertplay.connect.IhuHomePolicy.RootCard
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.privileged.HeadUnitSetup
import com.shilapi.xcertplay.privileged.HotspotCredentialSync
import com.shilapi.xcertplay.privileged.PrivilegedShell
import com.shilapi.xcertplay.privileged.RootAvailability
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class IhuProvisioningTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    // --- Bluetooth target without a choice ---

    @Test fun bondedCandidatesAreTheFallbackOnlyWithoutAChosenOrLastSessionPhone() {
        assertEquals(setOf("AA:01", "AA:02"), AutoStartTargets.select(null, null, listOf("aa:01", "AA:02")))
        assertEquals(setOf("AA:01", "AA:02"), AutoStartTargets.select(" ", "", listOf("aa:01", "AA:02")))
        assertEquals(setOf("CC:DD"), AutoStartTargets.select(null, "cc:dd", listOf("AA:01")))
        assertEquals(setOf("AA:BB"), AutoStartTargets.select("aa:bb", "CC:DD", listOf("AA:01")))
        assertTrue(AutoStartTargets.select(null, null, emptyList()).isEmpty())
        assertTrue(AutoStartTargets.select(null, null, listOf(" ")).isEmpty())
    }

    @Test fun aCandidateEventTriggersTheAutoStartAndOthersDoNot() {
        val targets = AutoStartTargets.select(null, null, listOf("AA:01"))
        assertTrue(AutoStartTargets.isTargetEvent("aa:01", targets))
        assertFalse(AutoStartTargets.isTargetEvent("BB:02", targets))
    }

    @Test fun autoStartTargetsComeFromBondedIphonesOnAFreshInstall() {
        val adapter = BluetoothAdapter.getDefaultAdapter()
        val byName = adapter.getRemoteDevice("AA:BB:CC:DD:EE:01").also { shadowOf(it).setName("Ilya\u2019s iPhone") }
        val byRecord = adapter.getRemoteDevice("AA:BB:CC:DD:EE:03").also {
            shadowOf(it).setName("Phone"); shadowOf(it).setUuids(arrayOf(android.os.ParcelUuid.fromString("00000000-deca-fade-deca-deafdecacafe")))
        }
        val carKit = adapter.getRemoteDevice("AA:BB:CC:DD:EE:02").also { shadowOf(it).setName("Car kit") }
        shadowOf(adapter).setBondedDevices(setOf(byName, byRecord, carKit))

        assertEquals(setOf("AA:BB:CC:DD:EE:01", "AA:BB:CC:DD:EE:03"), AutoStart.bluetoothTargets(app))

        // After a first session the phone of that session is preferred, as before.
        app.getSharedPreferences("diplay_auto_start_phone", Context.MODE_PRIVATE).edit()
            .putString("address", "AA:BB:CC:DD:EE:03").commit()
        assertEquals(setOf("AA:BB:CC:DD:EE:03"), AutoStart.bluetoothTargets(app))
        // A phone the driver chose still wins over everything.
        DiPlayPreferences.savePhone(app, "aa:bb:cc:dd:ee:01", "iPhone")
        assertEquals(setOf("AA:BB:CC:DD:EE:01"), AutoStart.bluetoothTargets(app))
    }

    @Test fun aLoneUnrelatedBondedDeviceIsNotAnAutoStartTarget() {
        val adapter = BluetoothAdapter.getDefaultAdapter()
        val carKit = adapter.getRemoteDevice("AA:BB:CC:DD:EE:02").also { shadowOf(it).setName("Car kit") }
        shadowOf(adapter).setBondedDevices(setOf(carKit))
        assertTrue(AutoStart.bluetoothTargets(app).isEmpty())
    }

    // --- Transport ---

    @Test fun theCableWinsOtherwiseWireless() {
        assertEquals(TransportArbiter.Transport.WIRED, TransportArbiter.initialTransport(true))
        assertEquals(TransportArbiter.Transport.WIRELESS, TransportArbiter.initialTransport(false))
    }

    // --- Home status and the root card ---

    @Test fun statusLineFollowsTheSession() {
        assertEquals(IhuHomePolicy.Status.WAITING_FOR_IPHONE, IhuHomePolicy.status(false, false))
        assertEquals(IhuHomePolicy.Status.CONNECTING, IhuHomePolicy.status(false, true))
        assertEquals(IhuHomePolicy.Status.CONNECTED, IhuHomePolicy.status(true, true))
    }

    @Test fun theRootCardVariants() {
        fun card(complete: Boolean, root: RootAvailability, magisk: Boolean, dismissed: Boolean = false) =
            IhuHomePolicy.rootCard(complete, root, magisk, dismissed)
        assertEquals(RootCard.ALLOW_IN_MAGISK, card(false, RootAvailability.REFUSED, magisk = true))
        assertEquals(RootCard.ALLOW_IN_ROOT_MANAGER, card(false, RootAvailability.REFUSED, magisk = false))
        assertEquals(RootCard.NO_ROOT, card(false, RootAvailability.MISSING, magisk = false))
        assertEquals(RootCard.NONE, card(false, RootAvailability.MISSING, magisk = false, dismissed = true))
        // Root not asked yet or granted: nothing to ask. A complete setup never shows a card.
        assertEquals(RootCard.NONE, card(false, RootAvailability.UNKNOWN, magisk = true))
        assertEquals(RootCard.NONE, card(false, RootAvailability.AVAILABLE, magisk = true))
        assertEquals(RootCard.NONE, card(true, RootAvailability.REFUSED, magisk = true))
        assertEquals(RootCard.NONE, card(true, RootAvailability.MISSING, magisk = false))
    }

    // --- HOTSPOT_CREDENTIALS step ---

    private class Shell : PrivilegedShell {
        override val kind = PrivilegedShell.Kind.ROOT
        override fun run(command: String, timeoutMs: Long) = PrivilegedShell.Result(0, "")
        override fun close() = Unit
    }

    @Test fun theCredentialStepSavesTheCarHotspotAndSwitchesWirelessOn() {
        val store = PrefsHotspotCredentialStore(app)
        AirPlayPersistence.saveWirelessEnabled(app, false)
        AirPlayPersistence.saveWirelessHotspotMode(app, WirelessHotspotMode.EXISTING_WIFI)
        val credentials = IhuHotspotCredentials(app, store, read = {
            store.ssid = "GEELY-1234"; store.passphrase = "passw0rd!"
            HotspotCredentialSync.Outcome(HotspotCredentialSync.Source.ROOT, credentialsUpdated = true)
        })
        assertFalse(credentials.saved())
        assertTrue(credentials.sync(Shell()))
        assertTrue(credentials.saved())
        assertEquals("GEELY-1234", AirPlayPersistence.loadManualHotspotSsid(app))
        assertEquals("passw0rd!", AirPlayPersistence.loadManualHotspotPassphrase(app))
        assertTrue(AirPlayPersistence.loadWirelessEnabled(app))
        assertEquals(WirelessHotspotMode.MANUAL, AirPlayPersistence.loadWirelessHotspotMode(app))
    }

    @Test fun withoutARootReadingNothingIsClaimed() {
        val store = PrefsHotspotCredentialStore(app)
        AirPlayPersistence.saveWirelessEnabled(app, false)
        val credentials = IhuHotspotCredentials(app, store, read = {
            HotspotCredentialSync.Outcome(HotspotCredentialSync.Source.SAVED)
        })
        assertFalse(credentials.sync(Shell()))
        assertFalse(AirPlayPersistence.loadWirelessEnabled(app))
        // The step is part of the setup's contract.
        assertTrue(HeadUnitSetup.Step.values().contains(HeadUnitSetup.Step.HOTSPOT_CREDENTIALS))
    }
}
