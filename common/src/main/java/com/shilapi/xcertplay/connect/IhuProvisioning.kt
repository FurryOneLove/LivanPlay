package com.shilapi.xcertplay.connect

import android.content.Context
import android.util.Log
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.network.CarHotspotStatus
import com.shilapi.xcertplay.orchestration.ManualHotspotValidation
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.privileged.HeadUnitSetup
import com.shilapi.xcertplay.privileged.HelperClient
import com.shilapi.xcertplay.privileged.HotspotCredentialStore
import com.shilapi.xcertplay.privileged.HotspotCredentialSync
import com.shilapi.xcertplay.privileged.PrivilegedShell
import com.shilapi.xcertplay.privileged.RootAvailability
import com.shilapi.xcertplay.privileged.WifiDumpReader

/**
 * The HOTSPOT_CREDENTIALS step of the head-unit setup: reads the car hotspot's name and password with root,
 * saves them where the wireless path reads them (the `manual_hotspot_*` preferences) and turns wireless on
 * with the built-in car hotspot. The driver never types or sees them.
 */
internal class IhuHotspotCredentials(
    context: Context,
    private val store: HotspotCredentialStore = PrefsHotspotCredentialStore(context),
    private val read: (PrivilegedShell) -> HotspotCredentialSync.Outcome = { shell ->
        val app = context.applicationContext
        HotspotCredentialSync(
            store = store,
            root = { shell },
            helper = HelperClient(app.applicationInfo.sourceDir, app.filesDir),
            softApDump = { WifiDumpReader.softAp() },
            apEnabled = { CarHotspotStatus.isEnabled(app) },
            log = { Log.i("LivanPlay-Setup", it) },
        ).sync(mayPrompt = false)
    },
) : HeadUnitSetup.Credentials {
    private val app = context.applicationContext

    override fun saved(): Boolean = ManualHotspotValidation.error(store.ssid, store.passphrase) == null

    override fun sync(shell: PrivilegedShell): Boolean {
        val outcome = read(shell)
        if (outcome.source != HotspotCredentialSync.Source.ROOT || !saved()) return false
        // Wireless on the built-in hotspot is the only wireless route on the head unit.
        AirPlayPersistence.saveWirelessEnabled(app, true)
        AirPlayPersistence.saveWirelessHotspotMode(app, WirelessHotspotMode.MANUAL)
        return true
    }
}

/** The head-unit setup with the app's own credential step attached. */
internal object IhuSetup {
    fun check(context: Context): HeadUnitSetup.Report =
        HeadUnitSetup.check(context, IhuHotspotCredentials(context))

    fun run(context: Context, mayPrompt: Boolean): HeadUnitSetup.Report =
        HeadUnitSetup.run(context, mayPrompt, IhuHotspotCredentials(context))
}

/** What the head unit's home screen shows, as pure decisions. */
internal object IhuHomePolicy {
    enum class Status { WAITING_FOR_IPHONE, CONNECTING, CONNECTED }

    fun status(sessionActive: Boolean, sessionRunning: Boolean): Status = when {
        sessionActive -> Status.CONNECTED
        sessionRunning -> Status.CONNECTING
        else -> Status.WAITING_FOR_IPHONE
    }

    /** The one card that asks the driver for something. Never more than one. */
    enum class RootCard { NONE, ALLOW_IN_MAGISK, ALLOW_IN_ROOT_MANAGER, NO_ROOT }

    /**
     * [setupComplete] hides every card. Refused root: Magisk (with a button to its list) or another manager
     * (text only). No `su` at all: the manual adb commands and the note that wireless needs root.
     * Root not tried yet, or granted: nothing to ask.
     */
    fun rootCard(setupComplete: Boolean, root: RootAvailability, magiskInstalled: Boolean, dismissed: Boolean): RootCard = when {
        setupComplete -> RootCard.NONE
        root == RootAvailability.REFUSED -> if (magiskInstalled) RootCard.ALLOW_IN_MAGISK else RootCard.ALLOW_IN_ROOT_MANAGER
        root == RootAvailability.MISSING -> if (dismissed) RootCard.NONE else RootCard.NO_ROOT
        else -> RootCard.NONE
    }
}
