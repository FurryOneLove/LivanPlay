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
                "DUMP" in command -> granted += Grant.DUMP
                "ACTIVATE_VPN" in command -> granted += Grant.VPN
            }
        }
        fun runner(
            root: FakeShell?, adb: FakeShell?, mayPromptSeen: MutableList<Boolean> = mutableListOf(),
            suPresent: Boolean = false, adbOpened: MutableList<Boolean> = mutableListOf(),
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
        val device = Device(installer = "com.android.shell", granted = mutableSetOf(Grant.VPN, Grant.MICROPHONE, Grant.DUMP))
        val shell = FakeShell(PrivilegedShell.Kind.ADB, device::apply)
        val report = device.runner(null, shell).run(false)
        assertEquals(listOf("pm disable-user --user 0 ${HeadUnitSetup.QDLINK_PACKAGE}"), shell.commands)
        assertTrue(report.complete)
    }

    @Test fun completeDeviceNeverOpensAShell() {
        val device = Device(installer = "x.y", qdlink = 2, granted = mutableSetOf(Grant.VPN, Grant.MICROPHONE, Grant.DUMP))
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
            mapOf(Step.INSTALLER to State.DONE, Step.GRANTS to State.MISSING, Step.QDLINK to State.FAILED), null,
        )
        val commands = HeadUnitSetup.manualCommands(pkg, report) { it == Grant.VPN }
        assertEquals(listOf(
            "adb shell pm grant $pkg android.permission.RECORD_AUDIO",
            "adb shell pm grant $pkg android.permission.DUMP",
            "adb shell pm disable-user --user 0 ${HeadUnitSetup.QDLINK_PACKAGE}",
        ), commands)
        val all = HeadUnitSetup.manualCommands(pkg, HeadUnitSetup.Report(
            mapOf(Step.INSTALLER to State.MISSING, Step.GRANTS to State.DONE, Step.QDLINK to State.NOT_APPLICABLE), null,
        )) { true }
        assertEquals(listOf("adb shell pm set-installer $pkg com.android.shell"), all)
    }

    @Test fun reportRoundTripsThroughTheStoreEncoding() {
        val report = HeadUnitSetup.Report(
            mapOf(Step.INSTALLER to State.DONE, Step.GRANTS to State.FAILED, Step.QDLINK to State.NOT_APPLICABLE), "root",
        )
        assertEquals(report, HeadUnitSetupStore.decode(HeadUnitSetupStore.encode(report)))
        assertNull(HeadUnitSetupStore.decode(null)); assertNull(HeadUnitSetupStore.decode("junk"))
    }
}
