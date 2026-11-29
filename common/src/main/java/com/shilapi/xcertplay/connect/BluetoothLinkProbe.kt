package com.shilapi.xcertplay.connect

import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice

/** Reads the existing Bluetooth link state of a paired device without paging it. */
object BluetoothLinkProbe {
    /** `BluetoothDevice.isConnected()` is hidden on Android 9; null when it cannot be called. */
    fun isConnected(device: BluetoothDevice): Boolean? = try {
        BluetoothDevice::class.java.getMethod("isConnected").invoke(device) as? Boolean
    } catch (_: Throwable) {
        null
    }

    fun poll(adapter: BluetoothAdapter?, targets: Set<String>): IphoneWaitPolicy.Poll {
        if (adapter == null || targets.isEmpty()) return IphoneWaitPolicy.Poll.UNAVAILABLE
        return try {
            if (!adapter.isEnabled) return IphoneWaitPolicy.Poll.NOT_CONNECTED
            val states = targets.map { isConnected(adapter.getRemoteDevice(it)) }
            when {
                states.any { it == true } -> IphoneWaitPolicy.Poll.CONNECTED
                states.all { it == null } -> IphoneWaitPolicy.Poll.UNAVAILABLE
                else -> IphoneWaitPolicy.Poll.NOT_CONNECTED
            }
        } catch (_: Throwable) {
            IphoneWaitPolicy.Poll.UNAVAILABLE
        }
    }
}
