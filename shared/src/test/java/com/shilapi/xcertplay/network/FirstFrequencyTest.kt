package com.shilapi.xcertplay.network

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FirstFrequencyTest {
    @Test fun probeAnswersBeforeTheIoctlIsTried() {
        val ran = mutableListOf<String>()
        val result = firstFrequency({ ran += "probe"; 5180 }, { ran += "ioctl"; 2437 })
        assertEquals(5180, result); assertEquals(listOf("probe"), ran)
    }

    @Test fun ioctlRunsWhenTheProbeKnowsNothing() {
        assertEquals(2437, firstFrequency({ null }, { 2437 }))
        assertNull(firstFrequency({ null }, { null }))
    }
}
