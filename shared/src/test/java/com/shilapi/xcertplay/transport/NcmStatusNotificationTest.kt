package com.shilapi.xcertplay.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NcmStatusNotificationTest {
    private fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test fun parsesConnectedNotificationFromTheCapturedLog() {
        val parsed = NcmStatusNotification.parse(hex("a100010004000000"))!!
        assertEquals(true, parsed.networkConnected)
        assertEquals(4, parsed.index)
        assertTrue(parsed.describe().contains("CONNECTED"))
    }

    @Test fun parsesDisconnectedNotificationFromTheCapturedLog() {
        val parsed = NcmStatusNotification.parse(hex("a100000004000000"))!!
        assertEquals(false, parsed.networkConnected)
        assertTrue(parsed.describe().contains("wValue=0"))
        assertTrue(parsed.describe().contains("DISCONNECTED"))
    }

    @Test fun otherNotificationsAndShortReadsAreNotNetworkState() {
        assertNull(NcmStatusNotification.parse(hex("a12a000004000800"))!!.networkConnected)
        assertNull(NcmStatusNotification.parse(hex("a1000100")))
    }
}
