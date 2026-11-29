package com.shilapi.xcertplay.privileged

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApStatusReaderTest {
    private class Shell(override val kind: PrivilegedShell.Kind, private val answer: String) : PrivilegedShell {
        val commands = mutableListOf<String>()
        override fun run(command: String, timeoutMs: Long): PrivilegedShell.Result {
            commands += command; return PrivilegedShell.Result(0, answer)
        }
        override fun close() = Unit
    }

    private val hostapd = "LP_HELPER " + MiniJson.write(HelperMain.statusAnswer(HotspotParsersTest.HOSTAPD_STATUS))
    private val dump = SoftApDumpParser.parse(HotspotParsersTest.IHU_SOFTAP_DUMP)
    private fun reader(shell: PrivilegedShell?, dumped: SoftApDump? = dump) =
        ApStatusReader({ shell }, HelperClient("/apk"), { dumped })

    @Test fun rootGivesFrequencyBssidAndClients() {
        val shell = Shell(PrivilegedShell.Kind.ROOT, hostapd)
        val status = reader(shell).read("ap0", "GEELY_000000")!!
        assertEquals(5180, status.frequencyMhz); assertEquals("02:00:00:00:00:01", status.bssid); assertEquals(0, status.clients)
        assertEquals(1, shell.commands.size)
        assertEquals(true, shell.commands.single().contains("'wifi-ap-status' 'ap0'"))
    }

    @Test fun withoutRootTheDumpGivesClientsButNoFrequency() {
        val status = reader(null).read("ap0", "GEELY_000000")!!
        assertNull(status.frequencyMhz); assertEquals(0, status.clients); assertNull(status.bssid)
    }

    @Test fun adbShellIsNotRoot() {
        val shell = Shell(PrivilegedShell.Kind.ADB, hostapd)
        assertNull(reader(shell).read("ap0")!!.frequencyMhz); assertEquals(0, shell.commands.size)
    }

    @Test fun anotherNetworkIsNotTrusted() {
        assertNull(reader(Shell(PrivilegedShell.Kind.ROOT, hostapd), dumped = null).read("ap0", "Other"))
    }

    @Test fun brokenHelperFallsBackToTheDump() {
        val status = reader(Shell(PrivilegedShell.Kind.ROOT, "garbage")).read("ap0")!!
        assertEquals("GEELY_000000", status.ssid); assertNull(status.frequencyMhz)
    }
}
