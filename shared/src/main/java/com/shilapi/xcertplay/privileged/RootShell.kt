package com.shilapi.xcertplay.privileged

import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * One `su` session per process. Magisk asks (and shows its toast) only when a session opens, not for
 * each of the commands. The session closes after [IDLE_CLOSE_MS] without use.
 * Uses `/sbin/su`, then `/system/bin/su`; never `/system/xbin/su` and no PATH lookup.
 */
object RootShell : PrivilegedShell {
    const val OPEN_TIMEOUT_MS = 30_000L
    private const val IDLE_CLOSE_MS = 10 * 60 * 1000L
    private val SU_BINARIES = listOf("/sbin/su", "/system/bin/su")

    override val kind get() = PrivilegedShell.Kind.ROOT

    private var process: Process? = null
    private var protocol: RootShellProtocol? = null
    private var lastUse = 0L
    private val idleTimer: ScheduledExecutorService by lazy {
        Executors.newSingleThreadScheduledExecutor { runnable ->
            Thread(runnable, "root-shell-idle").apply { isDaemon = true }
        }
    }

    /** Serializes openers only; [isOpen] and [run] stay available while the Magisk window is up. */
    private val openLock = Any()

    /** A `su` binary exists on this device, whether or not it will answer. */
    fun suExists(): Boolean = SU_BINARIES.any { File(it).exists() }

    /** Opens the session (the Magisk window shows here) and checks uid 0. */
    fun open(timeoutMs: Long = OPEN_TIMEOUT_MS): Boolean = synchronized(openLock) {
        if (isOpen()) return true
        shutdown()
        try {
            val binary = SU_BINARIES.firstOrNull { File(it).exists() } ?: return false
            val started = ProcessBuilder(binary).redirectErrorStream(true).start()
            val session = RootShellProtocol(started.outputStream, started.inputStream)
            synchronized(this) {
                process = started
                protocol = session
            }
            if (session.verifyRoot(timeoutMs)) {
                touch()
                return true
            }
        } catch (_: Exception) {
        }
        shutdown()
        false
    }

    @Synchronized
    fun isOpen(): Boolean = process?.isAlive == true && protocol?.broken == false

    @Synchronized
    override fun run(command: String, timeoutMs: Long): PrivilegedShell.Result {
        val session = protocol
        if (!isOpen() || session == null) return PrivilegedShell.Result(-1, "")
        val result = session.exec(command, timeoutMs)
        if (result == null) {
            shutdown()
            return PrivilegedShell.Result(-1, "")
        }
        touch()
        return result
    }

    /** The shared session stays open for the next caller. */
    override fun close() = Unit

    @Synchronized
    fun shutdown() {
        process?.let { running ->
            runCatching { running.outputStream.write("exit\n".toByteArray()); running.outputStream.flush() }
            runCatching { if (!running.waitFor(1, TimeUnit.SECONDS)) running.destroyForcibly() }
            runCatching { running.destroyForcibly() }
        }
        process = null
        protocol = null
    }

    private fun touch() {
        lastUse = System.nanoTime()
        idleTimer.schedule({ closeIfIdle() }, IDLE_CLOSE_MS + 1_000, TimeUnit.MILLISECONDS)
    }

    @Synchronized
    private fun closeIfIdle() {
        if ((System.nanoTime() - lastUse) / 1_000_000 >= IDLE_CLOSE_MS) shutdown()
    }
}
