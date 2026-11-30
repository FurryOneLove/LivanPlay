package com.shilapi.xcertplay.privileged

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivilegedCommandsTest {
    @Test fun quoteEscapesSingleQuotes() {
        assertEquals("'it'\\''s'", PrivilegedCommands.quote("it's"))
        assertEquals("''", PrivilegedCommands.quote(""))
    }

    @Test fun wrappedRoundsTimeoutUpAndQuotesCommand() {
        val line = PrivilegedCommands.wrapped("echo 'x'; id", 1_500, "__LVP_a_1_")
        assertTrue(line, line.startsWith("timeout 2 sh -c 'echo '\\''x'\\''; id' 2>&1 </dev/null;"))
        assertTrue(line.contains("printf '\\n__LVP_a_1_%s\\n' \"\$?\""))
    }

    @Test fun wrappedRejectsUnsafeMarker() {
        try { PrivilegedCommands.wrapped("id", 1000, "x'; reboot #"); throw AssertionError("accepted") }
        catch (_: IllegalArgumentException) {}
    }

    @Test fun parseTakesTheMarkerLineAndKeepsEarlierOutput() {
        val result = PrivilegedCommands.parse("one\ntwo\n\n__LVP_a_1_7\n", "__LVP_a_1_")
        assertEquals(PrivilegedShell.Result(7, "one\ntwo"), result)
    }

    @Test fun parseIgnoresMarkerInsideOutputAndWrongNumbers() {
        assertNull(PrivilegedCommands.parse("echo __LVP_a_1_0 here\n", "__LVP_a_1_"))
        assertNull(PrivilegedCommands.parse("__LVP_a_1_oops\n", "__LVP_a_1_"))
        assertNull(PrivilegedCommands.parse("", "__LVP_a_1_"))
    }

    @Test fun grantCommands() {
        assertEquals("pm grant ru.who.livanplay android.permission.DUMP",
            PrivilegedCommands.grantPermission("ru.who.livanplay", "android.permission.DUMP"))
        assertEquals("appops set ru.who.livanplay ACTIVATE_VPN allow",
            PrivilegedCommands.appOpsAllow("ru.who.livanplay", "ACTIVATE_VPN"))
    }

    @Test fun grantCommandsRejectInjection() {
        for (bad in listOf("a b", "a;reboot", "a.b;c", "'x'.y", "")) {
            try { PrivilegedCommands.grantPermission(bad, "android.permission.DUMP"); throw AssertionError(bad) }
            catch (_: IllegalArgumentException) {}
        }
        try { PrivilegedCommands.grantPermission("a.b", "x;y"); throw AssertionError() } catch (_: IllegalArgumentException) {}
        try { PrivilegedCommands.appOpsAllow("a.b", "lower"); throw AssertionError() } catch (_: IllegalArgumentException) {}
    }

    @Test fun disableUserAndInstallerCommands() {
        assertEquals("pm disable-user --user 0 com.neusoft.ssp.ces.c4.car.assistant",
            PrivilegedCommands.disableUserPackage("com.neusoft.ssp.ces.c4.car.assistant"))
        assertEquals("pm set-installer ru.who.livanplay com.android.shell",
            PrivilegedCommands.setInstaller("ru.who.livanplay", "com.android.shell", false))
        assertEquals("su 2000 -c 'pm set-installer ru.who.livanplay com.android.shell'",
            PrivilegedCommands.setInstaller("ru.who.livanplay", "com.android.shell", true))
    }

    @Test fun disableUserAndInstallerRejectInjection() {
        for (bad in listOf("a b", "a.b;reboot", "'x'.y", "")) {
            try { PrivilegedCommands.disableUserPackage(bad); throw AssertionError(bad) } catch (_: IllegalArgumentException) {}
            try { PrivilegedCommands.setInstaller(bad, "a.b", true); throw AssertionError(bad) } catch (_: IllegalArgumentException) {}
            try { PrivilegedCommands.setInstaller("a.b", bad, true); throw AssertionError(bad) } catch (_: IllegalArgumentException) {}
        }
    }

    @Test fun accessibilityCommandAppendsTheServiceAndSwitchesAccessibilityOn() {
        val command = PrivilegedCommands.enableAccessibilityService("ru.who.livanplay", "com.shilapi.xcertplay.UsbAutoConfirmService")
        assertTrue(command.contains("'ru.who.livanplay/com.shilapi.xcertplay.UsbAutoConfirmService'"))
        assertTrue(command.contains("settings get secure enabled_accessibility_services"))
        assertTrue(command.contains("settings put secure accessibility_enabled 1"))
        assertTrue(!command.contains("\n"))
        try { PrivilegedCommands.enableAccessibilityService("x'; reboot", "a.b"); throw AssertionError("accepted") }
        catch (_: IllegalArgumentException) {}
    }
}
