package com.shilapi.xcertplay.privileged

import com.shilapi.xcertplay.adb.LocalAdb

/** [PrivilegedShell] over the head unit's own network ADB, with the exit status carried by a marker. */
class AdbPrivilegedShell(private val adb: LocalAdb) : PrivilegedShell {
    override val kind get() = PrivilegedShell.Kind.ADB

    override fun run(command: String, timeoutMs: Long): PrivilegedShell.Result {
        val marker = PrivilegedCommands.marker(java.lang.Long.toHexString(System.nanoTime()), 1)
        val raw = adb.shell(
            PrivilegedCommands.wrapped(command, timeoutMs, marker),
            (timeoutMs + 2_000).coerceIn(1, ADB_MAX_READ_MS).toInt(),
        ) ?: return PrivilegedShell.Result(-1, "")
        return PrivilegedCommands.parse(raw, marker) ?: PrivilegedShell.Result(-1, raw)
    }

    override fun close() = adb.close()

    companion object {
        private const val ADB_MAX_READ_MS = 30_000L

        /** With [mayAsk] the "Allow debugging?" dialog may appear; without it only a trusted key connects. */
        fun open(adb: LocalAdb, mayAsk: Boolean): AdbPrivilegedShell? {
            if (adb.connect(mayAsk) == LocalAdb.Access.READY) return AdbPrivilegedShell(adb)
            adb.close()
            return null
        }
    }
}
