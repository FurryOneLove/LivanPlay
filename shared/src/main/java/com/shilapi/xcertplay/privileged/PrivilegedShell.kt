package com.shilapi.xcertplay.privileged

/** A shell with more rights than the app: a root `su` session or the head unit's local ADB. */
interface PrivilegedShell {
    enum class Kind { ROOT, ADB }

    /** [exit] is the command's exit status; -1 means the link failed. */
    data class Result(val exit: Int, val output: String) {
        val ok: Boolean get() = exit == 0
    }

    val kind: Kind

    /** Runs [command] and waits at most [timeoutMs]. Never throws. */
    fun run(command: String, timeoutMs: Long): Result

    /** Gives the shell back. The root session is shared by the process and stays open until it idles. */
    fun close()
}
