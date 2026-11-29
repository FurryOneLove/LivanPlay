package com.shilapi.xcertplay

import java.util.concurrent.atomic.AtomicInteger

/** How many CarPlay host screens exist in this process. The watch service pauses while it is above zero. */
internal object CarPlayHostPresence {
    private val count = AtomicInteger()

    fun created() { count.incrementAndGet() }

    fun destroyed() { count.updateAndGet { if (it > 0) it - 1 else 0 } }

    val alive: Boolean get() = count.get() > 0

    /** A host or a session exists: nothing may auto-start and the passive poll stands still. */
    fun busy(): Boolean = alive || CarPlayBackgroundSession.hasSession()
}
