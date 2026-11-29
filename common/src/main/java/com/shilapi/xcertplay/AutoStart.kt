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
import com.shilapi.xcertplay.connect.BluetoothLinkProbe
import com.shilapi.xcertplay.connect.IphoneWaitPolicy
import com.shilapi.xcertplay.connect.PrefsAutoStartStore
import com.shilapi.xcertplay.connect.WirelessReadiness
import com.shilapi.xcertplay.transport.IphoneUsbMatcher
import com.shilapi.xcertplay.orchestration.hasBondedIphone
import com.shilapi.xcertplay.orchestration.wirelessIphoneAddresses

/** Android-side glue of [AutoStartGate]: reads the links and records the driver's decisions. All no-ops off the head unit. */
internal object AutoStart {
    private const val TAG = "LivanPlay-Auto"

    /** Set on a host launch that the watcher or the USB trampoline made; the driver's own launches lack it. */
    const val EXTRA_AUTO_START = "com.shilapi.xcertplay.AUTO_START"

    fun gate(context: Context): AutoStartGate {
        val app = context.applicationContext
        return AutoStartGate(PrefsAutoStartStore(app), SystemClock::elapsedRealtime) { bootCount(app) }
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

    /** The iPhone the controller will target: the chosen one, else the bonded wireless candidates. */
    fun bluetoothTargets(context: Context): Set<String> {
        DiPlayPreferences.phoneAddress(context)?.takeIf { it.isNotBlank() }?.let { return setOf(it.uppercase()) }
        val bonded = runCatching { adapter(context)?.bondedDevices }.getOrNull().orEmpty()
        return wirelessIphoneAddresses(bonded, true)
    }

    fun bluetoothState(context: Context): IphoneWaitPolicy.Poll =
        BluetoothLinkProbe.poll(adapter(context), bluetoothTargets(context))

    /** Same readiness the host applies before it switches to wireless by itself. */
    fun wirelessPossible(context: Context): Boolean = runCatching {
        val bonded = adapter(context)?.bondedDevices.orEmpty()
        val paired = !DiPlayPreferences.phoneAddress(context).isNullOrBlank() || hasBondedIphone(bonded, true)
        val configured = WirelessReadiness.configured(
            AirPlayPersistence.loadWirelessHotspotMode(context),
            AirPlayPersistence.loadManualHotspotSsid(context), AirPlayPersistence.loadManualHotspotPassphrase(context),
            AirPlayPersistence.loadExistingWifiSsid(context), AirPlayPersistence.loadExistingWifiPassphrase(context),
        )
        WirelessReadiness.possible(paired, configured)
    }.getOrDefault(false)

    /** Disconnect, a Recents swipe or the notification button: the driver wants CarPlay off. */
    fun manualStop(context: Context, source: String) {
        if (!AutoConnectSettings.supported) return
        val usb = usbIphone(context) != null
        val bt = when (bluetoothState(context)) {
            IphoneWaitPolicy.Poll.CONNECTED -> true
            IphoneWaitPolicy.Poll.NOT_CONNECTED -> false
            else -> null
        }
        gate(context).onManualStop(usb, bt)
        Log.i(TAG, "manual stop ($source): usbPresent=$usb btConnected=$bt")
    }

    fun sessionActive(context: Context) {
        if (!AutoConnectSettings.supported) return
        gate(context).onSessionActive()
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
