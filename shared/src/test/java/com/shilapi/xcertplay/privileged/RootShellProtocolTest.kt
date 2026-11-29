package com.shilapi.xcertplay.privileged

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.PipedInputStream
import java.io.PipedOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RootShellProtocolTest {
    /** Answers each written command line with [reply] (given the marker found in the line). */
    private class FakeSu(private val reply: (String, String) -> String?) {
        val toProcess = object : java.io.OutputStream() {
            private val buffer = ByteArrayOutputStream()
            override fun write(b: Int) {
                if (b == '\n'.code) {
                    val line = buffer.toString("UTF-8"); buffer.reset()
                    val marker = Regex("__LVP_[A-Za-z0-9]+_\\d+_").find(line)!!.value
                    reply(line, marker)?.let { out.write(it.toByteArray()); out.flush() }
                } else buffer.write(b)
            }
        }
        private val pipeIn = PipedInputStream(1 shl 16)
        private val out = PipedOutputStream(pipeIn)
        val fromProcess: InputStream get() = pipeIn
    }

    @Test fun readsOutputAndExitStatusUpToMarker() {
        val su = FakeSu { _, marker -> "hello\nworld\n\n${marker}3\n" }
        val protocol = RootShellProtocol(su.toProcess, su.fromProcess, nonce = "t", graceMs = 0)
        val result = protocol.exec("echo", 1_000)
        assertEquals(PrivilegedShell.Result(3, "hello\nworld"), result)
        assertFalse(protocol.broken)
    }

    @Test fun commandIsWrappedWithTimeoutAndMarker() {
        var seen = ""
        val su = FakeSu { line, marker -> seen = line; "${marker}0\n" }
        RootShellProtocol(su.toProcess, su.fromProcess, nonce = "t", graceMs = 0).exec("pm grant a.b c", 10_000)
        assertTrue(seen, seen.startsWith("timeout 10 sh -c 'pm grant a.b c' 2>&1 </dev/null; printf"))
    }

    @Test fun timeoutBreaksTheSession() {
        val su = FakeSu { _, _ -> null }
        val protocol = RootShellProtocol(su.toProcess, su.fromProcess, nonce = "t", graceMs = 0)
        assertNull(protocol.exec("sleep", 100))
        assertTrue(protocol.broken)
        assertNull(protocol.exec("id", 100))
    }

    @Test fun closedStreamBreaksTheSession() {
        val su = FakeSu { _, _ -> null }
        su.fromProcess.close()
        val protocol = RootShellProtocol(su.toProcess, su.fromProcess, nonce = "t", graceMs = 0)
        assertNull(protocol.exec("id", 200))
        assertTrue(protocol.broken)
    }

    @Test fun uidZeroIsRoot() {
        val su = FakeSu { _, marker -> "uid=0(root) gid=0(root) groups=0(root)\n\n${marker}0\n" }
        assertTrue(RootShellProtocol(su.toProcess, su.fromProcess, nonce = "t").verifyRoot(1_000))
    }

    @Test fun otherUidIsNotRoot() {
        val su = FakeSu { _, marker -> "uid=2000(shell) gid=2000(shell)\n\n${marker}0\n" }
        assertFalse(RootShellProtocol(su.toProcess, su.fromProcess, nonce = "t").verifyRoot(1_000))
    }

    @Test fun uidThatMerelyContainsZeroIsNotRoot() {
        val su = FakeSu { _, marker -> "uid=10(x) gid=0(root)\n\n${marker}0\n" }
        assertFalse(RootShellProtocol(su.toProcess, su.fromProcess, nonce = "t").verifyRoot(1_000))
    }

    @Test fun markerSequenceIsUniquePerCommand() {
        val markers = mutableListOf<String>()
        val su = FakeSu { _, marker -> markers += marker; "${marker}0\n" }
        val protocol = RootShellProtocol(su.toProcess, su.fromProcess, nonce = "t", graceMs = 0)
        protocol.exec("a", 1_000); protocol.exec("b", 1_000)
        assertEquals(2, markers.toSet().size)
    }

    @Test fun interruptedCallerGetsNullAndKeepsItsInterruptFlag() {
        val su = FakeSu { _, _ -> null }
        val protocol = RootShellProtocol(su.toProcess, su.fromProcess, nonce = "t", graceMs = 0)
        var result: PrivilegedShell.Result? = PrivilegedShell.Result(0, "")
        var flag = false
        val caller = Thread {
            result = protocol.exec("sleep", 30_000)
            flag = Thread.currentThread().isInterrupted
        }
        caller.start(); Thread.sleep(200); caller.interrupt(); caller.join(3_000)
        assertFalse(caller.isAlive); assertNull(result); assertTrue(flag); assertTrue(protocol.broken)
    }
}
