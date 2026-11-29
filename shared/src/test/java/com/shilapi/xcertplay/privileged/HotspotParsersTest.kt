package com.shilapi.xcertplay.privileged

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HotspotParsersTest {
    private fun softAp(version: Int, ssid: String, band: Int = 0, channel: Int = 0, hidden: Boolean = false,
        auth: Int = 4, psk: String = "secret123", tail: ByteArray = ByteArray(0)): ByteArray {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use {
            it.writeInt(version); it.writeUTF(ssid)
            if (version >= 2) { it.writeInt(band); it.writeInt(channel) }
            if (version >= 3) it.writeBoolean(hidden)
            it.writeInt(auth)
            if (auth != 0) it.writeUTF(psk)
            it.write(tail)
        }
        return bytes.toByteArray()
    }

    @Test fun softApVersion3ReadsEverything() {
        val config = SoftApConfigParser.parse(softAp(3, "Lixiang", band = 1, channel = 36, hidden = true, auth = 4))!!
        assertEquals(HotspotConfig("Lixiang", "secret123", 1, 36, true, 4, "softap.conf"), config)
        assertFalse(config.on24Ghz)
    }

    @Test fun softApVersion1HasNoBandAndMeans24Ghz() {
        val config = SoftApConfigParser.parse(softAp(1, "Old", auth = 1))!!
        assertEquals(0, config.band); assertEquals(0, config.channel); assertFalse(config.hidden)
        assertTrue(config.on24Ghz)
    }

    @Test fun softApOpenNetworkHasNoPasswordField() {
        val config = SoftApConfigParser.parse(softAp(3, "Open", auth = 0))!!
        assertEquals("", config.passphrase); assertFalse(config.secured)
    }

    @Test fun softApIgnoresTrailingBytesAndRejectsBadInput() {
        assertNotNull(SoftApConfigParser.parse(softAp(2, "X", tail = byteArrayOf(1, 2, 3))))
        assertNull(SoftApConfigParser.parse(softAp(4, "X")))
        assertNull(SoftApConfigParser.parse(softAp(0, "X")))
        assertNull(SoftApConfigParser.parse(softAp(3, "X", auth = 2)))
        assertNull(SoftApConfigParser.parse(softAp(3, "X").copyOf(10)))
        assertNull(SoftApConfigParser.parse(ByteArray(0)))
    }

    @Test fun softApAnyBandWithLowChannelIsStill24Ghz() {
        assertTrue(SoftApConfigParser.parse(softAp(2, "X", band = -1, channel = 6))!!.on24Ghz)
        assertFalse(SoftApConfigParser.parse(softAp(2, "X", band = -1, channel = 0))!!.on24Ghz)
    }

    @Test fun hostapdReadsQuotedAndHexSsid() {
        val quoted = HostapdConfParser.parse("interface=ap0\nssid2=\"My Car\"\nwpa=2\nwpa_passphrase=hunter2hunter2\nchannel=36\nhw_mode=a\n")!!
        assertEquals("My Car", quoted.ssid); assertEquals("hunter2hunter2", quoted.passphrase)
        assertEquals(1, quoted.band); assertEquals(36, quoted.channel); assertEquals(4, quoted.authType)
        val hex = HostapdConfParser.parse("ssid2=4361722d57694669\nwpa_passphrase=abcdefgh\nhw_mode=g\nchannel=6")!!
        assertEquals("Car-WiFi", hex.ssid); assertTrue(hex.on24Ghz)
    }

    @Test fun hostapdSsid2BeatsSsidAndPlainSsidWorks() {
        assertEquals("Wide", HostapdConfParser.parse("ssid=Narrow\nssid2=\"Wide\"")!!.ssid)
        assertEquals("Plain", HostapdConfParser.parse("ssid=Plain\n# comment\n")!!.ssid)
        assertNull(HostapdConfParser.parse("channel=6"))
    }

    @Test fun hostapdWithOnlyWpaPskHasNoPassword() {
        val config = HostapdConfParser.parse("ssid=Net\nwpa=2\nwpa_psk=" + "a".repeat(64))!!
        assertTrue(config.secured); assertNull(config.passphrase)
        val open = HostapdConfParser.parse("ssid=Free\nchannel=1\nhw_mode=g")!!
        assertFalse(open.secured); assertEquals("", open.passphrase)
    }

    private val dump = """
        Some other section
        --Dump of SoftApManager--
        current StateMachine mode: StartedState
        mApInterfaceName: ap0
        mIfaceIsUp: true
        mApConfig.SSID: CarNet
        mApConfig.apBand: 1
        mNumAssociatedStations: 2
        mReportedFrequency: 5180
        --Dump of WifiMetrics--
        mNumAssociatedStations: 99
    """.trimIndent()

    @Test fun dumpReadsTheSoftApBlockOnly() {
        assertEquals(SoftApDump("ap0", "CarNet", 1, 5180, 2), SoftApDumpParser.parse(dump))
    }

    @Test fun dumpToleratesEqualsSignsQuotesAndMissingFields() {
        val parsed = SoftApDumpParser.parse("Dump of SoftApManager\n  mApConfig.SSID=Q\n  mReportedFrequency = 2437 MHz\n")!!
        assertEquals("Q", parsed.ssid); assertEquals(2437, parsed.frequencyMhz); assertNull(parsed.clients)
        assertNull(SoftApDumpParser.parse("Dump of SoftApManager\n mIfaceIsUp: true"))
        assertNull(SoftApDumpParser.parse("nothing useful"))
        assertNull(SoftApDumpParser.parse("Dump of SoftApManager\n mReportedFrequency: -1\n")?.frequencyMhz)
    }

    @Test fun dumpPicksTheBlockOfTheRequestedInterface() {
        val two = "Dump of SoftApManager\nmApInterfaceName: wlan1\nmReportedFrequency: 2412\n" +
            "Dump of SoftApManager\nmApInterfaceName: ap0\nmReportedFrequency: 5745\n"
        assertEquals(5745, SoftApDumpParser.parse(two, "ap0")!!.frequencyMhz)
        assertEquals(2412, SoftApDumpParser.parse(two)!!.frequencyMhz)
    }

    @Test fun dumpOfTheHeadUnitWithAnUnreportedFrequency() {
        val parsed = SoftApDumpParser.parse(IHU_SOFTAP_DUMP, "ap0")!!
        assertEquals(SoftApDump("ap0", "GEELY_000000", 1, null, 0, "CN"), parsed)
        assertNull(parsed.frequencyMhz)
    }

    @Test fun ssidQuotesInTheDumpBelongToTheName() {
        assertEquals("\"Q\"", SoftApDumpParser.parse("Dump of SoftApManager\n  mApConfig.SSID=\"Q\"\n")!!.ssid)
    }

    @Test fun hostapdStatusOfTheHeadUnit() {
        val status = HostapdStatusParser.parse(HOSTAPD_STATUS)!!
        assertEquals(ApStatus(5180, 36, "02:00:00:00:00:01", "GEELY_000000", 0), status)
    }

    @Test fun hostapdStatusSumsClientsAndIgnoresGarbage() {
        val two = "freq=2437\nchannel=6\nbssid[0]=AA:BB:CC:DD:EE:01\nnum_sta[0]=2\nbssid[1]=aa:bb:cc:dd:ee:02\nnum_sta[1]=1\nssid[1]=Guest\n"
        assertEquals(ApStatus(2437, 6, "aa:bb:cc:dd:ee:01", null, 3), HostapdStatusParser.parse(two))
        assertNull(HostapdStatusParser.parse("Failed to connect to hostapd - wpa_ctrl_open: No such file"))
        assertNull(HostapdStatusParser.parse("freq=0\nstate=DISABLED"))
    }

    @Test fun dumpWithoutHeaderIsScannedAsAWhole() {
        assertEquals(5180, SoftApDumpParser.parse("mApConfig.SSID: A\nmReportedFrequency: 5180")!!.frequencyMhz)
    }

    companion object {
        /** `dumpsys wifi` on the head unit with the hotspot on (2026-11-29). */
        val IHU_SOFTAP_DUMP = """
            --Dump of SoftApManager--
            mApInterfaceName: ap0
            mCountryCode: CN
            mApConfig.SSID: GEELY_000000
            mApConfig.apBand: 1
            mApConfig.hiddenSSID: false
            mNumAssociatedStations: 0
            mReportedFrequency: -1
        """.trimIndent()

        /** `/vendor/bin/hostapd_cli -i ap0 status` with the hotspot on (2026-11-29). */
        val HOSTAPD_STATUS = """
            state=ENABLED
            phy=phy0
            freq=5180
            hw_mode=a
            channel=36
            secondary_channel=0
            ieee80211n=1
            ieee80211ac=0
            beacon_int=100
            bss[0]=ap0
            bssid[0]=02:00:00:00:00:01
            ssid[0]=GEELY_000000
            num_sta[0]=0
        """.trimIndent()
    }
}
