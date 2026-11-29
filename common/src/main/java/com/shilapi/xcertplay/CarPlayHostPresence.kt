package com.shilapi.xcertplay

import java.util.concurrent.atomic.AtomicInteger

/** How many CarPlay host screens exist in this process. The watch service pauses while it is above zero. */
internal object CarPlayHostPresence {
    private val count = AtomicInteger()

    fun created() { count.incrementAndGet() }

    @Volatile private var lastEndedAt = Long.MIN_VALUE

    fun destroyed() {
        if (count.getAndUpdate { if (it > 0) it - 1 else 0 } > 0) lastEndedAt = android.os.SystemClock.elapsedRealtime()
    }

    /** [busy], or a host closed within [windowMillis]: a Recents swipe may reach the services after the screen is gone. */
    fun busyOrJustEnded(windowMillis: Long = 5_000L): Boolean =
        busy() || (lastEndedAt != Long.MIN_VALUE && android.os.SystemClock.elapsedRealtime() - lastEndedAt in 0..windowMillis)

    val alive: Boolean get() = count.get() > 0

    /** A host or a session exists: nothing may auto-start and the passive poll stands still. */
    fun busy(): Boolean = alive || CarPlayBackgroundSession.hasSession()
}
