package com.shilapi.xcertplay.privileged

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log

/**
 * One-time head-unit setup that replaces the manual adb commands: a non-null installer (stock
 * CarService crashes on packages without one), the rights from [PrivilegedGrants] that wired and
 * wireless CarPlay need, the car hotspot's name and password (root only) and QDLink off.
 */
object HeadUnitSetup {
    const val QDLINK_PACKAGE = "com.neusoft.ssp.ces.c4.car.assistant"
    internal const val TAG = "LivanPlay-Setup"
    internal const val INSTALLER_PACKAGE = "com.android.shell"
    /**
     * VPN: the system dialog does not exist here. MICROPHONE/LOCATION: no runtime dialog is reachable.
     * DUMP: reads the Wi-Fi state. WRITE_SETTINGS: the reflective tether start of CarHotspotTethering.
     * OVERLAY: starts from the background. ACCESSIBILITY: confirms the system USB dialog on the first cable.
     */
    internal val WANTED_GRANTS = listOf(
        Grant.LOCATION, Grant.MICROPHONE, Grant.DUMP, Grant.VPN, Grant.WRITE_SETTINGS, Grant.OVERLAY, Grant.ACCESSIBILITY,
    )

    /**
     * Order matters: INSTALLER first, so the PACKAGE_CHANGED from disabling QDLink cannot crash CarService.
     * HOTSPOT_CREDENTIALS needs the root shell and the DUMP/location grants of GRANTS.
     */
    enum class Step { INSTALLER, GRANTS, HOTSPOT_CREDENTIALS, QDLINK }

    /**
     * The car hotspot's saved name and password, as the app's wireless path reads them. The app implements it
     * (its preferences live outside this module); without one the step does not apply.
     */
    interface Credentials {
        /** A usable name and password are saved. */
        fun saved(): Boolean

        /** Reads them from the car through the root [shell], saves them and turns wireless on. True when [saved] now. */
        fun sync(shell: PrivilegedShell): Boolean
    }

    enum class State { DONE, MISSING, NOT_APPLICABLE, FAILED }

    data class Report(val states: Map<Step, State>, val via: String?) {
        val complete: Boolean get() = Step.values().all { states[it] == State.DONE || states[it] == State.NOT_APPLICABLE }
    }

    /** Fast, no shell: current state of every step for this package. */
    fun check(context: Context, credentials: Credentials? = null): Report = runner(context, credentials).check()

    /** Runs the missing steps in order, verifying each. Blocking: call off the main thread. */
    fun run(context: Context, mayPrompt: Boolean, credentials: Credentials? = null): Report {
        val runner = runner(context, credentials)
        // The watch service and the settings screen must never run the setup at the same time (two prompts).
        val report = flight.runIfIdle { runner.run(mayPrompt) }
        if (report == null) {
            Log.i(TAG, "setup: another run is in progress")
            return runner.check()
        }
        HeadUnitSetupStore.save(context, report)
        return report
    }

    /** True while a [run] is in progress anywhere in this process. */
    val busy: Boolean get() = flight.running

    internal val flight = SingleFlight()

    /** Runs one block at a time; a caller that finds it running gets null at once instead of waiting. */
    internal class SingleFlight {
        private val active = java.util.concurrent.atomic.AtomicBoolean(false)
        val running: Boolean get() = active.get()

        fun <T> runIfIdle(block: () -> T): T? {
            if (!active.compareAndSet(false, true)) return null
            try {
                return block()
            } finally {
                active.set(false)
            }
        }
    }

    /** Exact adb commands for the steps still missing. */
    fun manualCommands(context: Context, report: Report): List<String> =
        manualCommands(context.packageName, report, PrivilegedGrants.androidCheck(context.applicationContext))

    internal fun manualCommands(packageName: String, report: Report, isGranted: (Grant) -> Boolean): List<String> {
        fun pending(step: Step) = report.states[step].let { it == State.MISSING || it == State.FAILED }
        val out = mutableListOf<String>()
        if (pending(Step.INSTALLER)) {
            out += "adb shell " + PrivilegedCommands.setInstaller(packageName, INSTALLER_PACKAGE, asShellUid = false)
        }
        if (pending(Step.GRANTS)) {
            val grants = PrivilegedGrants(packageName, { null }, isGranted)
            val need = grants.missing(WANTED_GRANTS).ifEmpty { WANTED_GRANTS.toSet() }
            // The hotspot name and password cannot be read from adb: no command here, the UI says wireless needs root.
            for (grant in WANTED_GRANTS.filter { it in need }) out += grants.commands(grant).map { "adb shell $it" }
        }
        if (pending(Step.QDLINK)) out += "adb shell " + PrivilegedCommands.disableUserPackage(QDLINK_PACKAGE)
        return out
    }

