package com.shilapi.xcertplay.orchestration

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class NcmPacketFilterSettingTest {
    @Test fun valuesMapToFilters() {
        assertEquals(0x000F, NcmPacketFilterSetting.parse("f")); assertEquals(0x000F, NcmPacketFilterSetting.parse(" F "))
        assertEquals(0x000E, NcmPacketFilterSetting.parse("e"))
        for (off in listOf(null, "", "0", "x")) assertNull(NcmPacketFilterSetting.parse(off))
    }
}
