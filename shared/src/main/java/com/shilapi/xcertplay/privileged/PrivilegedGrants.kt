package com.shilapi.xcertplay.privileged

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.net.VpnService
import android.provider.Settings

/** Rights that the head unit's firmware has no dialog for (or hides behind a dialog the driver cannot reach). */
enum class Grant { LOCATION, MICROPHONE, DUMP, VPN, WRITE_SETTINGS, OVERLAY, ACCESSIBILITY }

/** The accessibility service that confirms the system's USB dialog (see the app's UsbAutoConfirmService). */
internal const val USB_CONFIRM_SERVICE = "com.shilapi.xcertplay.UsbAutoConfirmService"

/**
 * Grants missing rights through [PrivilegedAccess] and verifies each one afterwards.
 * [isGranted] is the app's own view (checkSelfPermission, canWrite, VpnService.prepare == null),
 * so a command that "succeeds" without effect still counts as failed.
 */
class PrivilegedGrants internal constructor(
    private val packageName: String,
    private val access: (mayPrompt: Boolean) -> PrivilegedShell?,
    private val isGranted: (Grant) -> Boolean,
) {
    constructor(context: Context) : this(
        context.packageName,
        PrivilegedAccess(context)::acquire,
        androidCheck(context.applicationContext),
    )

    data class Outcome(
        val granted: Set<Grant>,
        val missing: Set<Grant>,
        /** Null when nothing had to be run or no shell was available. */
        val via: PrivilegedShell.Kind?,
    ) {
        val complete: Boolean get() = missing.isEmpty()
    }

    fun missing(wanted: Collection<Grant>): Set<Grant> = wanted.filterTo(linkedSetOf()) { !isGranted(it) }

    fun ensure(wanted: Collection<Grant>, mayPrompt: Boolean): Outcome {
        val need = missing(wanted)
        val already = wanted.toSet() - need
        if (need.isEmpty()) return Outcome(already, emptySet(), null)
        val shell = access(mayPrompt) ?: return Outcome(already, need, null)
        try {
            for (grant in need) {
                for (command in commands(grant)) shell.run(command, PrivilegedAccess.COMMAND_TIMEOUT_MS)
            }
        } finally {
            shell.close()
        }
        val stillMissing = missing(need)
        return Outcome(already + (need - stillMissing), stillMissing, shell.kind)
    }

    internal fun commands(grant: Grant): List<String> = when (grant) {
        Grant.LOCATION -> listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
            .map { PrivilegedCommands.grantPermission(packageName, it) }
        Grant.MICROPHONE -> listOf(PrivilegedCommands.grantPermission(packageName, Manifest.permission.RECORD_AUDIO))
        Grant.DUMP -> listOf(PrivilegedCommands.grantPermission(packageName, "android.permission.DUMP"))
        Grant.VPN -> listOf(PrivilegedCommands.appOpsAllow(packageName, "ACTIVATE_VPN"))
        Grant.WRITE_SETTINGS -> listOf(PrivilegedCommands.appOpsAllow(packageName, "WRITE_SETTINGS"))
        Grant.OVERLAY -> listOf(PrivilegedCommands.appOpsAllow(packageName, "SYSTEM_ALERT_WINDOW"))
        Grant.ACCESSIBILITY -> listOf(PrivilegedCommands.enableAccessibilityService(packageName, USB_CONFIRM_SERVICE))
    }

    companion object {
        private fun accessibilityServiceOn(context: Context): Boolean = runCatching {
            val resolver = context.contentResolver
            if (Settings.Secure.getInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) != 1) return@runCatching false
            val component = android.content.ComponentName(context.packageName, USB_CONFIRM_SERVICE)
            val wanted = setOf(component.flattenToString(), component.flattenToShortString())
            Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES).orEmpty()
                .split(':').any { entry -> wanted.any { it.equals(entry, ignoreCase = true) } }
        }.getOrDefault(false)

        fun androidCheck(context: Context): (Grant) -> Boolean = { grant ->
            fun has(permission: String) =
                context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
            when (grant) {
                Grant.LOCATION -> has(Manifest.permission.ACCESS_FINE_LOCATION) &&
                    has(Manifest.permission.ACCESS_COARSE_LOCATION)
                Grant.MICROPHONE -> has(Manifest.permission.RECORD_AUDIO)
                Grant.DUMP -> has("android.permission.DUMP")
                Grant.VPN -> runCatching { VpnService.prepare(context) == null }.getOrDefault(false)
                Grant.WRITE_SETTINGS -> Settings.System.canWrite(context)
                Grant.OVERLAY -> Settings.canDrawOverlays(context)
                Grant.ACCESSIBILITY -> accessibilityServiceOn(context)
            }
        }
    }
}
