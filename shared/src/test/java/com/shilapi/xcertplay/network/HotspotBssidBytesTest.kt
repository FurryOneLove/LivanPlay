package com.shilapi.xcertplay.network

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertNull
import org.junit.Test

class HotspotBssidBytesTest {
    @Test fun parsesAColonSeparatedMac() {
        assertArrayEquals(
            byteArrayOf(0x0a, 0x1b, 0x2c, 0x3d, 0x4e, 0x5f.toByte()),
            HotspotInterfaceBssid.toBytes("0A:1b:2C:3d:4E:5f"),
        )
    }

    @Test fun rejectsMissingMalformedAndPlaceholderAddresses() {
        assertNull(HotspotInterfaceBssid.toBytes(null))
        assertNull(HotspotInterfaceBssid.toBytes("0a:1b:2c"))
        assertNull(HotspotInterfaceBssid.toBytes("zz:1b:2c:3d:4e:5f"))
        assertNull(HotspotInterfaceBssid.toBytes("00:00:00:00:00:00"))
        assertNull(HotspotInterfaceBssid.toBytes("02:00:00:00:00:00"))
    }
}
