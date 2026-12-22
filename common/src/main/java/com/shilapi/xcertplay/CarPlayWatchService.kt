package com.shilapi.xcertplay

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
import androidx.core.content.IntentCompat
import com.shilapi.xcertplay.connect.AutoStartGate
import com.shilapi.xcertplay.connect.AutoStartTargets
import com.shilapi.xcertplay.connect.DeferredSetup
import com.shilapi.xcertplay.connect.IhuSetup
import com.shilapi.xcertplay.connect.IphoneWaitPolicy
import com.shilapi.xcertplay.connect.WirelessSettle
import com.shilapi.xcertplay.orchestration.bondedIphoneCandidateAddresses
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.transport.IphoneUsbMatcher

/**
 * Passive watcher of the head unit: always running after boot, it never opens a link itself. It
 * notices the paired iPhone on the cable or on Bluetooth and asks [AutoStartGate] whether CarPlay
 * may start. It does not touch the car hotspot; that comes up only inside a real host attempt.
 *
 * Cable launches normally come from [UsbAttachActivity]; this service only looks at the cable when it
 * starts (a phone already plugged in) and to end a USB manual-stop block.
 */
class CarPlayWatchService : Service() {
    private data class PendingWirelessLaunch(
        val token: Long,
        val source: String,
        val targetAddress: String?,
        val targetsSnapshot: Set<String>,
    )

