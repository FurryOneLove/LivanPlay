package com.shilapi.xcertplay

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.content.IntentCompat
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

    private val lastPhoneLock = Any()

    private fun lastPhonePrefs(context: Context) =
        context.applicationContext.getSharedPreferences("diplay_auto_start_phone", Context.MODE_PRIVATE)

    /** The iPhone that last had an active CarPlay session. Survives reboots, unlike the gate state. */
    fun lastSessionPhone(context: Context): String? = synchronized(lastPhoneLock) {
        lastPhonePrefs(context).getString("address", null)
    }

    /** Clears the remembered last-session phone (optionally only when it still matches [expectedAddress]). */
    fun clearLastSessionPhone(context: Context, expectedAddress: String? = null): Boolean = synchronized(lastPhoneLock) {
        val current = lastPhonePrefs(context).getString("address", null) ?: return false
        if (expectedAddress != null && !current.equals(expectedAddress, ignoreCase = true)) return false
        lastPhonePrefs(context).edit().remove("address").commit()
        return true
    }

    /** Removes a confirmed unbonded phone from last-session memory without touching an explicit user choice. */
    fun onDeviceUnbonded(context: Context, address: String): Boolean {
        if (!clearLastSessionPhone(context, address)) return false
        Log.i(TAG, "cleared unbonded last-session iPhone $address")
        return true
    }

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
     * Reads bonded devices safely. [authoritative] is true when the list can reliably prove a device
     * was unbonded (adapter enabled, or a non-empty list was returned); an empty list while Bluetooth
     * is off or an adapter/security failure is never treated as unbonding.
     */
    private fun readBondedDevices(context: Context): Pair<Set<android.bluetooth.BluetoothDevice>?, Boolean> {
        val bt = adapter(context) ?: return null to false
        val enabled = runCatching { bt.isEnabled }.getOrDefault(false)
        val bonded = runCatching { bt.bondedDevices }.getOrNull() ?: return null to false
        return bonded to (enabled || bonded.isNotEmpty())
    }

    /**
     * The iPhones allowed to start CarPlay by itself: the chosen one, else the one of the last session (while
     * still bonded), else any bonded wireless iPhone candidate (CarPlay iAP2 record or "iPhone" name).
     */
    fun bluetoothTargets(context: Context): Set<String> {
        val chosen = DiPlayPreferences.phoneAddress(context)
        if (!chosen.isNullOrBlank()) return AutoStartTargets.select(chosen, null)
        val last = lastSessionPhone(context)
        val (bonded, authoritative) = readBondedDevices(context)
        val bondedAddresses = if (authoritative && bonded != null) {
            runCatching { bonded.mapNotNull { it.address?.uppercase() }.toHashSet() }.getOrNull()
        } else {
            null
        }
        if (!last.isNullOrBlank() && bondedAddresses != null && last.uppercase() !in bondedAddresses) {
            Log.i(TAG, "last session iPhone $last is no longer bonded; falling back to bonded candidates")
            if (bondedAddresses.isNotEmpty()) clearLastSessionPhone(context, last)
        }
        val candidates = if (bonded != null) {
            bondedIphoneCandidateAddresses(bonded, true)
        } else {
            emptySet()
        }
        return AutoStartTargets.select(chosen, last, candidates, bondedAddresses)
    }

    /**
     * A newly bonded iPhone candidate becomes a target: with no explicit choice it is remembered as the phone
     * of the last session, so [bluetoothTargets] returns it even when another phone was used before.
     * False when it cannot be a target (another phone is chosen explicitly).
     */
    fun adoptNewlyBonded(context: Context, address: String): Boolean {
        val chosen = DiPlayPreferences.phoneAddress(context)
        if (!chosen.isNullOrBlank()) return chosen.equals(address, ignoreCase = true)
        synchronized(lastPhoneLock) {
            lastPhonePrefs(context).edit().putString("address", address.uppercase()).commit()
        }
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
                    synchronized(lastPhoneLock) {
                        lastPhonePrefs(app).edit().putString("address", it).commit()
                    }
                }
            }
        }, "LivanPlay-AutoPhone").start()
    }

    /** Recheck a camera-delayed launch without charging a second attempt to the gate. */
    fun deferredLaunchAllowed(context: Context, intent: android.content.Intent, originalTargets: Set<String>): Boolean {
        if (!AutoConnectSettings.supported || !intent.getBooleanExtra(EXTRA_AUTO_START, false)) return true
        val wired = intent.action == UsbManager.ACTION_USB_DEVICE_ATTACHED
        val mode = if (wired) AutoStartGate.Mode.WIRED else AutoStartGate.Mode.WIRELESS
        if (!gate(context).stillAllowed(AutoConnectSettings.enabled(context), mode)) return false
        if (CarPlayHostPresence.busy()) return false
        val usb = usbIphone(context)
        if (wired) {
            val original = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            return original != null && usb != null && original.deviceName == usb.deviceName
        }
        if (usb != null || !wirelessPossible(context)) return false
        val eligible = originalTargets.intersect(bluetoothTargets(context))
        return eligible.isNotEmpty() && BluetoothLinkProbe.poll(adapter(context), eligible) == IphoneWaitPolicy.Poll.CONNECTED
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
