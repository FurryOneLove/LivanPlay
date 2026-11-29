package com.shilapi.xcertplay.privileged

/** Where the synced hotspot data lives; the app backs it with its preferences. */
interface HotspotCredentialStore {
    var ssid: String
    var passphrase: String

    /** [HotspotConfig.band] of the saved network: 0, 1 or -1. */
    var band: Int
    var channel: Int
    var secured: Boolean

    /** "Do not change the band": the driver keeps their 2.4 GHz hotspot as it is. */
    val keepBand: Boolean

    /** JSON of the configuration that [HotspotCredentialSync] replaced, for "Restore the previous hotspot settings". */
    var previousConfigJson: String?
}

/**
 * Reads the head unit's hotspot (SSID, password, band) and keeps the app's saved copy current.
 * Only root can read the password, so without root the saved copy is used and merely checked
 * against the running SoftAP. The one change it can make, only when [allowBandMove] (off by default:
 * there is no driver-facing "do not change the band" / "restore" control yet): a 2.4 GHz hotspot that
 * is switched off is moved to 5 GHz, and the old configuration is kept. A running hotspot is never
 * touched, so it never has to be restarted.
 */
class HotspotCredentialSync(
    private val store: HotspotCredentialStore,
    private val root: (mayPrompt: Boolean) -> PrivilegedShell?,
    private val helper: HelperClient,
    private val softApDump: () -> SoftApDump?,
    private val apEnabled: () -> Boolean?,
    private val log: (String) -> Unit = {},
    private val allowBandMove: Boolean = BAND_MOVE_ENABLED,
) {
    enum class Source { ROOT, SAVED }

    data class Outcome(
        val source: Source,
        /** The saved SSID/password changed. */
        val credentialsUpdated: Boolean = false,
        /** The hotspot configuration was switched from 2.4 to 5 GHz. */
        val movedTo5Ghz: Boolean = false,
        /** The running SoftAP names another SSID than the saved copy (only checked without root). */
        val ssidMismatch: Boolean = false,
    )

    fun sync(mayPrompt: Boolean = false): Outcome {
        val shell = root(mayPrompt)
        if (shell == null || shell.kind != PrivilegedShell.Kind.ROOT) {
            shell?.close()
            return fromSaved()
        }
        try {
            val answer = helper.call(shell, "wifi-ap-get")
            val config = answer?.takeIf { it.ok }?.config()
            if (config == null) {
                log("hotspot sync: root helper gave no configuration (${answer?.error ?: "no answer"})")
                return fromSaved()
            }
            val updated = save(config)
            log("hotspot sync: read ssid=${config.ssid} band=${config.band} channel=${config.channel} " +
                "secured=${config.secured} source=${config.source}")
            if (!allowBandMove || !config.on24Ghz || store.keepBand) return Outcome(Source.ROOT, credentialsUpdated = updated)
            if (apEnabled() != false) {
                log("hotspot sync: 2.4 GHz hotspot is on or its state is unknown; band left alone")
                return Outcome(Source.ROOT, credentialsUpdated = updated)
            }
            val moved = helper.call(shell, "wifi-ap-set-band5")
            if (moved?.ok != true) {
                log("hotspot sync: moving to 5 GHz failed (${moved?.error ?: "no answer"})")
                return Outcome(Source.ROOT, credentialsUpdated = updated)
            }
            moved.previousJson()?.let { store.previousConfigJson = it }
            store.band = HotspotConfig.BAND_5
            store.channel = 0
            log("hotspot sync: moved the hotspot to 5 GHz (was band=${config.band} channel=${config.channel})")
            return Outcome(Source.ROOT, credentialsUpdated = updated, movedTo5Ghz = true)
        } finally {
            shell.close()
        }
    }

    /** Puts back the configuration saved before [sync] moved the band. True when done or nothing to restore. */
    fun restorePrevious(mayPrompt: Boolean = true): Boolean {
        val previous = store.previousConfigJson ?: return true
        val config = HotspotConfig.fromJson(previous) ?: run { store.previousConfigJson = null; return true }
        val shell = root(mayPrompt)?.takeIf { it.kind == PrivilegedShell.Kind.ROOT } ?: return false
        try {
            if (helper.call(shell, "wifi-ap-restore", previous)?.ok != true) return false
        } finally {
            shell.close()
        }
        store.previousConfigJson = null
        save(config)
        return true
    }

    companion object {
        /** Moving a 2.4 GHz hotspot to 5 GHz stays off until the settings screen can undo it. */
        const val BAND_MOVE_ENABLED = false
    }

    private fun fromSaved(): Outcome {
        val saved = store.ssid
        val running = softApDump()?.ssid
        val mismatch = saved.isNotEmpty() && running != null && running != saved
        if (mismatch) log("hotspot sync: running SSID differs from the saved one; no root to read the new password")
        return Outcome(Source.SAVED, ssidMismatch = mismatch)
    }

    private fun save(config: HotspotConfig): Boolean {
        val before = listOf(store.ssid, store.passphrase, store.band, store.channel, store.secured)
        store.ssid = config.ssid
        config.passphrase?.let { store.passphrase = it }
        config.band?.let { store.band = it }
        store.channel = config.channel
        store.secured = config.secured
        return before != listOf(store.ssid, store.passphrase, store.band, store.channel, store.secured)
    }
}
