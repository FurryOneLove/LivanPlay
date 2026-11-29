package com.shilapi.xcertplay.airplay

/**
 * Switch for the per-message AirPlay hex traces. Off by default: building them costs a hex dump of every
 * touch event (60 a second). The host turns it on for debuggable builds or `persist.livanplay.trace` = 1.
 */
object AirPlayTrace {
    const val PROPERTY = "persist.livanplay.trace"

    @Volatile
    var enabled = false
}
