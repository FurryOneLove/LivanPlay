package com.shilapi.xcertplay.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NcmWritePolicyTest {
    @Test
    fun usesShortTimeoutUntilFirstSuccess() {
        val policy = NcmWritePolicy()
        assertEquals(20, policy.timeoutMillis())
        policy.onResult(false)
        policy.onResult(false)
        assertEquals(20, policy.timeoutMillis())
        assertEquals(2, policy.probeDrops)
        assertFalse(policy.ready)
    }

    @Test
    fun switchesToLongTimeoutAfterSuccessAndStaysThere() {
        val policy = NcmWritePolicy()
        policy.onResult(true)
        assertTrue(policy.ready)
        assertEquals(500, policy.timeoutMillis())
        policy.onResult(false)
        assertEquals(500, policy.timeoutMillis())
        assertEquals(0, policy.probeDrops)
    }
}
