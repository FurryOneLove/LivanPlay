package com.shilapi.xcertplay.privileged

import com.shilapi.xcertplay.privileged.HeadUnitSetup.State
import com.shilapi.xcertplay.privileged.HeadUnitSetup.Step
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HeadUnitSetupTest {
    private val pkg = "ru.who.livanplay"

    private class FakeShell(override val kind: PrivilegedShell.Kind, val onRun: (String) -> Unit = {}) : PrivilegedShell {
        val commands = mutableListOf<String>()
        var closed = false
        override fun run(command: String, timeoutMs: Long): PrivilegedShell.Result {
            commands += command; onRun(command); return PrivilegedShell.Result(0, "Success")
        }
        override fun close() { closed = true }
    }

    private class FakeCredentials(var saved: Boolean = false, val worksOn: Boolean = true) : HeadUnitSetup.Credentials {
        val syncedWith = mutableListOf<PrivilegedShell.Kind>()
        var order: MutableList<String>? = null
        override fun saved() = saved
        override fun sync(shell: PrivilegedShell): Boolean {
            syncedWith += shell.kind; order?.add("HOTSPOT_CREDENTIALS")
            if (worksOn) saved = true
            return worksOn
        }
    }

    /** A device where each command's effect is applied only if [effective] says so. */
    private class Device(
        var installer: String? = null, var qdlink: Int? = 0, val granted: MutableSet<Grant> = mutableSetOf(),
        val effective: (String) -> Boolean = { true },
    ) {
        val order = mutableListOf<String>()
        fun apply(command: String) {
            if (!effective(command)) return
            when {
                "set-installer" in command -> { order += "INSTALLER"; installer = "com.android.shell" }
                "disable-user" in command -> { order += "QDLINK"; qdlink = 3 }
                "RECORD_AUDIO" in command -> { order += "GRANTS"; granted += Grant.MICROPHONE }
                "ACCESS_FINE_LOCATION" in command -> granted += Grant.LOCATION
                "DUMP" in command -> granted += Grant.DUMP
                "ACTIVATE_VPN" in command -> granted += Grant.VPN
                "WRITE_SETTINGS" in command -> granted += Grant.WRITE_SETTINGS
                "SYSTEM_ALERT_WINDOW" in command -> granted += Grant.OVERLAY
                "enabled_accessibility_services" in command -> granted += Grant.ACCESSIBILITY
            }
        }
        fun runner(
            root: FakeShell?, adb: FakeShell?, mayPromptSeen: MutableList<Boolean> = mutableListOf(),
            suPresent: Boolean = false, adbOpened: MutableList<Boolean> = mutableListOf(),
            credentials: HeadUnitSetup.Credentials? = null,
        ) = HeadUnitSetup.Runner(
            "ru.who.livanplay",
            object : HeadUnitSetup.Probe {
                override fun installer() = installer
                override fun qdlinkSetting() = qdlink
            },
            { it in granted },
            { prompt -> mayPromptSeen += prompt; root },
            { prompt -> adbOpened += prompt; adb },
            { suPresent },
            {},
            credentials,
        )
    }

    @Test fun stepsRunInOrderInstallerGrantsQdlink() {
        val device = Device()
        val shell = FakeShell(PrivilegedShell.Kind.ADB, device::apply)
        val report = device.runner(null, shell).run(false)
        assertEquals(listOf("INSTALLER", "GRANTS", "QDLINK"), device.order)
        assertTrue(report.complete); assertEquals("adb", report.via)
        assertEquals(State.DONE, report.states[Step.QDLINK])
        assertTrue(shell.closed)
    }

    @Test fun doneStepsAreSkipped() {
        val device = Device(installer = "com.android.shell", granted = HeadUnitSetup.WANTED_GRANTS.toMutableSet())
        val shell = FakeShell(PrivilegedShell.Kind.ADB, device::apply)
        val report = device.runner(null, shell).run(false)
        assertEquals(listOf("pm disable-user --user 0 ${HeadUnitSetup.QDLINK_PACKAGE}"), shell.commands)
        assertTrue(report.complete)
    }

    @Test fun completeDeviceNeverOpensAShell() {
        val device = Device(installer = "x.y", qdlink = 2, granted = HeadUnitSetup.WANTED_GRANTS.toMutableSet())
        val asked = mutableListOf<Boolean>()
        val report = device.runner(null, null, asked).run(true)
        assertTrue(report.complete); assertTrue(asked.isEmpty()); assertNull(report.via)
    }

    @Test fun suUidIsUsedOnlyForRoot() {
        val rootDevice = Device()
        val root = FakeShell(PrivilegedShell.Kind.ROOT, rootDevice::apply)
        rootDevice.runner(root, null).run(true)
        assertEquals("su 2000 -c 'pm set-installer $pkg com.android.shell'", root.commands.first())
        assertEquals("root", rootDevice.runner(root, null).check().via ?: "root")

        val adbDevice = Device()
        val adb = FakeShell(PrivilegedShell.Kind.ADB, adbDevice::apply)
        adbDevice.runner(null, adb).run(true)
        assertEquals("pm set-installer $pkg com.android.shell", adb.commands.first())
        assertTrue(adb.commands.none { it.contains("su 2000") })
        assertTrue(root.commands.drop(1).none { it.contains("su 2000") })
    }

    @Test fun adbIsTheSilentFallbackWhenRootInstallerDoesNotStick() {
        lateinit var device: Device
        device = Device(effective = { !it.startsWith("su 2000") })
        val root = FakeShell(PrivilegedShell.Kind.ROOT, device::apply)
        val adb = FakeShell(PrivilegedShell.Kind.ADB, device::apply)
        val opened = mutableListOf<Boolean>()
        val report = device.runner(root, adb, suPresent = true, adbOpened = opened).run(false)
        assertEquals(State.DONE, report.states[Step.INSTALLER])
        assertEquals(listOf("pm set-installer $pkg com.android.shell"), adb.commands)
        assertEquals(listOf(false), opened)
        assertTrue(adb.closed); assertEquals("adb", report.via)
    }

    @Test fun noSecondAdbConnectionWhilePromptingWhenRootDidNotStick() {
        lateinit var device: Device
        device = Device(effective = { !it.startsWith("su 2000") })
        val root = FakeShell(PrivilegedShell.Kind.ROOT, device::apply)
        val adb = FakeShell(PrivilegedShell.Kind.ADB, device::apply)
        val opened = mutableListOf<Boolean>()
        val report = device.runner(root, adb, suPresent = true, adbOpened = opened).run(true)
        assertTrue(opened.isEmpty()); assertTrue(adb.commands.isEmpty())
        assertEquals(State.FAILED, report.states[Step.INSTALLER])
    }

    @Test fun refusedRootOnADeviceWithSuDoesNotFallBackToAnAdbPrompt() {
        val device = Device()
        val adb = FakeShell(PrivilegedShell.Kind.ADB, device::apply)
        val opened = mutableListOf<Boolean>()
        val report = device.runner(null, adb, suPresent = true, adbOpened = opened).run(true)
        assertTrue(opened.isEmpty()); assertTrue(adb.commands.isEmpty()); assertNull(report.via)
        assertEquals(State.MISSING, report.states[Step.INSTALLER])
    }

    @Test fun noRootAtAllMayUseAdbWithAPrompt() {
        val device = Device()
        val adb = FakeShell(PrivilegedShell.Kind.ADB, device::apply)
        val opened = mutableListOf<Boolean>()
        val report = device.runner(null, adb, suPresent = false, adbOpened = opened).run(true)
        assertEquals(listOf(true), opened); assertTrue(report.complete)
    }

    @Test fun silentRunWithSuStillUsesAnAlreadyAuthorisedAdb() {
        val device = Device()
        val adb = FakeShell(PrivilegedShell.Kind.ADB, device::apply)
        val report = device.runner(null, adb, suPresent = true).run(false)
        assertTrue(report.complete); assertEquals("adb", report.via)
    }

    @Test fun onlyOneRunIsInFlightAtATime() {
        val flight = HeadUnitSetup.SingleFlight()
        val entered = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        val first = Thread { flight.runIfIdle { entered.countDown(); release.await(); "a" } }
        first.start()
        assertTrue(entered.await(5, java.util.concurrent.TimeUnit.SECONDS))
        assertTrue(flight.running)
        assertNull(flight.runIfIdle { "b" })
        release.countDown(); first.join()
        assertFalse(flight.running)
        assertEquals("c", flight.runIfIdle { "c" })
    }

    @Test fun theFlightIsFreedWhenTheRunThrows() {
        val flight = HeadUnitSetup.SingleFlight()
        runCatching { flight.runIfIdle { error("boom") } }
        assertEquals(1, flight.runIfIdle { 1 })
    }

    @Test fun successWithoutEffectIsFailed() {
        val device = Device(effective = { false })
        val shell = FakeShell(PrivilegedShell.Kind.ADB, device::apply)
        val report = device.runner(null, shell).run(false)
        assertEquals(State.FAILED, report.states[Step.INSTALLER])
        assertEquals(State.FAILED, report.states[Step.GRANTS])
        assertEquals(State.FAILED, report.states[Step.QDLINK])
        assertFalse(report.complete)
    }

    @Test fun missingQdlinkIsNotApplicable() {
        val device = Device(qdlink = null)
        val shell = FakeShell(PrivilegedShell.Kind.ADB, device::apply)
        val report = device.runner(null, shell).run(false)
        assertEquals(State.NOT_APPLICABLE, report.states[Step.QDLINK])
        assertTrue(shell.commands.none { it.contains("disable-user") })
        assertTrue(report.complete)
        assertEquals(State.NOT_APPLICABLE, Device(qdlink = null).runner(null, null).check().states[Step.QDLINK])
    }

    @Test fun disabledUserCountsAsDone() {
        assertEquals(State.DONE, Device(qdlink = 3).runner(null, null).check().states[Step.QDLINK])
        assertEquals(State.DONE, Device(qdlink = 2).runner(null, null).check().states[Step.QDLINK])
        assertEquals(State.MISSING, Device(qdlink = 1).runner(null, null).check().states[Step.QDLINK])
    }

    @Test fun noShellLeavesMissingAndPassesMayPrompt() {
        val asked = mutableListOf<Boolean>()
        val report = Device().runner(null, null, asked).run(false)
        assertEquals(listOf(false), asked)
        assertEquals(State.MISSING, report.states[Step.INSTALLER])
        assertNull(report.via)
    }

    @Test fun manualCommandsListOnlyMissingStepsWithPackageName() {
        val report = HeadUnitSetup.Report(
            mapOf(Step.INSTALLER to State.DONE, Step.GRANTS to State.MISSING, Step.HOTSPOT_CREDENTIALS to State.MISSING,
                Step.QDLINK to State.FAILED), null,
        )
        val everythingButVpnAndAccessibility = HeadUnitSetup.WANTED_GRANTS.toSet() - Grant.VPN - Grant.ACCESSIBILITY
        val commands = HeadUnitSetup.manualCommands(pkg, report) { it !in everythingButVpnAndAccessibility }
        assertEquals(listOf(
            "adb shell pm grant $pkg android.permission.ACCESS_FINE_LOCATION",
            "adb shell pm grant $pkg android.permission.ACCESS_COARSE_LOCATION",
            "adb shell pm grant $pkg android.permission.RECORD_AUDIO",
            "adb shell pm grant $pkg android.permission.DUMP",
            "adb shell appops set $pkg WRITE_SETTINGS allow",
            "adb shell appops set $pkg SYSTEM_ALERT_WINDOW allow",
            "adb shell pm disable-user --user 0 ${HeadUnitSetup.QDLINK_PACKAGE}",
        ), commands.filterNot { it.contains("ACTIVATE_VPN") || it.contains("enabled_accessibility") })
        // The hotspot password cannot come through adb: no command for that step.
        assertTrue(commands.none { it.contains("hotspot", ignoreCase = true) })
        val all = HeadUnitSetup.manualCommands(pkg, HeadUnitSetup.Report(
            mapOf(Step.INSTALLER to State.MISSING, Step.GRANTS to State.DONE, Step.HOTSPOT_CREDENTIALS to State.MISSING,
                Step.QDLINK to State.NOT_APPLICABLE), null,
        )) { true }
        assertEquals(listOf("adb shell pm set-installer $pkg com.android.shell"), all)
    }

    @Test fun theGrantsCoverEverythingWiredAndWirelessNeed() {
        assertEquals(
            setOf(Grant.LOCATION, Grant.MICROPHONE, Grant.DUMP, Grant.VPN, Grant.WRITE_SETTINGS, Grant.OVERLAY, Grant.ACCESSIBILITY),
            HeadUnitSetup.WANTED_GRANTS.toSet(),
        )
        val grants = PrivilegedGrants(pkg, { null }) { false }
        val commands = HeadUnitSetup.WANTED_GRANTS.flatMap(grants::commands)
        for (needed in listOf(
            "pm grant $pkg android.permission.ACCESS_FINE_LOCATION", "pm grant $pkg android.permission.ACCESS_COARSE_LOCATION",
            "pm grant $pkg android.permission.RECORD_AUDIO", "pm grant $pkg android.permission.DUMP",
            "appops set $pkg ACTIVATE_VPN allow", "appops set $pkg WRITE_SETTINGS allow",
            "appops set $pkg SYSTEM_ALERT_WINDOW allow",
        )) assertTrue(needed, needed in commands)
        val accessibility = commands.single { "enabled_accessibility_services" in it }
        assertTrue("$pkg/com.shilapi.xcertplay.UsbAutoConfirmService" in accessibility)
        assertTrue("accessibility_enabled 1" in accessibility)
    }

    @Test fun reportRoundTripsThroughTheStoreEncoding() {
        val report = HeadUnitSetup.Report(
            mapOf(Step.INSTALLER to State.DONE, Step.GRANTS to State.FAILED, Step.HOTSPOT_CREDENTIALS to State.MISSING,
                Step.QDLINK to State.NOT_APPLICABLE), "root",
        )
        assertEquals(report, HeadUnitSetupStore.decode(HeadUnitSetupStore.encode(report)))
        assertNull(HeadUnitSetupStore.decode(null)); assertNull(HeadUnitSetupStore.decode("junk"))
    }

    @Test fun stepOrderIsInstallerGrantsCredentialsQdlink() {
        assertEquals(
            listOf(Step.INSTALLER, Step.GRANTS, Step.HOTSPOT_CREDENTIALS, Step.QDLINK),
            Step.values().toList(),
        )
        val device = Device()
        val credentials = FakeCredentials().also { it.order = device.order }
        val root = FakeShell(PrivilegedShell.Kind.ROOT, device::apply)
        val report = device.runner(root, null, credentials = credentials).run(true)
        assertEquals(listOf("INSTALLER", "GRANTS", "HOTSPOT_CREDENTIALS", "QDLINK"), device.order)
        assertEquals(State.DONE, report.states[Step.HOTSPOT_CREDENTIALS])
        assertEquals(listOf(PrivilegedShell.Kind.ROOT), credentials.syncedWith)
        assertTrue(report.complete); assertEquals("root", report.via)
    }

    @Test fun credentialsAreReadWithTheRootShellAndLeaveItOpen() {
        val device = Device()
        val root = FakeShell(PrivilegedShell.Kind.ROOT, device::apply)
        val credentials = object : HeadUnitSetup.Credentials {
            override fun saved() = device.order.contains("CREDS")
            override fun sync(shell: PrivilegedShell): Boolean { shell.close(); device.order += "CREDS"; return true }
        }
        device.runner(root, null, credentials = credentials).run(true)
        // QDLINK still ran after the callee closed what it was handed: the run owns the shell.
        assertEquals("QDLINK", device.order.last())
        assertTrue(root.closed)
    }

    @Test fun adbCannotReadTheHotspotPasswordSoTheStepStaysOpen() {
        val device = Device()
        val adb = FakeShell(PrivilegedShell.Kind.ADB, device::apply)
        val credentials = FakeCredentials()
        val report = device.runner(null, adb, credentials = credentials).run(false)
        assertTrue(credentials.syncedWith.isEmpty())
        assertEquals(State.MISSING, report.states[Step.HOTSPOT_CREDENTIALS])
        assertEquals(State.DONE, report.states[Step.QDLINK])
        assertFalse(report.complete)
    }

    @Test fun failedCredentialReadIsReported() {
        val device = Device()
        val root = FakeShell(PrivilegedShell.Kind.ROOT, device::apply)
        val report = device.runner(root, null, credentials = FakeCredentials(worksOn = false)).run(true)
        assertEquals(State.FAILED, report.states[Step.HOTSPOT_CREDENTIALS])
        assertFalse(report.complete)
    }

    @Test fun savedCredentialsAreDoneAndNeedNoShell() {
        val device = Device(installer = "x.y", qdlink = 2, granted = HeadUnitSetup.WANTED_GRANTS.toMutableSet())
        val asked = mutableListOf<Boolean>()
        val credentials = FakeCredentials(saved = true)
        val report = device.runner(null, null, asked, credentials = credentials).run(true)
        assertTrue(report.complete); assertTrue(asked.isEmpty()); assertTrue(credentials.syncedWith.isEmpty())
        assertEquals(State.MISSING, Device().runner(null, null, credentials = FakeCredentials()).check().states[Step.HOTSPOT_CREDENTIALS])
        assertEquals(State.NOT_APPLICABLE, Device().runner(null, null).check().states[Step.HOTSPOT_CREDENTIALS])
    }
}
