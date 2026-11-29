package com.shilapi.xcertplay.connect

import com.shilapi.xcertplay.orchestration.ManualHotspotValidation
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode

/**
 * Whether an automatic switch to the wireless link can start at all. Switching without this check
 * would save "wireless" and then fail to build the runtime configuration on every launch.
 */
internal object WirelessReadiness {
    /** The saved hotspot data is complete enough for the selected Wi-Fi mode. */
    fun configured(
        mode: WirelessHotspotMode,
        manualSsid: String,
        manualPassphrase: String,
        existingSsid: String,
        existingPassphrase: String,
    ): Boolean = when (mode) {
        WirelessHotspotMode.MANUAL -> ManualHotspotValidation.error(manualSsid, manualPassphrase) == null
        WirelessHotspotMode.EXISTING_WIFI -> ManualHotspotValidation.error(existingSsid, existingPassphrase) == null
        else -> true
    }

    fun possible(hasPairedPhone: Boolean, configured: Boolean): Boolean = hasPairedPhone && configured
}
