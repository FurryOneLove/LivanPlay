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
import android.util.Log
import androidx.core.content.IntentCompat
import com.shilapi.xcertplay.connect.AutoStartGate
import com.shilapi.xcertplay.connect.IphoneWaitPolicy
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.privileged.HeadUnitSetup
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
    private lateinit var thread: HandlerThread
    private lateinit var worker: Handler
    private var lastBluetooth: IphoneWaitPolicy.Poll? = null
    private var shownText = -1
    private var receiversRegistered = false
    private var checked = false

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
            if (intent?.getBooleanExtra(EXTRA_RUN_SETUP, false) == true) runSetup()
            // Once per service instance: later starts (another ACL event reviving the process) must not relaunch.
            if (!checked) { checked = true; startCheck() }
            worker.removeCallbacks(poll)
            worker.postDelayed(poll, POLL_MILLIS)
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // The Recents swipe is the driver's emergency stop: CarPlay stops and does not relaunch by itself.
        val context = applicationContext
        worker.post {
            AutoStart.manualStop(context, "watch service task removed")
            refreshNotification()
        }
        CarPlayBackgroundSession.stop()
    }

    override fun onDestroy() {
        running = false
        if (::worker.isInitialized) worker.removeCallbacksAndMessages(null)
        if (receiversRegistered) {
            receiversRegistered = false
            runCatching { unregisterReceiver(aclReceiver) }
            runCatching { unregisterReceiver(usbReceiver) }
        }
        if (::thread.isInitialized) thread.quitSafely()
        super.onDestroy()
    }

    private fun gate() = AutoStart.gate(this)

    private fun runSetup() {
        runCatching {
            val report = HeadUnitSetup.run(applicationContext, mayPrompt = false)
            Log.i(TAG, "head-unit setup: ${report.states} via ${report.via}")
        }.onFailure { Log.w(TAG, "head-unit setup failed: $it") }
    }

    // --- Triggers ---

    private val poll = object : Runnable {
        override fun run() {
            // One reflective call every 30 s, skipped while CarPlay is open.
            if (!CarPlayHostPresence.busy()) applyBluetooth(AutoStart.bluetoothState(this@CarPlayWatchService), "poll")
            refreshNotification()
            worker.postDelayed(this, POLL_MILLIS)
        }
    }

    private fun startCheck() {
        val gate = gate()
        val poll = AutoStart.bluetoothState(this)
        val usbPresent = AutoStart.usbIphone(this) != null
        when (poll) {
            IphoneWaitPolicy.Poll.CONNECTED -> lastBluetooth = IphoneWaitPolicy.Poll.CONNECTED
            IphoneWaitPolicy.Poll.NOT_CONNECTED -> {
                lastBluetooth = IphoneWaitPolicy.Poll.NOT_CONNECTED
                gate.onBtDisconnected()
            }
            else -> Unit
        }
        if (!usbPresent) gate.onUsbDetached()
        val enabled = AutoConnectSettings.enabled(this)
        val busy = CarPlayHostPresence.busy()
        val decision = when {
            usbPresent -> gate.onUsbIphone(enabled, busy)
            poll == IphoneWaitPolicy.Poll.CONNECTED ->
                gate.onBtEdge(enabled, busy, usbPresent = false, wirelessPossible = AutoStart.wirelessPossible(this))
            else -> null
        }
        decision?.let { handle(it, "start") }
        refreshNotification()
    }

    private fun applyBluetooth(state: IphoneWaitPolicy.Poll, source: String) {
        when (state) {
            IphoneWaitPolicy.Poll.CONNECTED -> {
                val edge = lastBluetooth != IphoneWaitPolicy.Poll.CONNECTED
                lastBluetooth = IphoneWaitPolicy.Poll.CONNECTED
                if (edge && !CarPlayHostPresence.busy()) {
                    val usbPresent = AutoStart.usbIphone(this) != null
                    val decision = gate().onBtEdge(
                        AutoConnectSettings.enabled(this), false, usbPresent, AutoStart.wirelessPossible(this))
                    handle(decision, "bluetooth $source")
                }
            }
            IphoneWaitPolicy.Poll.NOT_CONNECTED -> {
                lastBluetooth = IphoneWaitPolicy.Poll.NOT_CONNECTED
                gate().onBtDisconnected()
            }
            IphoneWaitPolicy.Poll.UNAVAILABLE -> Unit
        }
    }

    private fun handle(decision: AutoStartGate.Decision, source: String) {
        when (decision) {
            is AutoStartGate.Decision.Ignore -> Log.i(TAG, "$source: ignored (${decision.reason})")
            is AutoStartGate.Decision.Launch -> {
                Log.i(TAG, "$source: launching ${decision.mode}")
                launch(decision.mode)
            }
        }
    }

    private fun launch(mode: AutoStartGate.Mode) {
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
        // Never in front of the factory reversing camera: it waits until the camera closes.
        runCatching { EcarxCameraState.launchOrDefer(this, intent) }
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
        val usb = IntentFilter().apply {
            addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED)
            addAction(UsbManager.ACTION_USB_DEVICE_DETACHED)
        }
        registerReceiver(usbReceiver, usb, null, worker)
    }

    private val aclReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = IntentCompat.getParcelableExtra(intent, BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            val address = runCatching { device?.address }.getOrNull()?.uppercase() ?: return
            if (address !in AutoStart.bluetoothTargets(context)) return
            when (intent.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> applyBluetooth(IphoneWaitPolicy.Poll.CONNECTED, "acl")
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> applyBluetooth(IphoneWaitPolicy.Poll.NOT_CONNECTED, "acl")
                else -> when (intent.getIntExtra(BluetoothProfile.EXTRA_STATE, -1)) {
                    BluetoothProfile.STATE_CONNECTED -> applyBluetooth(IphoneWaitPolicy.Poll.CONNECTED, "profile")
                    // Another profile may still hold the link: ask instead of assuming.
                    BluetoothProfile.STATE_DISCONNECTED -> applyBluetooth(AutoStart.bluetoothState(context), "profile")
                }
            }
            refreshNotification()
        }
    }

    private val usbReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val device = IntentCompat.getParcelableExtra(intent, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            if (device?.vendorId != IphoneUsbMatcher.APPLE_VENDOR_ID) return
            if (intent.action == UsbManager.ACTION_USB_DEVICE_DETACHED && AutoStart.usbIphone(context) == null) {
                gate().onUsbDetached()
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
        private const val CHANNEL = "livanplay_watch"
        private const val NOTIFICATION_ID = 2
        const val POLL_MILLIS = 30_000L
        private const val A2DP_SINK_STATE = "android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED"
        private const val HFP_CLIENT_STATE = "android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED"

        @Volatile var running = false
            private set

        /** Starts the watcher on a head unit; does nothing elsewhere. [runSetup] also re-checks the head-unit setup. */
        fun start(context: Context, runSetup: Boolean = false) {
            if (!AutoConnectSettings.supported) return
            val intent = Intent(context.applicationContext, CarPlayWatchService::class.java)
                .putExtra(EXTRA_RUN_SETUP, runSetup)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.applicationContext.startForegroundService(intent)
                else context.applicationContext.startService(intent)
            }.onFailure { Log.w(TAG, "watch service could not start: $it") }
        }
    }
}
