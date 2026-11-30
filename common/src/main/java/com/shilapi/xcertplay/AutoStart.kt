package com.shilapi.xcertplay

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import com.shilapi.xcertplay.connect.AutoStartGate
import com.shilapi.xcertplay.connect.AutoStartTargets
import com.shilapi.xcertplay.connect.BluetoothLinkProbe
import com.shilapi.xcertplay.connect.IphoneWaitPolicy
import com.shilapi.xcertplay.connect.PrefsAutoStartStore
import com.shilapi.xcertplay.connect.WirelessReadiness
import com.shilapi.xcertplay.transport.IphoneUsbMatcher
import com.shilapi.xcertplay.orchestration.bondedIphoneCandidateAddresses
import com.shilapi.xcertplay.orchestration.hasBondedIphone
import com.shilapi.xcertplay.privileged.RootAvailability
import com.shilapi.xcertplay.privileged.RootStatus
import com.shilapi.xcertplay.orchestration.wirelessIphoneAddresses

/** Android-side glue of [AutoStartGate]: reads the links and records the driver's decisions. All no-ops off the head unit. */
internal object AutoStart {
    private const val TAG = "LivanPlay-Auto"

    /** Set on a host launch that the watcher or the USB trampoline made; the driver's own launches lack it. */
    const val EXTRA_AUTO_START = "com.shilapi.xcertplay.AUTO_START"

    private var sharedGate: AutoStartGate? = null
    private var sharedFor: Context? = null

    /** One gate per process: its lock only means something when every caller shares it. All state is in the store. */
    @Synchronized
    fun gate(context: Context): AutoStartGate {
        val app = context.applicationContext
        sharedGate?.let { if (sharedFor === app) return it }
        return AutoStartGate(PrefsAutoStartStore(app), SystemClock::elapsedRealtime) { bootCount(app) }
            .also { sharedGate = it; sharedFor = app }
    }

    private fun lastPhonePrefs(context: Context) =
        context.applicationContext.getSharedPreferences("diplay_auto_start_phone", Context.MODE_PRIVATE)

    /** The iPhone that last had an active CarPlay session. Survives reboots, unlike the gate state. */
    fun lastSessionPhone(context: Context): String? = lastPhonePrefs(context).getString("address", null)

    /** `Settings.Global.BOOT_COUNT`, or -1 when it cannot be read. */
    fun bootCount(context: Context): Int =
        runCatching { Settings.Global.getInt(context.contentResolver, "boot_count") }.getOrDefault(-1)

    fun usbIphone(context: Context): UsbDevice? = runCatching {
        context.getSystemService(UsbManager::class.java)?.deviceList?.values
            ?.firstOrNull { it.vendorId == IphoneUsbMatcher.APPLE_VENDOR_ID }
    }.getOrNull()

    private fun adapter(context: Context): BluetoothAdapter? =
        runCatching { context.getSystemService(BluetoothManager::class.java)?.adapter }.getOrNull()

    /**
     * The iPhones allowed to start CarPlay by itself: the chosen one, else the one of the last session, else
     * any bonded wireless iPhone candidate (CarPlay iAP2 record or "iPhone" name).
     */
    fun bluetoothTargets(context: Context): Set<String> {
        val chosen = DiPlayPreferences.phoneAddress(context)
        val last = lastSessionPhone(context)
        // Only look at the bonded list when it can matter.
        val candidates = if (chosen.isNullOrBlank() && last.isNullOrBlank()) {
            bondedIphoneCandidateAddresses(adapter(context)?.let { runCatching { it.bondedDevices }.getOrNull() }.orEmpty(), true)
        } else emptySet()
        return AutoStartTargets.select(chosen, last, candidates)
    }

    /**
     * A newly bonded iPhone candidate becomes a target: with no explicit choice it is remembered as the phone
     * of the last session, so [bluetoothTargets] returns it even when another phone was used before.
     * False when it cannot be a target (another phone is chosen explicitly).
     */
    fun adoptNewlyBonded(context: Context, address: String): Boolean {
        val chosen = DiPlayPreferences.phoneAddress(context)
        if (!chosen.isNullOrBlank()) return chosen.equals(address, ignoreCase = true)
        lastPhonePrefs(context).edit().putString("address", address.uppercase()).commit()
        return true
    }

    fun bluetoothState(context: Context): IphoneWaitPolicy.Poll =
        BluetoothLinkProbe.poll(adapter(context), bluetoothTargets(context))

