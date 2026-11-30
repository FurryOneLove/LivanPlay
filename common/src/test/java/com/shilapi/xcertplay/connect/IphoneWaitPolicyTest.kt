package com.shilapi.xcertplay.connect

import com.shilapi.xcertplay.connect.IphoneWaitPolicy.Action
import com.shilapi.xcertplay.connect.IphoneWaitPolicy.Failure
import com.shilapi.xcertplay.connect.IphoneWaitPolicy.Poll
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class IphoneWaitPolicyTest {
    private val target = setOf("AA:BB:CC:DD:EE:FF")

    private fun waiting(): IphoneWaitPolicy = IphoneWaitPolicy().apply {
        onFailure(Failure.IPHONE_UNREACHABLE, 0)
        assertEquals(Action.ENTER_WAIT, onFailure(Failure.IPHONE_UNREACHABLE, 1_000))
    }

    @Test fun firstUnreachableRetriesNormally() {
        val policy = IphoneWaitPolicy()
        assertEquals(Action.NORMAL_RETRY, policy.onFailure(Failure.IPHONE_UNREACHABLE, 0))
        assertFalse(policy.waiting)
    }

    @Test fun secondUnreachableEntersWait() {
        val policy = IphoneWaitPolicy()
        policy.onFailure(Failure.IPHONE_UNREACHABLE, 0)
        assertEquals(Action.ENTER_WAIT, policy.onFailure(Failure.IPHONE_UNREACHABLE, 10))
        assertTrue(policy.waiting)
    }

    @Test fun aclForOtherAddressIsIgnored() {
        val policy = waiting()
        assertEquals(Action.KEEP_WAITING, policy.onDeviceConnected("11:22:33:44:55:66", target))
        assertTrue(policy.waiting)
    }

    @Test fun aclForTargetRetriesNow() {
        val policy = waiting()
        assertEquals(Action.RETRY_NOW, policy.onDeviceConnected("aa:bb:cc:dd:ee:ff", target))
        assertFalse(policy.waiting)
    }

    @Test fun pollTrueRetriesNow() {
        val policy = waiting()
        assertEquals(Action.RETRY_NOW, policy.onPoll(Poll.CONNECTED, 31_000))
        assertFalse(policy.waiting)
    }

    @Test fun pollFalseKeepsWaitingThenFallsBackSlowly() {
        val policy = waiting()
        assertEquals(Action.KEEP_WAITING, policy.onPoll(Poll.NOT_CONNECTED, 1_000 + 299_999))
        assertEquals(Action.FULL_RETRY_FALLBACK, policy.onPoll(Poll.NOT_CONNECTED, 1_000 + 300_000))
    }

    @Test fun pollThatStaysConnectedWakesOnlyOnce() {
        val policy = waiting()
        assertEquals(Action.RETRY_NOW, policy.onPoll(Poll.CONNECTED, 31_000))
        assertEquals(Action.ENTER_WAIT, policy.onFailure(Failure.IPHONE_UNREACHABLE, 42_000))
        assertEquals(Action.KEEP_WAITING, policy.onPoll(Poll.CONNECTED, 72_000))
        assertEquals(Action.KEEP_WAITING, policy.onPoll(Poll.CONNECTED, 102_000))
        assertEquals(Action.FULL_RETRY_FALLBACK, policy.onPoll(Poll.CONNECTED, 42_000 + 300_000))
    }

    @Test fun pollWakesAgainAfterAnEdgeFromNotConnected() {
        val policy = waiting()
        policy.onPoll(Poll.CONNECTED, 31_000)
        policy.onFailure(Failure.IPHONE_UNREACHABLE, 42_000)
        assertEquals(Action.KEEP_WAITING, policy.onPoll(Poll.NOT_CONNECTED, 72_000))
        assertEquals(Action.RETRY_NOW, policy.onPoll(Poll.CONNECTED, 102_000))
    }

    @Test fun aclWakeStopsTheFollowingPollsFromWakingAgain() {
        val policy = waiting()
        assertEquals(Action.RETRY_NOW, policy.onDeviceConnected("AA:BB:CC:DD:EE:FF", target))
        policy.onFailure(Failure.IPHONE_UNREACHABLE, 5_000)
        assertEquals(Action.KEEP_WAITING, policy.onPoll(Poll.CONNECTED, 35_000))
    }

    @Test fun oneUnreachableAfterAnEndedSessionEntersWait() {
        val policy = IphoneWaitPolicy()
        assertEquals(Action.NORMAL_RETRY, policy.onFailure(Failure.OTHER, 0))
        policy.onSessionEnded()
        assertEquals(Action.ENTER_WAIT, policy.onFailure(Failure.IPHONE_UNREACHABLE, 2_000))
    }

    @Test fun anEndedSessionThatReconnectsDoesNotShortenTheNextWait() {
        val policy = IphoneWaitPolicy()
        policy.onSessionEnded()
        policy.onRfcommConnected()
        assertEquals(Action.NORMAL_RETRY, policy.onFailure(Failure.IPHONE_UNREACHABLE, 2_000))
    }

    @Test fun pollUnavailableFallsBackAfterThreeMinutes() {
        val policy = IphoneWaitPolicy()
        policy.onFailure(Failure.IPHONE_UNREACHABLE, 0)
        policy.onFailure(Failure.IPHONE_UNREACHABLE, 10_000)
        assertEquals(Action.KEEP_WAITING, policy.onPoll(Poll.UNAVAILABLE, 10_000 + 179_999))
        assertEquals(Action.FULL_RETRY_FALLBACK, policy.onPoll(Poll.UNAVAILABLE, 10_000 + 180_000))
        assertFalse(policy.waiting)
    }

    @Test fun otherFailureResetsCounter() {
        val policy = IphoneWaitPolicy()
        policy.onFailure(Failure.IPHONE_UNREACHABLE, 0)
        assertEquals(Action.NORMAL_RETRY, policy.onFailure(Failure.OTHER, 1))
        assertEquals(Action.NORMAL_RETRY, policy.onFailure(Failure.IPHONE_UNREACHABLE, 2))
    }

    @Test fun passingRfcommResetsCounter() {
        val policy = IphoneWaitPolicy()
        policy.onFailure(Failure.IPHONE_UNREACHABLE, 0)
        policy.onRfcommConnected()
        assertEquals(Action.NORMAL_RETRY, policy.onFailure(Failure.IPHONE_UNREACHABLE, 1))
    }

    @Test fun failedWakeGoesStraightBackToWaiting() {
        val policy = waiting()
        policy.onDeviceConnected("AA:BB:CC:DD:EE:FF", target)
        assertEquals(Action.ENTER_WAIT, policy.onFailure(Failure.IPHONE_UNREACHABLE, 50_000))
    }

    @Test fun eventsOutsideWaitDoNothing() {
        val policy = IphoneWaitPolicy()
        assertEquals(Action.KEEP_WAITING, policy.onDeviceConnected("AA:BB:CC:DD:EE:FF", target))
        assertEquals(Action.KEEP_WAITING, policy.onPoll(Poll.CONNECTED, 0))
    }

    @Test fun connectedLinkStartsAtOnce() {
        val policy = IphoneWaitPolicy()
        assertEquals(IphoneWaitPolicy.StartDecision.START, policy.decideStart(Poll.CONNECTED))
        assertFalse(policy.waiting)
    }

    @Test fun notConnectedLinkWaitsWithoutAnAttempt() {
        val policy = IphoneWaitPolicy()
        assertEquals(IphoneWaitPolicy.StartDecision.WAIT, policy.decideStart(Poll.NOT_CONNECTED))
        assertEquals(IphoneWaitPolicy.StartDecision.WAIT, policy.decideStart(Poll.NOT_CONNECTED))
        assertEquals(0, policy.consecutiveUnreachable)
    }

    @Test fun unreadableLinkTriesOnceThenWaits() {
        val policy = IphoneWaitPolicy()
        assertEquals(IphoneWaitPolicy.StartDecision.START_ONCE, policy.decideStart(Poll.UNAVAILABLE))
        assertEquals(IphoneWaitPolicy.StartDecision.WAIT, policy.decideStart(Poll.UNAVAILABLE))
    }

    @Test fun unreadableLinkOneUnreachableResultEntersWait() {
        val policy = IphoneWaitPolicy()
        policy.decideStart(Poll.UNAVAILABLE)
        assertEquals(Action.ENTER_WAIT, policy.onFailure(Failure.IPHONE_UNREACHABLE, 0))
        assertTrue(policy.waiting)
    }

    @Test fun unreadableAttemptIsGivenAgainAfterTheWaitFallback() {
        val policy = IphoneWaitPolicy()
        policy.decideStart(Poll.UNAVAILABLE)
        policy.onFailure(Failure.IPHONE_UNREACHABLE, 0)
        assertEquals(Action.FULL_RETRY_FALLBACK, policy.onPoll(Poll.UNAVAILABLE, 180_000))
        assertEquals(IphoneWaitPolicy.StartDecision.START_ONCE, policy.decideStart(Poll.UNAVAILABLE))
    }

    @Test fun connectedLinkDoesNotSpendTheUnreadableAttemptAndNeedsTwoFailures() {
        val policy = IphoneWaitPolicy()
        policy.decideStart(Poll.UNAVAILABLE)
        policy.decideStart(Poll.CONNECTED)
        assertEquals(Action.NORMAL_RETRY, policy.onFailure(Failure.IPHONE_UNREACHABLE, 0))
        assertEquals(IphoneWaitPolicy.StartDecision.START_ONCE, policy.decideStart(Poll.UNAVAILABLE))
    }

    @Test fun directWaitWakesWhenTheLinkComesUp() {
        val policy = IphoneWaitPolicy()
        policy.enterWaitDirectly(Poll.NOT_CONNECTED, 0)
        assertTrue(policy.waiting)
        assertEquals(Action.KEEP_WAITING, policy.onPoll(Poll.NOT_CONNECTED, 30_000))
        assertEquals(Action.RETRY_NOW, policy.onPoll(Poll.CONNECTED, 60_000))
        assertFalse(policy.waiting)
    }

    @Test fun directWaitWakesOnAclEvent() {
        val policy = IphoneWaitPolicy()
        policy.enterWaitDirectly(Poll.NOT_CONNECTED, 0)
        assertEquals(Action.RETRY_NOW, policy.onDeviceConnected("aa:bb:cc:dd:ee:ff", target))
    }
}
