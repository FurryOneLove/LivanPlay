package com.shilapi.xcertplay.privileged

import android.content.Context
import com.shilapi.xcertplay.adb.AdbKeys
import com.shilapi.xcertplay.adb.LocalAdb

/** What was learned about root on this head unit; survives restarts. */
interface RootState {
    /** A root session opened here before, so `su` needs no new prompt. */
    var granted: Boolean

    /** The driver refused the Magisk window; do not ask again until a button press. */
    var denied: Boolean
}

internal class PrefsRootState(context: Context) : RootState {
    private val prefs = context.applicationContext.getSharedPreferences("privileged_access", Context.MODE_PRIVATE)
    override var granted: Boolean
        get() = prefs.getBoolean("root_granted", false)
        set(value) { prefs.edit().putBoolean("root_granted", value).apply() }
    override var denied: Boolean
        get() = prefs.getBoolean("root_denied", false)
        set(value) { prefs.edit().putBoolean("root_denied", value).apply() }
}

/**
 * Picks the strongest shell available: root, then local ADB, then nothing. Background paths (auto
 * start, transport change) pass `mayPrompt = false`: they never raise the Magisk window or the
 * "Allow debugging?" dialog, and `su` is not even started unless it was granted before.
 */
class PrivilegedAccess internal constructor(
    private val state: RootState,
    private val openRoot: () -> PrivilegedShell?,
    private val openAdb: (mayPrompt: Boolean) -> PrivilegedShell?,
) {
    constructor(context: Context) : this(
        PrefsRootState(context),
        { if (RootShell.open()) RootShell else null },
        { mayPrompt ->
            val keys = AdbKeys.load(context.applicationContext)
            AdbPrivilegedShell.open(LocalAdb(keys), mayPrompt)
        },
    )

    fun acquire(mayPrompt: Boolean): PrivilegedShell? {
        val tryRoot = if (mayPrompt) true else state.granted && !state.denied
        if (tryRoot) {
            val root = openRoot()
            if (root != null) {
                state.granted = true
                state.denied = false
                return root
            }
            state.granted = false
            if (mayPrompt) state.denied = true
        }
        return openAdb(mayPrompt)
    }

    companion object {
        const val COMMAND_TIMEOUT_MS = 10_000L
    }
}
