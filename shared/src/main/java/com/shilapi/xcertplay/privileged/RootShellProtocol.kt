package com.shilapi.xcertplay.privileged

import java.io.BufferedReader
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.OutputStream
import java.util.concurrent.atomic.AtomicReference

/**
 * The line protocol of one long-lived `su` session, separated from the process so it can be tested
 * with fake streams. Every command is written to [stdin]; its output is read from [stdout] up to a
 * marker line carrying the exit status. A timeout or a closed stream marks the session [broken]: its
 * state is unknown, so the owner must drop it and open a new one.
 */
internal class RootShellProtocol(
    private val stdin: OutputStream,
    stdout: InputStream,
    private val nonce: String = java.lang.Long.toHexString(System.nanoTime()),
    private val graceMs: Long = 5_000,
) {
    private val reader = BufferedReader(InputStreamReader(stdout, Charsets.UTF_8))
    private var sequence = 0

    @Volatile var broken = false
        private set

    /** Null on timeout or a dead session. */
    @Synchronized
    fun exec(command: String, timeoutMs: Long): PrivilegedShell.Result? {
        if (broken) return null
        val marker = PrivilegedCommands.marker(nonce, ++sequence)
        val line = PrivilegedCommands.wrapped(command, timeoutMs, marker)
        val output = StringBuilder()
        val exit = AtomicReference<Int?>(null)
        val worker = Thread({
            try {
                while (true) {
                    val text = reader.readLine() ?: return@Thread
                    if (text.startsWith(marker)) {
                        text.substring(marker.length).trim().toIntOrNull()?.let { exit.set(it); return@Thread }
                    }
                    if (output.length < MAX_OUTPUT) output.append(text).append('\n')
                }
            } catch (_: IOException) {
            }
        }, "root-shell-reader").apply { isDaemon = true }
        try {
            worker.start()
            stdin.write((line + "\n").toByteArray(Charsets.UTF_8))
            stdin.flush()
            worker.join(timeoutMs + graceMs)
        } catch (_: IOException) {
            broken = true
            return null
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            broken = true
            worker.interrupt()
            return null
        }
        val code = exit.get()
        if (code == null) {
            broken = true
            worker.interrupt()
            return null
        }
        return PrivilegedShell.Result(code, output.toString().trim())
    }

    /** True when the session answers `id` with uid=0. */
    fun verifyRoot(timeoutMs: Long): Boolean {
        val result = exec("id", timeoutMs) ?: return false
        return result.exit == 0 && Regex("uid=0\\b").containsMatchIn(result.output)
    }

    private companion object {
        const val MAX_OUTPUT = 1 shl 20
    }
}
