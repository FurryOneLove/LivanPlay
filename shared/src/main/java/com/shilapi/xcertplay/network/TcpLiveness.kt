package com.shilapi.xcertplay.network

import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import java.io.FileDescriptor
import java.net.Socket

/**
 * Detect a vanished iPhone on a wireless AirPlay TCP socket within about 5 s.
 *
 * Keepalive probes start after 2 s of silence and repeat every 1 s. With TCP_USER_TIMEOUT set, Linux
 * ignores TCP_KEEPCNT: it drops the connection at the first keepalive tick after the 5 s user timeout
 * with an unanswered probe, so the effective detection is about 5 s, not 2 + 3 x 1 s. TCP_USER_TIMEOUT
 * also covers our own unacknowledged data (touch events) with no probes running.
 */
internal object TcpLiveness {
    const val KEEPIDLE_SECONDS = 2
    const val KEEPINTVL_SECONDS = 1
    const val KEEPCNT = 3
    const val USER_TIMEOUT_MS = 5_000

    // Linux UAPI <linux/tcp.h>; the SDK's OsConstants omits these on API 25-28.
    private const val TCP_KEEPIDLE = 4
    private const val TCP_KEEPINTVL = 5
    private const val TCP_KEEPCNT = 6
    private const val TCP_USER_TIMEOUT = 18

    /** The wired NCM/tun path's original tuning (10 s idle, 20 s deadline), unchanged. */
    fun configureWired(socket: Socket, diagnostic: (String) -> Unit) {
        socket.keepAlive = true
        // Before 29, fromSocket owns the original descriptor rather than a duplicate.
        if (Build.VERSION.SDK_INT < 29) return
        try {
            ParcelFileDescriptor.fromSocket(socket).use { duplicate ->
                val fd = duplicate.fileDescriptor
                Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, TCP_KEEPIDLE, 10)
                Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, TCP_KEEPINTVL, 3)
                Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, TCP_KEEPCNT, 3)
                Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, OsConstants.TCP_USER_TIMEOUT, 20_000)
                diagnostic("TCP peer health enabled idle=10s interval=3s count=3 deadline=20000ms; no video-idle timeout")
            }
        } catch (failure: Exception) {
            diagnostic("TCP peer health tuning unavailable: ${failure.javaClass.simpleName}")
        }
    }

    /** Never throws; logs one line through [diagnostic] saying whether the options were applied. */
    fun configure(socket: Socket, label: String, diagnostic: (String) -> Unit) {
        val summary = "idle=${KEEPIDLE_SECONDS}s interval=${KEEPINTVL_SECONDS}s count=$KEEPCNT " +
            "userTimeout=${USER_TIMEOUT_MS}ms"
        val keepAliveSet = runCatching { socket.keepAlive = true }.isSuccess
        val result = runCatching {
            applyOptions(socket)
        }
        val message = if (result.isSuccess && keepAliveSet) {
            "TCP liveness $label applied via ${result.getOrNull()} $summary"
        } else {
            "TCP liveness $label NOT applied keepAlive=$keepAliveSet " +
                "error=${result.exceptionOrNull()?.let { it.javaClass.simpleName + ": " + it.message } ?: "none"}"
        }
        runCatching { diagnostic(message) }
    }

    private fun applyOptions(socket: Socket): String {
        val direct = directDescriptor(socket)
        if (direct != null) {
            setOptions(direct.first)
            return direct.second
        }
        // API 29+: fromSocket duplicates the descriptor; setsockopt on a dup affects the same socket.
        check(Build.VERSION.SDK_INT >= 29) { "no socket descriptor access on API ${Build.VERSION.SDK_INT}" }
        ParcelFileDescriptor.fromSocket(socket).use { setOptions(it.fileDescriptor) }
        return "ParcelFileDescriptor"
    }

    private fun setOptions(fd: FileDescriptor) {
        Os.setsockoptInt(fd, OsConstants.SOL_SOCKET, OsConstants.SO_KEEPALIVE, 1)
        Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, TCP_KEEPIDLE, KEEPIDLE_SECONDS)
        Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, TCP_KEEPINTVL, KEEPINTVL_SECONDS)
        // Ignored by Linux once TCP_USER_TIMEOUT is set; kept for kernels that honor it.
        Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, TCP_KEEPCNT, KEEPCNT)
        Os.setsockoptInt(fd, OsConstants.IPPROTO_TCP, TCP_USER_TIMEOUT, USER_TIMEOUT_MS)
    }

    /** The socket's own descriptor (not a dup), which is the only option before API 29. */
    private fun directDescriptor(socket: Socket): Pair<FileDescriptor, String>? {
        runCatching {
            val method = Socket::class.java.getDeclaredMethod("getFileDescriptor\$")
            method.isAccessible = true
            (method.invoke(socket) as? FileDescriptor)?.takeIf { it.valid() }
        }.getOrNull()?.let { return it to "Socket.getFileDescriptor$" }
        return runCatching {
            val impl = Socket::class.java.getDeclaredField("impl").apply { isAccessible = true }.get(socket)
            val field = Class.forName("java.net.SocketImpl").getDeclaredField("fd").apply { isAccessible = true }
            (field.get(impl) as? FileDescriptor)?.takeIf { it.valid() }
        }.getOrNull()?.let { it to "SocketImpl.fd" }
    }
}