    private fun runner(context: Context, credentials: Credentials?): Runner {
        val app = context.applicationContext
        val pm = app.packageManager
        val pkg = app.packageName
        val access = PrivilegedAccess(app)
        return Runner(
            pkg,
            object : Probe {
                override fun installer(): String? =
                    runCatching { pm.getInstallerPackageName(pkg) }.getOrNull()

                override fun qdlinkSetting(): Int? = try {
                    pm.getApplicationEnabledSetting(QDLINK_PACKAGE)
                } catch (_: IllegalArgumentException) {
                    null
                }
            },
            PrivilegedGrants.androidCheck(app),
            access::acquireRoot,
            access::acquireAdb,
            RootShell::suExists,
            { Log.i(TAG, it) },
            credentials,
        )
    }

    internal interface Probe {
        fun installer(): String?

        /** The enabled setting of QDLink, or null when the package is not installed. */
        fun qdlinkSetting(): Int?
    }

    internal class Runner(
        private val pkg: String,
        private val probe: Probe,
        private val isGranted: (Grant) -> Boolean,
        private val openRoot: (mayPrompt: Boolean) -> PrivilegedShell?,
        private val openAdb: (mayPrompt: Boolean) -> PrivilegedShell?,
        private val suExists: () -> Boolean,
        private val log: (String) -> Unit,
        private val credentials: Credentials? = null,
    ) {
        private fun via(kind: PrivilegedShell.Kind) = if (kind == PrivilegedShell.Kind.ROOT) "root" else "adb"

        private fun qdlinkDisabled(setting: Int?) =
            setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                setting == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER

        fun check(): Report = Report(
            mapOf(
                Step.INSTALLER to if (probe.installer() != null) State.DONE else State.MISSING,
                Step.GRANTS to if (WANTED_GRANTS.all(isGranted)) State.DONE else State.MISSING,
                Step.HOTSPOT_CREDENTIALS to when {
                    credentials == null -> State.NOT_APPLICABLE
                    credentials.saved() -> State.DONE
                    else -> State.MISSING
                },
                Step.QDLINK to probe.qdlinkSetting().let {
                    when {
                        it == null -> State.NOT_APPLICABLE
                        qdlinkDisabled(it) -> State.DONE
                        else -> State.MISSING
                    }
                },
            ),
            null,
        )

        fun run(mayPrompt: Boolean): Report {
            val before = check()
            if (before.complete) {
                log("setup: already complete")
                return before
            }
            val root = openRoot(mayPrompt)
            // A device with su where root was refused gets no adb prompt in the same run: one question at a time.
            val shell = root ?: if (mayPrompt && suExists()) null else openAdb(mayPrompt)
            if (shell == null) {
                log("setup: no privileged shell (mayPrompt=$mayPrompt); missing ${before.states.filterValues { it == State.MISSING }.keys}")
                return before
            }
            val states = before.states.toMutableMap()
            var via = via(shell.kind)
            // Callees may close what they are given; the run closes the shell itself at the end.
            val keepOpen = object : PrivilegedShell by shell {
                override fun close() = Unit
            }
            try {
                if (states.getValue(Step.INSTALLER) != State.DONE) {
                    var done = runInstaller(shell, shell.kind == PrivilegedShell.Kind.ROOT)
                    if (!done && shell.kind == PrivilegedShell.Kind.ROOT && mayPrompt) {
                        // No second connection (and prompt) while the driver is being asked.
                        log("INSTALLER: root did not stick; no adb fallback while prompting")
                    } else if (!done && shell.kind == PrivilegedShell.Kind.ROOT) {
                        // Silent run: an adb connection that is already authorised may still work.
                        val adb = openAdb(false)
                        if (adb != null) {
                            try {
                                done = runInstaller(adb, false)
                                if (done) via = "adb"
                            } finally {
                                adb.close()
                            }
                        } else {
                            log("INSTALLER: root did not stick, no adb fallback available")
                        }
                    }
                    states[Step.INSTALLER] = if (done) State.DONE else State.FAILED
                }
                if (states.getValue(Step.GRANTS) != State.DONE) {
                    val outcome = PrivilegedGrants(pkg, { keepOpen }, isGranted).ensure(WANTED_GRANTS, mayPrompt)
                    states[Step.GRANTS] = if (outcome.complete) State.DONE else State.FAILED
                    log("GRANTS: ${if (outcome.complete) "DONE" else "FAILED, missing ${outcome.missing}"} via ${via(shell.kind)}")
                }
                val credentialState = states.getValue(Step.HOTSPOT_CREDENTIALS)
                val credentials = credentials
                if (credentials != null && credentialState != State.DONE && credentialState != State.NOT_APPLICABLE) {
                    if (shell.kind == PrivilegedShell.Kind.ROOT) {
                        val ok = runCatching { credentials.sync(keepOpen) }.getOrDefault(false) && credentials.saved()
                        states[Step.HOTSPOT_CREDENTIALS] = if (ok) State.DONE else State.FAILED
                        log("HOTSPOT_CREDENTIALS: ${states[Step.HOTSPOT_CREDENTIALS]} via root")
                    } else {
                        // Only root can read the password; adb leaves the step open and wireless unconfigured.
                        log("HOTSPOT_CREDENTIALS: needs root, shell is adb")
                    }
                }
                if (states.getValue(Step.QDLINK) != State.DONE && states.getValue(Step.QDLINK) != State.NOT_APPLICABLE) {
                    val result = shell.run(PrivilegedCommands.disableUserPackage(QDLINK_PACKAGE), PrivilegedAccess.COMMAND_TIMEOUT_MS)
                    val ok = qdlinkDisabled(probe.qdlinkSetting())
                    states[Step.QDLINK] = if (ok) State.DONE else State.FAILED
                    log("QDLINK: exit ${result.exit} -> ${states[Step.QDLINK]} via ${via(shell.kind)}")
                }
            } finally {
                shell.close()
            }
            return Report(states, via)
        }

        private fun runInstaller(shell: PrivilegedShell, asShellUid: Boolean): Boolean {
            val command = PrivilegedCommands.setInstaller(pkg, INSTALLER_PACKAGE, asShellUid)
            val result = shell.run(command, PrivilegedAccess.COMMAND_TIMEOUT_MS)
            // "Success" is printed even when nothing changed, so only the package manager's own answer counts.
            val ok = probe.installer() != null
            log("INSTALLER: ${via(shell.kind)}${if (asShellUid) " (uid 2000)" else ""} exit ${result.exit} -> ${if (ok) "DONE" else "FAILED"}")
            return ok
        }
    }
}

