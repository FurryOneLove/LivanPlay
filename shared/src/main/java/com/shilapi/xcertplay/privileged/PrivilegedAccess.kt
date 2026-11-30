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

    /**
     * Magisk has a permanent "allow" policy for this app (policy 2, until 0), read from its own
     * database. Only then may a background path start a new `su` after the process restarted.
     */
    var grantedForever: Boolean
}

internal class PrefsRootState(context: Context) : RootState {
    private val prefs = context.applicationContext.getSharedPreferences("privileged_access", Context.MODE_PRIVATE)
    override var granted: Boolean
        get() = prefs.getBoolean("root_granted", false)
        set(value) { prefs.edit().putBoolean("root_granted", value).apply() }
    override var denied: Boolean
        get() = prefs.getBoolean("root_denied", false)
        set(value) { prefs.edit().putBoolean("root_denied", value).apply() }
    override var grantedForever: Boolean
        get() = prefs.getBoolean("root_granted_forever", false)
        set(value) { prefs.edit().putBoolean("root_granted_forever", value).apply() }
}

/** What the app knows about root on this head unit without asking for it. */
enum class RootAvailability {
    /** A root session opened before and nothing refused it since. */
    AVAILABLE,

    /** `su` exists but the request was refused (Magisk policy "deny", also after the 10 s prompt timeout). */
    REFUSED,

    /** No `su` binary at all. */
    MISSING,

    /** `su` exists and root was not tried yet, or the last answer is stale. */
    UNKNOWN,
}

object RootStatus {
    fun classify(suExists: Boolean, granted: Boolean, denied: Boolean): RootAvailability = when {
        !suExists -> RootAvailability.MISSING
        denied -> RootAvailability.REFUSED
        granted -> RootAvailability.AVAILABLE
        else -> RootAvailability.UNKNOWN
    }

    @androidx.annotation.VisibleForTesting
    @Volatile
    var override: RootAvailability? = null

    /** Cheap: two preference reads and a file check. */
    fun current(context: Context): RootAvailability {
        override?.let { return it }
        val state = PrefsRootState(context)
        return classify(RootShell.suExists(), state.granted, state.denied)
    }

    /** The package of the Magisk manager, whose launch intent leads to the superuser list. */
    const val MAGISK_PACKAGE = "com.topjohnwu.magisk"
}

/** The row of Magisk's `policies` table for this app. */
internal object MagiskPolicy {
    /** [uid] is the app's uid; `magisk --sqlite` prints a row as `policy=2|until=0`. */
    fun query(uid: Int): String = "magisk --sqlite \"SELECT policy,until FROM policies WHERE uid=${uid % 100_000}\""

    /** True for a policy that allows root for good: policy 2 and no expiry. Anything unreadable is false. */
    fun isForever(output: String): Boolean {
        val policy = Regex("policy=(-?\\d+)").find(output)?.groupValues?.get(1)?.toIntOrNull() ?: return false
        val until = Regex("until=(-?\\d+)").find(output)?.groupValues?.get(1)?.toLongOrNull() ?: return false
        return policy == 2 && until == 0L
    }
}

/**
 * Picks the strongest shell available: root, then local ADB, then nothing. Background paths (auto
 * start, transport change) pass `mayPrompt = false`: they never raise the Magisk window or the
 * "Allow debugging?" dialog. They use root only from a session that is already open, or start a new
 * `su` when Magisk's own database says the app is allowed for good ([RootState.grantedForever]),
 * which is read once, in the session the driver just approved.
 */
class PrivilegedAccess internal constructor(
    private val state: RootState,
    private val openRoot: () -> PrivilegedShell?,
    private val openAdb: (mayPrompt: Boolean) -> PrivilegedShell?,
    private val rootIsOpen: () -> Boolean = { false },
    private val appUid: Int = 0,
) {
    constructor(context: Context) : this(
        PrefsRootState(context),
        { if (RootShell.open()) RootShell else null },
        { mayPrompt ->
            val keys = AdbKeys.load(context.applicationContext)
            AdbPrivilegedShell.open(LocalAdb(keys), mayPrompt)
        },
        RootShell::isOpen,
        context.applicationInfo.uid,
    )

    fun acquire(mayPrompt: Boolean): PrivilegedShell? = acquireRoot(mayPrompt) ?: openAdb(mayPrompt)

    /** ADB only: the fallback when root cannot do something. Same prompt rules as [acquire]. */
    fun acquireAdb(mayPrompt: Boolean): PrivilegedShell? = openAdb(mayPrompt)

    /** Root only: for work that ADB cannot do (reading the hotspot password). Same prompt rules as [acquire]. */
    fun acquireRoot(mayPrompt: Boolean): PrivilegedShell? {
        if (rootIsOpen()) openRoot()?.let { return remember(it) }
        if (mayPrompt) {
            val root = openRoot()
            if (root == null) {
                state.granted = false
                state.grantedForever = false
                state.denied = true
                return null
            }
            remember(root)
            state.grantedForever = readsAsForever(root)
            return root
        }
        if (!state.grantedForever || state.denied) return null
        val root = openRoot()
        if (root == null) {
            state.granted = false
            state.grantedForever = false
        }
        return root
    }

    private fun remember(root: PrivilegedShell): PrivilegedShell {
        state.granted = true
        state.denied = false
        return root
    }

    /** Asks Magisk in the open session; without Magisk (or on any error) the answer is no. */
    private fun readsAsForever(root: PrivilegedShell): Boolean =
        runCatching { MagiskPolicy.isForever(root.run(MagiskPolicy.query(appUid), COMMAND_TIMEOUT_MS).output) }
            .getOrDefault(false)

    companion object {
        const val COMMAND_TIMEOUT_MS = 10_000L
    }
}