    /** Same readiness the host applies before it switches to wireless by itself. */
    fun wirelessPossible(context: Context): Boolean = runCatching {
        val bonded = adapter(context)?.bondedDevices.orEmpty()
        val paired = bluetoothTargets(context).isNotEmpty() &&
            (!DiPlayPreferences.phoneAddress(context).isNullOrBlank() || hasBondedIphone(bonded, true))
        // On the head unit the car hotspot's name and password are read with root right before the start.
        val configured = (AutoConnectSettings.supported && RootStatus.current(context) == RootAvailability.AVAILABLE) || WirelessReadiness.configured(
            AirPlayPersistence.loadWirelessHotspotMode(context),
            AirPlayPersistence.loadManualHotspotSsid(context), AirPlayPersistence.loadManualHotspotPassphrase(context),
            AirPlayPersistence.loadExistingWifiSsid(context), AirPlayPersistence.loadExistingWifiPassphrase(context),
        )
        WirelessReadiness.possible(paired, configured)
    }.getOrDefault(false)

    /**
     * Disconnect, a Recents swipe or the notification button: the driver wants CarPlay off.
     * [onlyIfActive]: the swipe of a task that held no CarPlay sets no block.
     */
    fun manualStop(context: Context, source: String, onlyIfActive: Boolean = false) {
        if (!AutoConnectSettings.supported) return
        val existed = CarPlayHostPresence.busyOrJustEnded()
        val usb = usbIphone(context) != null
        // A wired host or session may be re-enumerating: the phone is then missing from the list right now.
        val wired = existed && !AirPlayPersistence.loadWirelessEnabled(context)
        val bt = when (bluetoothState(context)) {
            IphoneWaitPolicy.Poll.CONNECTED -> true
            IphoneWaitPolicy.Poll.NOT_CONNECTED -> false
            else -> null
        }
        gate(context).onManualStop(usb, bt, wired, sessionOrHostExisted = existed || !onlyIfActive)
        Log.i(TAG, "manual stop ($source): usbPresent=$usb wired=$wired btConnected=$bt existed=$existed")
    }

    /** A session turned active: remember which iPhone it was (the one connected over Bluetooth), for wireless auto-start. */
    fun sessionActive(context: Context) {
        if (!AutoConnectSettings.supported) return
        gate(context).onSessionActive()
        val app = context.applicationContext
        Thread({
            runCatching {
                val chosen = DiPlayPreferences.phoneAddress(app)
                val adapter = adapter(app)
                val bonded = adapter?.bondedDevices.orEmpty()
                val connected = wirelessIphoneAddresses(bonded, true).filter {
                    BluetoothLinkProbe.poll(adapter, setOf(it)) == IphoneWaitPolicy.Poll.CONNECTED
                }
                AutoStartTargets.sessionPhone(chosen, connected)?.let {
                    lastPhonePrefs(app).edit().putString("address", it).commit()
                }
            }
        }, "LivanPlay-AutoPhone").start()
    }

    /** A launch that waited behind the factory camera: false when it was automatic and is no longer allowed. */
    fun deferredLaunchAllowed(context: Context, intent: android.content.Intent): Boolean {
        if (!AutoConnectSettings.supported || !intent.getBooleanExtra(EXTRA_AUTO_START, false)) return true
        val mode = if (intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED) AutoStartGate.Mode.WIRED
        else AutoStartGate.Mode.WIRELESS
        return gate(context).stillAllowed(AutoConnectSettings.enabled(context), mode)
    }

    fun userStarted(context: Context) {
        if (!AutoConnectSettings.supported) return
        gate(context).onUserStarted()
    }

    fun report(context: Context): String {
        if (!AutoConnectSettings.supported) return "Auto-connect: not a supported head unit"
        val gate = gate(context)
        val state = gate.blocked()
        return "Auto-connect: enabled=${AutoConnectSettings.enabled(context)} " +
            "watchService=${CarPlayWatchService.running} hostAlive=${CarPlayHostPresence.alive} " +
            "blockedUsb=${state.blockedUsb} blockedBluetooth=${state.blockedBluetooth} " +
            "launchesInWindow=${state.launches.size} budgetExhausted=${gate.budgetExhausted()} " +
            "hotspotMode=${AirPlayPersistence.loadWirelessHotspotMode(context)}"
    }
}
