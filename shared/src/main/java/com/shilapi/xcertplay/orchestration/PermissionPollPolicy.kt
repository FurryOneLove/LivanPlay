package com.shilapi.xcertplay.orchestration

/** Poll interval for a USB permission grant whose broadcast may never arrive. */
internal object PermissionPollPolicy {
    const val FAST_INTERVAL_MILLIS = 50L
    const val FAST_WINDOW_MILLIS = 2_000L
    const val SLOW_INTERVAL_MILLIS = 500L

    /** [fastFirst] is false off-IHU, where the original constant 500 ms interval is kept. */
    fun intervalMillis(elapsedMillis: Long, fastFirst: Boolean): Long =
        if (fastFirst && elapsedMillis < FAST_WINDOW_MILLIS) FAST_INTERVAL_MILLIS else SLOW_INTERVAL_MILLIS
}
