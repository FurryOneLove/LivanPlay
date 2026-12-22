package com.shilapi.xcertplay

/**
 * Pure decisions for yielding the screen to the factory reversing camera on ECARX head units.
 *
 * The camera is drawn by native daemons straight into a hardware layer, below every Android window,
 * so the host has to step aside itself. This class holds no Android types so it can be unit tested.
 */
class EcarxCameraPolicy {
    enum class Action {
        NONE,
        /** Send the CarPlay task to the back; the session keeps running. */
        MOVE_TO_BACK,
        /** The camera closed after we yielded: bring the host back after [RETURN_DELAY_MILLIS]. */
        SCHEDULE_RETURN,
        /** The camera reopened while a return was pending. */
        CANCEL_RETURN,
        /** The delayed return fired: bring the host to the front. */
        RETURN_TO_FRONT,
    }

    /** True from the moment we stepped aside for the camera until we are back on top or give up. */
    var leftForCamera: Boolean = false
        private set

    private var returnPending = false

    /** The camera state changed. [hostResumed] is whether the host is the resumed activity right now. */
    fun onCameraChanged(active: Boolean, hostResumed: Boolean): Action {
        if (active) {
            val wasPending = returnPending
            returnPending = false
            if (hostResumed) {
                leftForCamera = true
                return Action.MOVE_TO_BACK
            }
            return if (wasPending) Action.CANCEL_RETURN else Action.NONE
        }
        // Closed. Return only when the camera took the screen while the host was on top.
        if (!leftForCamera || hostResumed) return Action.NONE
        returnPending = true
        return Action.SCHEDULE_RETURN
    }

    /** The host became resumed (launched, or brought back). Never stay on top of an open camera. */
    fun onHostResumed(cameraActive: Boolean): Action {
        returnPending = false
        if (cameraActive) {
            leftForCamera = true
            return Action.MOVE_TO_BACK
        }
        leftForCamera = false
        return Action.NONE
    }

    /** The delayed return timer fired. */
    fun onReturnTimer(cameraActive: Boolean, sessionAlive: Boolean, hostResumed: Boolean): Action {
        if (!returnPending) return Action.NONE
        returnPending = false
        if (cameraActive || hostResumed) return Action.NONE
        if (!leftForCamera) return Action.NONE
        if (!sessionAlive) {
            leftForCamera = false
            return Action.NONE
        }
        return Action.RETURN_TO_FRONT
    }

    /** The host is going away. */
    fun reset() {
        leftForCamera = false
        returnPending = false
    }

    companion object {
        const val RETURN_DELAY_MILLIS = 800L

        /** Receivers and auto-connect must not raise an activity over an open camera. */
        fun shouldDeferLaunch(cameraActive: Boolean): Boolean = cameraActive
    }
}

/**
 * Pure state machine for a single launch deferred behind an open factory camera.
 *
 * Eliminates the race between checking `isActive()` on a caller thread and registering the camera-closed
 * observer on the main thread: [defer] re-checks [isCameraActive] after subscribing, schedules the
 * return delay immediately if the camera already closed, cancels stale timers when the camera toggles
 * rapidly or a newer launch replaces the pending one, and consumes the request atomically before firing
 * so a single launch can never execute twice.
 */
class DeferredCameraLaunch<T>(
    private val isCameraActive: () -> Boolean,
    private val refreshCamera: () -> Unit = {},
    private val scheduleTimer: (delayMillis: Long, action: () -> Unit) -> Unit,
    private val cancelTimer: () -> Unit,
    private val onSubscribe: () -> Unit,
    private val onUnsubscribe: () -> Unit,
    private val isStillAllowed: (T) -> Boolean,
    private val launch: (T) -> Unit,
    private val onDropped: (T) -> Unit = {},
) {
    private var pending: T? = null
    private var token = 0L

    fun hasPending(): Boolean = pending != null

    /** A new immediate launch supersedes even a timer already taken from the main queue. */
    fun cancel() {
        if (pending == null) return
        ++token
        pending = null
        cancelTimer()
        onUnsubscribe()
    }

    /** Registers [request] to run once the camera is closed. Replaces any earlier pending request. */
    fun defer(request: T) {
        cancelTimer()
        pending = request
        val myToken = ++token
        onSubscribe()
        refreshCamera()
        if (!isCameraActive()) {
            scheduleReturn(myToken)
        }
    }

    /** Camera visibility changed; must be called on the same thread as [defer] and timer callbacks. */
    fun onCameraChanged(active: Boolean) {
        if (pending == null) return
        cancelTimer()
        if (!active) {
            scheduleReturn(token)
        }
    }

    private fun scheduleReturn(expectedToken: Long) {
        cancelTimer()
        scheduleTimer(EcarxCameraPolicy.RETURN_DELAY_MILLIS) {
            if (expectedToken != token) return@scheduleTimer
            val request = pending ?: return@scheduleTimer
            refreshCamera()
            if (isCameraActive()) return@scheduleTimer
            pending = null
            onUnsubscribe()
            if (!isStillAllowed(request)) {
                onDropped(request)
                return@scheduleTimer
            }
            launch(request)
        }
    }
}
