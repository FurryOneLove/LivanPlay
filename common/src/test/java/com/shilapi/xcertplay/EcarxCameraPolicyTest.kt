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
}
