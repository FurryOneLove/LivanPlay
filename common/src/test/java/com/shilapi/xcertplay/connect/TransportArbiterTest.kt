package com.shilapi.xcertplay.connect

import com.shilapi.xcertplay.connect.TransportArbiter.Action
import com.shilapi.xcertplay.connect.TransportArbiter.Transport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class TransportArbiterTest {
    private val arbiter = TransportArbiter(TransportArbiter.UserStop())

    @Test fun cableBeatsBluetooth() {
        assertEquals(Action.SWITCH_TO_WIRED, arbiter.onAttached(true, Transport.WIRELESS))
        assertEquals(Action.NONE, arbiter.onAttached(true, Transport.WIRED))
        assertEquals(Action.NONE, arbiter.onAttached(true, null))
        assertEquals(Action.NONE, arbiter.onAttached(false, Transport.WIRELESS))
    }

    @Test fun everyIphoneDetachOfAWiredSessionIsChecked() {
        assertEquals(Action.SCHEDULE_DETACH_CHECK, arbiter.onDetached(true, Transport.WIRED))
        assertEquals(Action.NONE, arbiter.onDetached(true, Transport.WIRELESS))
        assertEquals(Action.NONE, arbiter.onDetached(false, Transport.WIRED))
    }

    @Test fun wirelessStartsOnlyWhenNoIphoneIsLeftAfterTheDelay() {
        assertEquals(Action.SWITCH_TO_WIRELESS, arbiter.afterDetachDelay(false, Transport.WIRED, false, true))
        assertEquals(Action.NONE, arbiter.afterDetachDelay(true, Transport.WIRED, false, true))
        assertEquals(Action.NONE, arbiter.afterDetachDelay(false, Transport.WIRED, false, false))
        assertEquals(Action.NONE, arbiter.afterDetachDelay(false, Transport.WIRELESS, false, true))
    }

    @Test fun detachDuringReenumerationIsCheckedAgainLaterNotLost() {
        assertEquals(Action.RECHECK_LATER, arbiter.afterDetachDelay(false, Transport.WIRED, true, true))
        assertEquals(Action.NONE, arbiter.afterDetachDelay(true, Transport.WIRED, true, true))
    }

    @Test fun disconnectSurvivesANewActivityBecauseItLivesInTheSharedState() {
        val shared = TransportArbiter.UserStop()
        TransportArbiter(shared).userStopped()
        assertEquals(true, TransportArbiter(shared).userStopped)
        TransportArbiter(shared).userStarted()
        assertFalse(TransportArbiter(shared).userStopped)
    }

    @Test fun disconnectBlocksAutomaticSwitchingUntilTheDriverStartsAgain() {
        arbiter.userStopped()
        assertEquals(Action.NONE, arbiter.onAttached(true, Transport.WIRELESS))
        assertEquals(Action.NONE, arbiter.onDetached(true, Transport.WIRED))
        assertEquals(Action.NONE, arbiter.afterDetachDelay(false, Transport.WIRED, false, true))
        arbiter.userStarted()
        assertFalse(arbiter.userStopped)
        assertEquals(Action.SWITCH_TO_WIRED, arbiter.onAttached(true, Transport.WIRELESS))
    }
}
