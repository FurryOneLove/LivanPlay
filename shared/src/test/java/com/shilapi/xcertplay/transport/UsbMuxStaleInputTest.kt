package com.shilapi.xcertplay.transport

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter

/** Stale bytes left in bulk IN by a previous session must not fail the USBMUX handshake. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33], manifest = Config.NONE,
    shadows = [EvidenceUsbConnectionShadow::class, EvidenceUsbRequestShadow::class])
class UsbMuxStaleInputTest {
    @Before fun resetReplay() { UsbEvidenceReplay.reset() }

    @Test fun staleSyslogTailBeforeVersionReplyIsDiscarded() {
        // 4092 bytes of text whose first word reads as an absurd frame length (the logged
        // "Invalid USBMUX frame length 1211079477"), then the real reply.
        val garbage = ByteArray(4092) { index -> "HOST syslog tail ".toByteArray()[index % 17] }
        UsbEvidenceReplay.transfers.add(garbage)
        UsbEvidenceReplay.transfers.add(versionReply)
        val host = Iap2UsbMuxHost.open(pipe())
        try {
            assertEquals(listOf(20, 17), UsbEvidenceReplay.writes.map { it.size })
        } finally { host.close() }
    }

    @Test fun bufferResyncKeepsTheVersionReplyAndDropsTheRest() {
        val buffer = UsbMuxFrameBuffer()
        buffer.append(ByteArray(100) { 0x41 } + versionReply)
        assertTrue(buffer.resyncToVersion())
        assertEquals(20, buffer.takeFrame()!!.length)
        assertEquals(0, buffer.bufferedBytes)
    }

    @Test fun bufferResyncWithoutVersionDiscardsEverything() {
        val buffer = UsbMuxFrameBuffer()
        buffer.append(ByteArray(64) { 0x41 })
        assertFalse(buffer.resyncToVersion())
        assertEquals(0, buffer.bufferedBytes)
        buffer.append(ByteArray(8))
        assertEquals(8, buffer.discardAll())
    }

    @Test fun closeSendsResetToConnectedStreams() {
        UsbEvidenceReplay.transfers.add(versionReply)
        val host = Iap2UsbMuxHost.open(pipe())
        val synAck = ByteArray(36).also {
            it[3] = 6; it[7] = 36
            it[8] = 0xfa.toByte(); it[9] = 0xce.toByte(); it[10] = 0xfa.toByte(); it[11] = 0xce.toByte()
            it[19] = 1 // TCP destination port = our first source port
            it[28] = 0x50 // 20-byte TCP header
            it[29] = 0x12 // SYN|ACK
        }
        val feeder = Thread {
            val deadline = System.nanoTime() + 2_000_000_000L
            while (UsbEvidenceReplay.writes.size < 3 && System.nanoTime() < deadline) Thread.sleep(1)
            synchronized(UsbEvidenceReplay.transfers) { UsbEvidenceReplay.transfers.add(synAck) }
        }.apply { start() }
        host.connect(timeoutMillis = 3_000)
        feeder.join()
        host.close()
        val last = UsbEvidenceReplay.writes.last()
        assertEquals(36, last.size)
        assertEquals(0x14, last[16 + 13].toInt() and 0xff) // RST|ACK
    }

    private fun pipe(): Iap2UsbSession {
        val connection = ReflectionHelpers.callConstructor(UsbDeviceConnection::class.java,
            ClassParameter.from(UsbDevice::class.java, null))
        fun endpoint(address: Int): UsbEndpoint = ReflectionHelpers.callConstructor(
            UsbEndpoint::class.java, ClassParameter.from(Int::class.javaPrimitiveType, address),
            ClassParameter.from(Int::class.javaPrimitiveType, 2),
            ClassParameter.from(Int::class.javaPrimitiveType, 512),
            ClassParameter.from(Int::class.javaPrimitiveType, 0))
        return Iap2UsbSession(connection, endpoint(0x04), endpoint(0x85))
    }

    private companion object {
        val versionReply = byteArrayOf(0, 0, 0, 0, 0, 0, 0, 20, 0, 0, 0, 2, 0, 0, 0, 0, 0, 0, 0, 0)
    }
}
