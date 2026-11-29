package com.shilapi.xcertplay.connect

import android.content.Context
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.orchestration.ManualHotspotBand
import com.shilapi.xcertplay.orchestration.ManualHotspotSecurity
import com.shilapi.xcertplay.privileged.HotspotConfig
import com.shilapi.xcertplay.privileged.HotspotCredentialStore

/** The synced car hotspot data lives in the existing `manual_hotspot_*` preferences. */
class PrefsHotspotCredentialStore(context: Context) : HotspotCredentialStore {
    private val app = context.applicationContext

    override var ssid: String
        get() = AirPlayPersistence.loadManualHotspotSsid(app)
        set(value) = AirPlayPersistence.saveManualHotspotSsid(app, value)

    override var passphrase: String
        get() = AirPlayPersistence.loadManualHotspotPassphrase(app)
        set(value) = AirPlayPersistence.saveManualHotspotPassphrase(app, value)

    override var band: Int
        get() = when (AirPlayPersistence.loadManualHotspotBand(app)) {
            ManualHotspotBand.GHZ_2_4 -> HotspotConfig.BAND_2_4
            ManualHotspotBand.GHZ_5 -> HotspotConfig.BAND_5
            ManualHotspotBand.AUTO -> HotspotConfig.BAND_ANY
        }
        set(value) = AirPlayPersistence.saveManualHotspotBand(app, when (value) {
            HotspotConfig.BAND_2_4 -> ManualHotspotBand.GHZ_2_4
            HotspotConfig.BAND_5 -> ManualHotspotBand.GHZ_5
            else -> ManualHotspotBand.AUTO
        })

    override var channel: Int
        get() = AirPlayPersistence.loadManualHotspotChannel(app)
        set(value) = AirPlayPersistence.saveManualHotspotChannel(app, value)

    override var secured: Boolean
        get() = AirPlayPersistence.loadManualHotspotSecurity(app) != ManualHotspotSecurity.OPEN
        set(value) {
            val current = AirPlayPersistence.loadManualHotspotSecurity(app)
            when {
                !value -> AirPlayPersistence.saveManualHotspotSecurity(app, ManualHotspotSecurity.OPEN)
                current == ManualHotspotSecurity.OPEN ->
                    AirPlayPersistence.saveManualHotspotSecurity(app, ManualHotspotSecurity.WPA2)
            }
        }

    override val keepBand: Boolean get() = AirPlayPersistence.loadKeepHotspotBand(app)

    override var previousConfigJson: String?
        get() = AirPlayPersistence.loadPreviousHotspotConfig(app)
        set(value) = AirPlayPersistence.savePreviousHotspotConfig(app, value)
}
