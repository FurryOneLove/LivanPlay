package com.shilapi.xcertplay.network

import android.content.Context
import com.shilapi.xcertplay.adb.LocalAdb
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import com.shilapi.xcertplay.platform.VehiclePlatform

object CarHotspotSettings {
    private fun prefs(context: Context) = context.getSharedPreferences("diplay_car_hotspot", Context.MODE_PRIVATE)

    /** On the head unit the hotspot is the connection path, so it starts by itself unless the driver turned that off. */
    fun enabled(context: Context): Boolean =
        prefs(context).getBoolean("auto_enable", VehiclePlatform.isEcarxIhu)

    fun setEnabled(context: Context, enabled: Boolean) =
        prefs(context).edit().putBoolean("auto_enable", enabled).apply()

    // Visibility is independent of the saved choice: ADB is only needed to grant permission.
    fun visible(access: LocalAdb.Access): Boolean =
        access == LocalAdb.Access.READY || access == LocalAdb.Access.NOT_APPROVED

    fun shouldEnable(context: Context, wireless: Boolean, mode: WirelessHotspotMode): Boolean =
        enabled(context) && wireless && mode == WirelessHotspotMode.MANUAL
}
