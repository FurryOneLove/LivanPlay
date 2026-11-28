package com.shilapi.xcertplay

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test

class HostSettingsMenuPolicyTest {
    @After fun reset() { HostSettingsMenuPolicy.override = null }

    @Test fun releaseOnIhuHasNoMenu() = assertEquals(false, HostSettingsMenuPolicy.decide(debuggable = false, ecarxIhu = true))
    @Test fun debugOnIhuKeepsMenu() = assertEquals(true, HostSettingsMenuPolicy.decide(debuggable = true, ecarxIhu = true))
    @Test fun otherPlatformsKeepMenuInRelease() = assertEquals(true, HostSettingsMenuPolicy.decide(debuggable = false, ecarxIhu = false))
    @Test fun otherPlatformsKeepMenuInDebug() = assertEquals(true, HostSettingsMenuPolicy.decide(debuggable = true, ecarxIhu = false))
}
