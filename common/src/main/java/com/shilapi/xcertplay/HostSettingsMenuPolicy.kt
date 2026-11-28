package com.shilapi.xcertplay

import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.annotation.VisibleForTesting
import com.shilapi.xcertplay.platform.VehiclePlatform

/**
 * Whether the three-finger settings menu of the CarPlay host exists. On the ECARX head unit a release
 * build offers settings only in the app's own screen; debug builds and other platforms keep the menu.
 */
object HostSettingsMenuPolicy {
    @VisibleForTesting
    @Volatile
    var override: Boolean? = null

    fun enabled(context: Context): Boolean =
        override ?: decide(isDebuggable(context), VehiclePlatform.isEcarxIhu)

    fun decide(debuggable: Boolean, ecarxIhu: Boolean): Boolean = debuggable || !ecarxIhu

    // FLAG_DEBUGGABLE: common has no BuildConfig of the app module.
    private fun isDebuggable(context: Context): Boolean =
        context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
}
