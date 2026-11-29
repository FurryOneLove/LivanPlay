package com.shilapi.xcertplay

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.hardware.usb.UsbManager
import android.os.Bundle
import android.util.Log
import androidx.core.content.IntentCompat
import android.hardware.usb.UsbDevice
import com.shilapi.xcertplay.connect.AutoStartGate
import com.shilapi.xcertplay.transport.IphoneUsbMatcher

/**
 * Receives the system's USB_DEVICE_ATTACHED for an iPhone and forwards it to [CarPlayHostActivity].
 * It exists so the head unit can decline an unwanted launch (auto-connect off, the driver stopped
 * CarPlay by hand, crash-loop budget) without the host ever opening. It shows nothing.
 * Outside the head unit it always forwards, exactly as before.
 */
class UsbAttachActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val source = intent
        if (savedInstanceState == null) forward(source)
        finish()
    }

    private fun forward(source: Intent) {
        if (AutoConnectSettings.supported) {
            CarPlayWatchService.start(this)
            val device = IntentCompat.getParcelableExtra(source, UsbManager.EXTRA_DEVICE, UsbDevice::class.java)
            val iphone = device?.vendorId == IphoneUsbMatcher.APPLE_VENDOR_ID
            if (iphone) {
                // A live host or session takes the attach itself (onNewIntent); the gate only judges a cold start.
                if (!CarPlayHostPresence.busy()) {
                    val decision = AutoStart.gate(this).onUsbIphone(AutoConnectSettings.enabled(this), false)
                    if (decision !is AutoStartGate.Decision.Launch) {
                        Log.i(TAG, "USB attach not auto-started: $decision")
                        return
                    }
                }
            }
        }
        val forward = Intent(source).setComponent(ComponentName(this, CarPlayHostActivity::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!AutoConnectSettings.supported) {
            runCatching { startActivity(forward) }.onFailure { Log.w(TAG, "USB attach could not open the host: $it") }
            return
        }
        forward.putExtra(AutoStart.EXTRA_AUTO_START, true)
        // Never in front of the factory reversing camera: it waits until the camera closes.
        runCatching { EcarxCameraState.launchOrDefer(this, forward) }
            .onFailure { Log.w(TAG, "USB attach could not open the host: $it") }
    }

    private companion object {
        const val TAG = "LivanPlay-Usb"
    }
}
