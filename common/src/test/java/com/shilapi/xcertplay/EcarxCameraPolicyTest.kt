package com.shilapi.xcertplay

import com.shilapi.xcertplay.EcarxCameraPolicy.Action
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EcarxCameraPolicyTest {
    @Test
    fun cameraOpensWhileOnTopMovesToBackAndReturnsAfterClose() {
        val p = EcarxCameraPolicy()
        assertEquals(Action.MOVE_TO_BACK, p.onCameraChanged(active = true, hostResumed = true))
        assertTrue(p.leftForCamera)
        assertEquals(Action.SCHEDULE_RETURN, p.onCameraChanged(active = false, hostResumed = false))
        assertEquals(Action.RETURN_TO_FRONT, p.onReturnTimer(cameraActive = false, sessionAlive = true, hostResumed = false))
    }

    @Test
    fun cameraOpenedWhileNotOnTopNeverReturns() {
        val p = EcarxCameraPolicy()
        assertEquals(Action.NONE, p.onCameraChanged(active = true, hostResumed = false))
        assertFalse(p.leftForCamera)
        assertEquals(Action.NONE, p.onCameraChanged(active = false, hostResumed = false))
    }

    @Test
    fun reopeningCancelsPendingReturn() {
        val p = EcarxCameraPolicy()
        p.onCameraChanged(true, true)
        p.onCameraChanged(false, false)
        assertEquals(Action.CANCEL_RETURN, p.onCameraChanged(active = true, hostResumed = false))
        assertEquals(Action.NONE, p.onReturnTimer(cameraActive = true, sessionAlive = true, hostResumed = false))
        // The next close still returns because we are still "left for camera".
        assertEquals(Action.SCHEDULE_RETURN, p.onCameraChanged(false, false))
    }

    @Test
    fun deadSessionDoesNotReturn() {
        val p = EcarxCameraPolicy()
        p.onCameraChanged(true, true)
        p.onCameraChanged(false, false)
        assertEquals(Action.NONE, p.onReturnTimer(cameraActive = false, sessionAlive = false, hostResumed = false))
        assertFalse(p.leftForCamera)
    }

    @Test
    fun launchedOverOpenCameraStepsAside() {
        val p = EcarxCameraPolicy()
        assertEquals(Action.MOVE_TO_BACK, p.onHostResumed(cameraActive = true))
        assertEquals(Action.SCHEDULE_RETURN, p.onCameraChanged(active = false, hostResumed = false))
    }

    @Test
    fun userComingBackClearsTheFlag() {
        val p = EcarxCameraPolicy()
        p.onCameraChanged(true, true)
        assertEquals(Action.NONE, p.onHostResumed(cameraActive = false))
        assertFalse(p.leftForCamera)
        assertEquals(Action.NONE, p.onCameraChanged(active = false, hostResumed = true))
    }

    @Test
    fun hostResumedAgainBeforeTimerSkipsReturn() {
        val p = EcarxCameraPolicy()
        p.onCameraChanged(true, true)
        p.onCameraChanged(false, false)
        p.onHostResumed(cameraActive = false)
        assertEquals(Action.NONE, p.onReturnTimer(cameraActive = false, sessionAlive = true, hostResumed = true))
    }

    @Test
    fun launchesAreDeferredOnlyWhileCameraIsOpen() {
        assertTrue(EcarxCameraPolicy.shouldDeferLaunch(true))
        assertFalse(EcarxCameraPolicy.shouldDeferLaunch(false))
    }

    // --- DeferredCameraLaunch race & lifecycle tests ---

    @Test
    fun cameraClosedDuringRegistrationStillSchedulesAndLaunchesOnce() {
        var cameraActive = false // closed between caller's isActive() check and defer() on main thread
        var subscribed = false
        var scheduledDelay: Long? = null
        var timerAction: (() -> Unit)? = null
        val launched = mutableListOf<String>()

        val deferred = DeferredCameraLaunch<String>(
            isCameraActive = { cameraActive },
            scheduleTimer = { delay, action -> scheduledDelay = delay; timerAction = action },
            cancelTimer = { timerAction = null },
            onSubscribe = { subscribed = true },
            onUnsubscribe = { subscribed = false },
            isStillAllowed = { true },
            launch = { launched.add(it) },
        )

        deferred.defer("launch-1")
        assertTrue(subscribed)
        assertEquals(EcarxCameraPolicy.RETURN_DELAY_MILLIS, scheduledDelay)
        assertTrue(timerAction != null)

        // Fire timer once -> launches once and unsubscribes.
        val action = timerAction!!
        action()
        assertEquals(listOf("launch-1"), launched)
        assertFalse(subscribed)
        assertFalse(deferred.hasPending())

        // Re-firing stale timer cannot launch twice.
        action()
        assertEquals(listOf("launch-1"), launched)
    }

    @Test
    fun rapidCameraToggleNeverLaunchesOverActiveCameraAndLaunchesAfterFinalClose() {
        var cameraActive = true
        var timerAction: (() -> Unit)? = null
        val launched = mutableListOf<String>()

        val deferred = DeferredCameraLaunch<String>(
            isCameraActive = { cameraActive },
            scheduleTimer = { _, action -> timerAction = action },
            cancelTimer = { timerAction = null },
            onSubscribe = {},
            onUnsubscribe = {},
            isStillAllowed = { true },
            launch = { launched.add(it) },
        )

        deferred.defer("launch-1")
        assertTrue(timerAction == null)

        // Camera closes -> timer scheduled.
        cameraActive = false
        deferred.onCameraChanged(false)
        assertTrue(timerAction != null)

        // Camera reopens before delay expires -> timer cancelled.
        cameraActive = true
        deferred.onCameraChanged(true)
        assertTrue(timerAction == null)
        assertTrue(launched.isEmpty())

        // Camera closes again -> timer scheduled -> camera reopens right before timer callback runs.
        cameraActive = false
        deferred.onCameraChanged(false)
        val staleOrRacingTimer = timerAction!!
        cameraActive = true
        staleOrRacingTimer()
        assertTrue(launched.isEmpty())
        assertTrue(deferred.hasPending())

        // Final close -> launches once.
        cameraActive = false
        deferred.onCameraChanged(false)
        timerAction!!.invoke()
        assertEquals(listOf("launch-1"), launched)
    }

    @Test
    fun disallowedDeferredLaunchIsDroppedWhenCameraCloses() {
        var cameraActive = true
        var allowed = true
        var timerAction: (() -> Unit)? = null
        val launched = mutableListOf<String>()
        val dropped = mutableListOf<String>()

        val deferred = DeferredCameraLaunch<String>(
            isCameraActive = { cameraActive },
            scheduleTimer = { _, action -> timerAction = action },
            cancelTimer = { timerAction = null },
            onSubscribe = {},
            onUnsubscribe = {},
            isStillAllowed = { allowed },
            launch = { launched.add(it) },
            onDropped = { dropped.add(it) },
        )

        deferred.defer("auto-1")
        allowed = false // user disabled auto-connect or manually stopped while camera was open
        cameraActive = false
        deferred.onCameraChanged(false)
        timerAction!!.invoke()

        assertTrue(launched.isEmpty())
        assertEquals(listOf("auto-1"), dropped)
        assertFalse(deferred.hasPending())
    }

    @Test
    fun newerDeferredLaunchReplacesOlderAndCancelsItsTimer() {
        var cameraActive = true
        var timerAction: (() -> Unit)? = null
        val launched = mutableListOf<String>()

        val deferred = DeferredCameraLaunch<String>(
            isCameraActive = { cameraActive },
            scheduleTimer = { _, action -> timerAction = action },
            cancelTimer = { timerAction = null },
            onSubscribe = {},
            onUnsubscribe = {},
            isStillAllowed = { true },
            launch = { launched.add(it) },
        )

        deferred.defer("first")
        cameraActive = false
        deferred.onCameraChanged(false)
        val firstTimer = timerAction!!

        cameraActive = true
        deferred.defer("second")
        // Stale timer from "first" must do nothing.
        cameraActive = false
        firstTimer()
        assertTrue(launched.isEmpty())

        deferred.onCameraChanged(false)
        timerAction!!.invoke()
        assertEquals(listOf("second"), launched)
    }

    @Test fun immediateLaunchCancelsQueuedCameraReturnAndUnsubscribes() {
        var active = true
        var subscribed = false
        var timer: (() -> Unit)? = null
        val launches = mutableListOf<String>()
        val pending = DeferredCameraLaunch<String>(
            isCameraActive = { active },
            scheduleTimer = { _, callback -> timer = callback },
            cancelTimer = { timer = null },
            onSubscribe = { subscribed = true },
            onUnsubscribe = { subscribed = false },
            isStillAllowed = { true },
            launch = { launches.add(it) },
        )
        pending.defer("old")
        active = false
        pending.onCameraChanged(false)
        val stale = timer!!
        pending.cancel()
        assertFalse(subscribed)
        assertFalse(pending.hasPending())
        assertTrue(timer == null)
        pending.defer("new")
        stale()
        assertTrue(launches.isEmpty())
        timer!!.invoke()
        assertEquals(listOf("new"), launches)
    }
}
