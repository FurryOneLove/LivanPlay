package com.shilapi.xcertplay.privileged

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HotspotCredentialSyncTest {
    private class Store(
        override var ssid: String = "", override var passphrase: String = "", override var band: Int = -1,
        override var channel: Int = 0, override var secured: Boolean = true,
        override var keepBand: Boolean = false, override var previousConfigJson: String? = null,
    ) : HotspotCredentialStore

    private class Shell(override val kind: PrivilegedShell.Kind, private val answers: (String) -> String) : PrivilegedShell {
        val commands = mutableListOf<String>()
        var closed = 0
        override fun run(command: String, timeoutMs: Long): PrivilegedShell.Result {
            commands += command; return PrivilegedShell.Result(0, answers(command))
        }
        override fun close() { closed++ }
    }

    private val config24 = HotspotConfig("Car", "pass1234", 0, 0, false, 4, "api")
    private fun get(config: HotspotConfig) = "LP_HELPER " + MiniJson.write(linkedMapOf<String, Any?>("ok" to true).apply { putAll(config.toMap()) })
    private fun rootShell(config: HotspotConfig = config24, setOk: Boolean = true) = Shell(PrivilegedShell.Kind.ROOT) { cmd ->
        when {
            "'wifi-ap-get'" in cmd -> get(config)
            "'wifi-ap-set-band5'" in cmd ->
                "LP_HELPER " + MiniJson.write(mapOf("ok" to setOk, "prev" to config.toJson()))
            "'wifi-ap-restore'" in cmd -> "LP_HELPER {\"ok\":true}"
            else -> ""
        }
    }

    private fun sync(store: Store, shell: PrivilegedShell?, dump: SoftApDump? = null, enabled: Boolean? = false,
        log: MutableList<String> = mutableListOf(), allowBandMove: Boolean = true) =
        HotspotCredentialSync(store, { shell }, HelperClient("/apk", java.nio.file.Files.createTempDirectory("helper").toFile()), { dump }, { enabled }, log::add, allowBandMove)

    @Test fun rootReadSavesCredentialsAndMovesIdleHotspotTo5Ghz() {
        val store = Store(); val shell = rootShell()
        val outcome = sync(store, shell, enabled = false).sync()
        assertEquals(HotspotCredentialSync.Source.ROOT, outcome.source)
        assertTrue(outcome.credentialsUpdated); assertTrue(outcome.movedTo5Ghz)
        assertEquals("Car", store.ssid); assertEquals("pass1234", store.passphrase)
        assertEquals(HotspotConfig.BAND_5, store.band); assertEquals(0, store.channel)
        assertEquals(config24, HotspotConfig.fromJson(store.previousConfigJson!!))
        assertEquals(2, shell.commands.size); assertEquals(1, shell.closed)
    }

    @Test fun runningHotspotIsNeverChangedEvenWithoutClients() {
        val store = Store(); val shell = rootShell()
        val outcome = sync(store, shell, dump = SoftApDump("ap0", "Car", 0, 2437, 0), enabled = true).sync()
        assertFalse(outcome.movedTo5Ghz); assertEquals(1, shell.commands.size)
        assertEquals(0, store.band); assertNull(store.previousConfigJson)
    }

    @Test fun unknownHotspotStateIsNotTouched() {
        assertFalse(sync(Store(), rootShell(), dump = null, enabled = null).sync().movedTo5Ghz)
    }

    @Test fun bandMoveIsOffByDefault() {
        val shell = rootShell()
        assertFalse(HotspotCredentialSync.BAND_MOVE_ENABLED)
        assertFalse(sync(Store(), shell, enabled = false, allowBandMove = HotspotCredentialSync.BAND_MOVE_ENABLED).sync().movedTo5Ghz)
        assertEquals(1, shell.commands.size)
    }

    @Test fun keepBandAndFiveGhzNeverChangeTheConfiguration() {
        val kept = rootShell()
        assertFalse(sync(Store(keepBand = true), kept).sync().movedTo5Ghz); assertEquals(1, kept.commands.size)
        val fiveGhz = rootShell(config24.copy(band = 1, channel = 36))
        assertFalse(sync(Store(), fiveGhz).sync().movedTo5Ghz); assertEquals(1, fiveGhz.commands.size)
    }

    @Test fun failedBandChangeKeepsSavedBandAndPreviousConfig() {
        val store = Store(); val outcome = sync(store, rootShell(setOk = false)).sync()
        assertFalse(outcome.movedTo5Ghz); assertEquals(0, store.band); assertNull(store.previousConfigJson)
    }

    @Test fun unknownPasswordKeepsTheSavedOne() {
        val store = Store(passphrase = "kept1234")
        sync(store, rootShell(config24.copy(passphrase = null, band = 1))).sync()
        assertEquals("kept1234", store.passphrase)
    }

    @Test fun withoutRootSavedDataStaysAndIsCheckedAgainstTheDump() {
        val store = Store(ssid = "Car", passphrase = "pw")
        val same = sync(store, null, dump = SoftApDump(null, "Car", null, null, null)).sync()
        assertEquals(HotspotCredentialSync.Source.SAVED, same.source); assertFalse(same.ssidMismatch)
        val differs = sync(store, null, dump = SoftApDump(null, "Other", null, null, null)).sync()
        assertTrue(differs.ssidMismatch); assertEquals("Car", store.ssid)
        val adb = Shell(PrivilegedShell.Kind.ADB) { "" }
        assertEquals(HotspotCredentialSync.Source.SAVED, sync(store, adb).sync().source)
        assertEquals(1, adb.closed); assertTrue(adb.commands.isEmpty())
    }

    @Test fun brokenHelperFallsBackToSavedData() {
        val shell = Shell(PrivilegedShell.Kind.ROOT) { "garbage" }
        assertEquals(HotspotCredentialSync.Source.SAVED, sync(Store(ssid = "A"), shell).sync().source)
    }

    @Test fun restoreWritesPreviousConfigAndClearsIt() {
        val store = Store(previousConfigJson = config24.toJson(), band = 1)
        val shell = rootShell()
        assertTrue(sync(store, shell).restorePrevious())
        assertNull(store.previousConfigJson); assertEquals(0, store.band)
        assertTrue(shell.commands.single().contains("'wifi-ap-restore'"))
        assertTrue(sync(Store(), shell).restorePrevious())
        assertFalse(sync(Store(previousConfigJson = config24.toJson()), null).restorePrevious())
    }
}
