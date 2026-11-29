package com.shilapi.xcertplay.orchestration

import org.junit.Assert.assertEquals
import org.junit.Test

class PermissionPollPolicyTest {
    @Test fun pollsFastForTheFirstTwoSecondsThenSlowly() {
        assertEquals(50L, PermissionPollPolicy.intervalMillis(0, true))
        assertEquals(50L, PermissionPollPolicy.intervalMillis(1_999, true))
        assertEquals(500L, PermissionPollPolicy.intervalMillis(2_000, true))
    }

    @Test fun keepsTheOriginalIntervalWhenNotFast() {
        assertEquals(500L, PermissionPollPolicy.intervalMillis(0, false))
    }
}