    private lateinit var thread: HandlerThread
    private lateinit var worker: Handler
    private var lastBluetooth: IphoneWaitPolicy.Poll? = null
    private var shownText = -1
    private var receiversRegistered = false
    private var baselined = false
    private var bootChecked = false
    private val deferredSetup = DeferredSetup()
    private var pendingLaunchToken = 0L
    private var pendingWirelessLaunch: PendingWirelessLaunch? = null
    private var pendingWirelessRunnable: Runnable? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        thread = HandlerThread("LivanPlay-Watch").also { it.start() }
        worker = Handler(thread.looper)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!AutoConnectSettings.supported) {
            stopSelf()
            return START_NOT_STICKY
        }
        promote(R.string.watch_notification_text)
        worker.post {
            if (!receiversRegistered) registerWatchers()
            if (intent?.getBooleanExtra(EXTRA_RUN_SETUP, false) == true && deferredSetup.onRequest(CarPlayHostPresence.busy())) runSetup()
            // Only the boot start treats an iPhone that is already connected as a trigger. Every other start
            // (update, app open, sticky restart, a Bluetooth wake-up) just records what is there now.
            val boot = intent?.getStringExtra(EXTRA_START_REASON) == REASON_BOOT
            val btEvent = intent?.takeIf { it.getStringExtra(EXTRA_START_REASON) == REASON_BT_EVENT }
                ?.getStringExtra(EXTRA_BT_ADDRESS)
            if (!baselined) {
                baselined = true
                startCheck(trigger = boot && !bootChecked, btEventAddress = btEvent)
                if (boot) bootChecked = true
            } else if (btEvent != null && lastBluetooth != IphoneWaitPolicy.Poll.CONNECTED) {
                // A running service saw the same ACL event through its own receiver; this only covers a missed one.
                startCheck(trigger = false, btEventAddress = btEvent)
            }
            else if (boot && !bootChecked) { bootChecked = true; startCheck(trigger = true) }
            worker.removeCallbacks(poll)
            worker.postDelayed(poll, POLL_MILLIS)
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // The Recents swipe is the driver's emergency stop: CarPlay stops and does not relaunch by itself.
        val context = applicationContext
        worker.post {
            cancelPendingWirelessLaunch("task removed / manual stop")
            // Only a swipe that closed a CarPlay session or host is the emergency stop.
            AutoStart.manualStop(context, "watch service task removed", onlyIfActive = true)
            refreshNotification()
        }
        CarPlayBackgroundSession.stop()
    }

    override fun onDestroy() {
        running = false
        pendingWirelessLaunch = null
        pendingWirelessRunnable = null
        if (::worker.isInitialized) worker.removeCallbacksAndMessages(null)
        if (receiversRegistered) {
            receiversRegistered = false
            runCatching { unregisterReceiver(aclReceiver) }
            runCatching { unregisterReceiver(bondReceiver) }
            runCatching { unregisterReceiver(usbReceiver) }
        }
        if (::thread.isInitialized) thread.quitSafely()
        super.onDestroy()
    }

    private fun gate() = AutoStart.gate(this)

    private fun runSetup() {
        if (CarPlayHostPresence.busy()) return
        runCatching {
            val report = IhuSetup.run(applicationContext, mayPrompt = false)
            Log.i(TAG, "head-unit setup: ${report.states} via ${report.via}")
        }.onFailure { Log.w(TAG, "head-unit setup failed: $it") }
    }

    // --- Triggers ---

    private val poll = object : Runnable {
        override fun run() {
            // One reflective call every 30 s. While CarPlay is open the state is still tracked (no launch), so the
            // end of a session does not look like a new connection.
            applyBluetooth(AutoStart.bluetoothState(this@CarPlayWatchService), "poll")
            gate().onUsbReading(AutoStart.usbIphone(this@CarPlayWatchService) != null)
            if (deferredSetup.onPoll(CarPlayHostPresence.busy())) runSetup()
            refreshNotification()
            worker.postDelayed(this, POLL_MILLIS)
        }
    }

    /** [trigger]: an iPhone already connected may start CarPlay (the boot start). Otherwise only the state is recorded. */
    private fun startCheck(trigger: Boolean, btEventAddress: String? = null) {
        val gate = gate()
        val poll = AutoStart.bluetoothState(this)
        val usbPresent = AutoStart.usbIphone(this) != null
        when (poll) {
            IphoneWaitPolicy.Poll.CONNECTED -> { lastBluetooth = poll; gate.onBtState(true) }
            IphoneWaitPolicy.Poll.NOT_CONNECTED -> { lastBluetooth = poll; gate.onBtState(false) }
            else -> Unit
        }
        gate.onUsbReading(usbPresent)
        val btEdge = !trigger && AutoStartTargets.isTargetEvent(btEventAddress, AutoStart.bluetoothTargets(this))
        if (btEdge) { lastBluetooth = IphoneWaitPolicy.Poll.CONNECTED; gate.onBtState(true) }
        if (btEdge) {
            // The wake-up broadcast is the connection itself: judged by the gate like any Bluetooth edge.
            triggerBluetoothLaunch("bluetooth event", btEventAddress)
        } else if (trigger) {
            val enabled = AutoConnectSettings.enabled(this)
            val busy = CarPlayHostPresence.busy()
            when {
                usbPresent -> {
                    cancelPendingWirelessLaunch("boot start USB present")
                    handle(gate.onUsbIphone(enabled, busy), "start")
                }
                poll == IphoneWaitPolicy.Poll.CONNECTED -> triggerBluetoothLaunch("start", targetAddress = null)
            }
        }
        refreshNotification()
    }

    private fun applyBluetooth(state: IphoneWaitPolicy.Poll, source: String, targetAddress: String? = null) {
        when (state) {
            IphoneWaitPolicy.Poll.CONNECTED -> {
                val edge = lastBluetooth != IphoneWaitPolicy.Poll.CONNECTED
                lastBluetooth = IphoneWaitPolicy.Poll.CONNECTED
                gate().onBtState(true)
                if (edge && !CarPlayHostPresence.busy()) {
                    triggerBluetoothLaunch("bluetooth $source", targetAddress)
                }
            }
            IphoneWaitPolicy.Poll.NOT_CONNECTED -> {
                lastBluetooth = IphoneWaitPolicy.Poll.NOT_CONNECTED
                cancelPendingWirelessLaunch("bluetooth disconnected ($source)")
                gate().onBtState(false)
            }
            IphoneWaitPolicy.Poll.UNAVAILABLE -> Unit
        }
    }

    private fun cancelPendingWirelessLaunch(reason: String) {
        val pending = pendingWirelessLaunch ?: return
        pendingWirelessLaunch = null
        pendingWirelessRunnable?.let(worker::removeCallbacks)
        pendingWirelessRunnable = null
        Log.i(TAG, "cancelled pending wireless launch (token=${pending.token}, source=${pending.source}): $reason")
    }

    private fun triggerBluetoothLaunch(source: String, targetAddress: String?) {
        val enabled = AutoConnectSettings.enabled(this)
        val busy = CarPlayHostPresence.busy()
        val usbPresent = AutoStart.usbIphone(this) != null
        val wirelessPossible = AutoStart.wirelessPossible(this)
        if (usbPresent) {
            cancelPendingWirelessLaunch("USB iPhone present")
            handle(gate().onBtEdge(enabled, busy, usbPresent = true, wirelessPossible = wirelessPossible), source)
            return
        }
        // Right after a bond or a fresh link the iPhone is not ready for the iAP2 RFCOMM yet: wait for the
        // settle delay before consuming launch budget or switching the saved transport to wireless.
        val settle = WirelessSettle.clock.remainingMillis(SystemClock.elapsedRealtime())
        if (settle <= 0L) {
            cancelPendingWirelessLaunch("immediate launch ($source)")
            handle(gate().onBtEdge(enabled, busy, usbPresent = false, wirelessPossible = wirelessPossible), source, targetAddress)
            return
        }
        when (val preview = gate().previewBtEdge(enabled, busy, usbPresent = false, wirelessPossible = wirelessPossible)) {
            is AutoStartGate.Decision.Ignore -> Log.i(TAG, "$source: ignored before settle (${preview.reason})")
            is AutoStartGate.Decision.Launch -> {
                cancelPendingWirelessLaunch("replaced by $source")
                val pending = PendingWirelessLaunch(
                    token = ++pendingLaunchToken,
                    source = source,
                    targetAddress = targetAddress?.uppercase(),
                    targetsSnapshot = AutoStart.bluetoothTargets(this),
                )
                val runnable = Runnable { runPendingWirelessLaunch(pending) }
                pendingWirelessLaunch = pending
                pendingWirelessRunnable = runnable
                Log.i(TAG, "wireless settle: scheduling launch in ${settle}ms after ${WirelessSettle.clock.cause()?.label} (token=${pending.token})")
                worker.postDelayed(runnable, settle)
            }
        }
    }

    private fun runPendingWirelessLaunch(pending: PendingWirelessLaunch) {
        if (!running || pendingWirelessLaunch?.token != pending.token) return
        pendingWirelessLaunch = null
        pendingWirelessRunnable = null
        if (!AutoConnectSettings.enabled(this)) {
            Log.i(TAG, "pending wireless launch dropped (token=${pending.token}): auto-connect disabled")
            return
        }
        if (CarPlayHostPresence.busy()) {
            Log.i(TAG, "pending wireless launch dropped (token=${pending.token}): host already busy")
            return
        }
        if (AutoStart.usbIphone(this) != null) {
            Log.i(TAG, "pending wireless launch superseded by USB (token=${pending.token})")
            handle(gate().onUsbIphone(true, false), "usb priority after wireless settle")
            refreshNotification()
            return
        }
        val currentTargets = AutoStart.bluetoothTargets(this)
        val targetValid = if (pending.targetAddress != null) {
            AutoStartTargets.isTargetEvent(pending.targetAddress, currentTargets)
        } else {
            currentTargets.isNotEmpty() && currentTargets == pending.targetsSnapshot
        }
        if (!targetValid) {
            Log.i(TAG, "pending wireless launch dropped (token=${pending.token}): target iPhone changed")
            return
        }
        val btNow = AutoStart.bluetoothState(this)
        if (lastBluetooth == IphoneWaitPolicy.Poll.NOT_CONNECTED || btNow == IphoneWaitPolicy.Poll.NOT_CONNECTED) {
            Log.i(TAG, "pending wireless launch dropped (token=${pending.token}): Bluetooth disconnected")
            if (btNow == IphoneWaitPolicy.Poll.NOT_CONNECTED) {
                lastBluetooth = IphoneWaitPolicy.Poll.NOT_CONNECTED
                gate().onBtState(false)
            }
            return
        }
        val remaining = WirelessSettle.clock.remainingMillis(SystemClock.elapsedRealtime())
        if (remaining > 0L) {
            val runnable = Runnable { runPendingWirelessLaunch(pending) }
            pendingWirelessLaunch = pending
            pendingWirelessRunnable = runnable
            Log.i(TAG, "wireless settle extended: rescheduling in ${remaining}ms after ${WirelessSettle.clock.cause()?.label} (token=${pending.token})")
            worker.postDelayed(runnable, remaining)
            return
        }
        val decision = gate().onBtEdge(
            enabled = true,
            hostAlive = false,
            usbPresent = false,
            wirelessPossible = AutoStart.wirelessPossible(this),
        )
        handle(decision, "${pending.source} (settled)", pending.targetAddress)
        refreshNotification()
    }

    private fun handle(decision: AutoStartGate.Decision, source: String, targetAddress: String? = null) {
        when (decision) {
            is AutoStartGate.Decision.Ignore -> Log.i(TAG, "$source: ignored (${decision.reason})")
            is AutoStartGate.Decision.Launch -> {
                Log.i(TAG, "$source: launching ${decision.mode}")
                launch(decision.mode, targetAddress)
            }
        }
    }

    private fun launch(mode: AutoStartGate.Mode, targetAddress: String?) {
        val intent = Intent(this, CarPlayHostActivity::class.java)
            .putExtra(AutoStart.EXTRA_AUTO_START, true)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        when (mode) {
            AutoStartGate.Mode.WIRED -> {
                val device = AutoStart.usbIphone(this) ?: return
                intent.setAction(UsbManager.ACTION_USB_DEVICE_ATTACHED).putExtra(UsbManager.EXTRA_DEVICE, device)
            }
            AutoStartGate.Mode.WIRELESS -> AirPlayPersistence.saveWirelessEnabled(this, true)
        }
        launchNow(intent, targetAddress)
    }

    private fun launchNow(intent: Intent, targetAddress: String?) {
        // Never in front of the factory reversing camera: it waits until the camera closes.
        runCatching { EcarxCameraState.launchOrDefer(this, intent, targetAddress) }
            .onFailure { Log.w(TAG, "auto-start launch failed: $it") }
    }

    private fun registerWatchers() {
        receiversRegistered = true
        val acl = IntentFilter().apply {
            addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(A2DP_SINK_STATE)
            addAction(HFP_CLIENT_STATE)
        }
        registerReceiver(aclReceiver, acl, null, worker)
        registerReceiver(bondReceiver, IntentFilter(BluetoothDevice.ACTION_BOND_STATE_CHANGED), null, worker)
        val usb = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        registerReceiver(usbReceiver, usb, null, worker)
    }

    /**
     * A new bond of an iPhone candidate makes it a target and counts as a connected edge, but the iPhone is
     * busy right after pairing: the settle delay holds the first RFCOMM back.
     */
    private val bondReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val bondState = intent.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1)
            val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            val address = runCatching { device?.address }.getOrNull()?.uppercase() ?: return
            when (bondState) {
                BluetoothDevice.BOND_BONDED -> {
                    if (bondedIphoneCandidateAddresses(listOf(device!!), true).isEmpty()) return
                    if (!AutoStart.adoptNewlyBonded(context, address)) return
                    WirelessSettle.clock.noteBond(SystemClock.elapsedRealtime())
                    Log.i(TAG, "bond: iPhone candidate $address bonded, settling before the first RFCOMM")
                    applyBluetooth(IphoneWaitPolicy.Poll.CONNECTED, "bond", address)
                    refreshNotification()
                }
                BluetoothDevice.BOND_NONE -> {
                    val pending = pendingWirelessLaunch
                    if (pending != null && (
                        pending.targetAddress?.equals(address, ignoreCase = true) == true ||
                        (pending.targetAddress == null && address in pending.targetsSnapshot)
                    )) {
                        cancelPendingWirelessLaunch("target iPhone $address unbonded")
                    }
                    val cleared = AutoStart.onDeviceUnbonded(context, address)
                    val remainingTargets = AutoStart.bluetoothTargets(context)
                    if (remainingTargets.isEmpty()) {
                        cancelPendingWirelessLaunch("no bonded iPhone targets remain")
                        lastBluetooth = IphoneWaitPolicy.Poll.NOT_CONNECTED
                        gate().onBtState(false)
                    } else if (cleared) {
                        applyBluetooth(AutoStart.bluetoothState(context), "unbond")
                    }
                    refreshNotification()
                }
            }
        }
    }

    private val aclReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            val address = runCatching { device?.address }.getOrNull()?.uppercase() ?: return
            val targets = AutoStart.bluetoothTargets(context)
            if (address !in targets) return
            if (intent.action == BluetoothDevice.ACTION_ACL_CONNECTED ||
                (intent.action != BluetoothDevice.ACTION_ACL_DISCONNECTED &&
                    intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_CONNECTED)) {
                WirelessSettle.clock.noteLinkEdge(SystemClock.elapsedRealtime())
            }
            when (intent.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> applyBluetooth(IphoneWaitPolicy.Poll.CONNECTED, "acl", address)
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    if (targets.size > 1) {
                        val pending = pendingWirelessLaunch
                        if (pending != null && pending.targetAddress?.equals(address, ignoreCase = true) == true) {
                            cancelPendingWirelessLaunch("pending target $address disconnected")
                        }
                        applyBluetooth(AutoStart.bluetoothState(context), "acl")
                    } else {
                        applyBluetooth(IphoneWaitPolicy.Poll.NOT_CONNECTED, "acl", address)
                    }
                }
                else -> when (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)) {
                    BluetoothProfile.STATE_CONNECTED -> applyBluetooth(IphoneWaitPolicy.Poll.CONNECTED, "profile", address)
                    // Another profile may still hold the link: ask instead of assuming.
                    BluetoothProfile.STATE_DISCONNECTED -> applyBluetooth(AutoStart.bluetoothState(context), "profile", address)
                }
            }
            refreshNotification()
        }
    }

    private val usbRecheck = Runnable {
        gate().onUsbReading(AutoStart.usbIphone(this) != null)
        refreshNotification()
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            if (device?.vendorId != IphoneUsbMatcher.APPLE_VENDOR_ID) return
            worker.removeCallbacks(usbRecheck)
            if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED) {
                // A wired start re-enumerates the iPhone: judge the absence only after it lasted.
                gate().onUsbReading(AutoStart.usbIphone(context) != null)
                worker.postDelayed(usbRecheck, AutoStartGate.USB_ABSENT_MILLIS + 100)
            } else {
                cancelPendingWirelessLaunch("USB iPhone attached")
                gate().onUsbReading(true)
            }
            refreshNotification()
        }
    }

    // --- Notification ---

    private fun notificationText(): Int =
        if (gate().budgetExhausted()) R.string.watch_notification_paused else R.string.watch_notification_text

    private fun refreshNotification() {
        val text = notificationText()
        if (text == shownText) return
        runCatching {
            getSystemService(NotificationManager::class.java)?.notify(NOTIFICATION_ID, build(text))
            shownText = text
        }
    }

    private fun promote(text: Int) {
        val notification = build(text)
        shownText = text
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } else startForeground(NOTIFICATION_ID, notification)
    }

    private fun build(text: Int): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            getSystemService(NotificationManager::class.java).createNotificationChannel(
                NotificationChannel(CHANNEL, getString(R.string.watch_notification_channel), NotificationManager.IMPORTANCE_LOW))
            Notification.Builder(this, CHANNEL)
        } else {
            @Suppress("DEPRECATION")
            Notification.Builder(this).setPriority(Notification.PRIORITY_LOW)
        }
        val open = PendingIntent.getActivity(
            this, 2, Intent(this, DiPlayActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return builder
            .setSmallIcon(R.drawable.ic_diplay_notification)
            .setContentTitle("LivanPlay")
            .setContentText(getString(text))
            .setContentIntent(open).setOngoing(true).build()
    }

    companion object {
        private const val TAG = "LivanPlay-Watch"
        const val EXTRA_RUN_SETUP = "com.shilapi.xcertplay.RUN_HEAD_UNIT_SETUP"
        const val EXTRA_START_REASON = "com.shilapi.xcertplay.WATCH_START_REASON"

        /** Only this start may treat an iPhone that is already connected as a trigger. */
        const val REASON_BOOT = "boot"
        const val REASON_OTHER = "other"

        /** Started by a real ACL connect of a device; carries [EXTRA_BT_ADDRESS]. */
        const val REASON_BT_EVENT = "bt_event"
        const val EXTRA_BT_ADDRESS = "com.shilapi.xcertplay.WATCH_BT_ADDRESS"
        private const val CHANNEL = "livanplay_watch"
        private const val NOTIFICATION_ID = 2
        const val POLL_MILLIS = 30_000L
        private const val A2DP_SINK_STATE = "android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED"
        private const val HFP_CLIENT_STATE = "android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED"

        @Volatile var running = false
            private set

        /** Starts the watcher on a head unit; does nothing elsewhere. [runSetup] also re-checks the head-unit setup. */
        fun start(context: Context, runSetup: Boolean = false, reason: String = REASON_OTHER, btAddress: String? = null) {
            if (!AutoConnectSettings.supported) return
            val intent = Intent(context.applicationContext, CarPlayWatchService::class.java)
                .putExtra(EXTRA_RUN_SETUP, runSetup).putExtra(EXTRA_START_REASON, reason)
                .apply { if (btAddress != null) putExtra(EXTRA_BT_ADDRESS, btAddress) }
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.applicationContext.startForegroundService(intent)
                else context.applicationContext.startService(intent)
            }.onFailure { Log.w(TAG, "watch service could not start: $it") }
        }
    }
}