/** Persists the last setup result and the version for which the driver was last asked. */
object HeadUnitSetupStore {
    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences("livanplay_setup", Context.MODE_PRIVATE)

    internal fun save(context: Context, report: HeadUnitSetup.Report) {
        prefs(context).edit().putString("report", encode(report)).apply()
    }

    fun lastReport(context: Context): HeadUnitSetup.Report? = decode(prefs(context).getString("report", null))

    fun promptedVersion(context: Context): Long = prefs(context).getLong("prompted_version", 0L)

    fun markPrompted(context: Context, versionCode: Long) {
        prefs(context).edit().putLong("prompted_version", versionCode).apply()
    }

    internal fun encode(report: HeadUnitSetup.Report): String =
        report.states.entries.joinToString(",") { "${it.key.name}=${it.value.name}" } + ";" + (report.via ?: "")

    internal fun decode(raw: String?): HeadUnitSetup.Report? {
        if (raw == null) return null
        val (statesPart, via) = raw.split(";", limit = 2).let { it[0] to it.getOrElse(1) { "" } }
        val states = statesPart.split(",").mapNotNull { pair ->
            val (k, v) = pair.split("=", limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
            val step = HeadUnitSetup.Step.values().firstOrNull { it.name == k } ?: return@mapNotNull null
            val state = HeadUnitSetup.State.values().firstOrNull { it.name == v } ?: return@mapNotNull null
            step to state
        }.toMap()
        if (states.size != HeadUnitSetup.Step.values().size) return null
        return HeadUnitSetup.Report(states, via.ifEmpty { null })
    }
}
