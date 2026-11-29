package com.shilapi.xcertplay.privileged

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrivilegedGrantsTest {
    private class FakeShell(
        override val kind: PrivilegedShell.Kind, private val answer: String = "", private val onRun: (String) -> Unit = {},
    ) : PrivilegedShell {
        val commands = mutableListOf<String>()
        var closed = false
        override fun run(command: String, timeoutMs: Long): PrivilegedShell.Result {
            commands += command; onRun(command); return PrivilegedShell.Result(0, answer)
        }
        override fun close() { closed = true }
    }

    private class FakeState(
        override var granted: Boolean = false, override var denied: Boolean = false,
        override var grantedForever: Boolean = false,
    ) : RootState

    private class Log {
        val calls = mutableListOf<String>()
    }

    private var sessionOpen = false

    private fun access(
        state: FakeState, log: Log, root: PrivilegedShell?, adb: PrivilegedShell?,
    ) = PrivilegedAccess(
        state,
        { log.calls += "su"; sessionOpen = root != null; root },
        { prompt -> log.calls += "adb:$prompt"; adb },
        rootIsOpen = { sessionOpen },
        appUid = 1_010_123,
    )

    @Test fun backgroundNeverStartsSuUnlessGrantedBefore() {
        val log = Log(); val adb = FakeShell(PrivilegedShell.Kind.ADB)
        val shell = access(FakeState(), log, FakeShell(PrivilegedShell.Kind.ROOT), adb).acquire(mayPrompt = false)
        assertEquals(listOf("adb:false"), log.calls)
        assertEquals(PrivilegedShell.Kind.ADB, shell?.kind)
    }

    @Test fun backgroundUsesSuOnlyWhenMagiskAllowsItForGood() {
        val log = Log(); val root = FakeShell(PrivilegedShell.Kind.ROOT)
        assertNull(access(FakeState(granted = true), log, root, null).acquireRoot(false))
        assertTrue(log.calls.isEmpty())
        val state = FakeState(granted = true, grantedForever = true)
        assertEquals(root, access(state, log, root, null).acquire(false))
        assertEquals(listOf("su"), log.calls); assertTrue(state.grantedForever)
        assertTrue(root.commands.isEmpty())
    }

    @Test fun backgroundUsesAnAlreadyOpenSessionWithoutAnyFlag() {
        val log = Log(); val root = FakeShell(PrivilegedShell.Kind.ROOT)
        sessionOpen = true
        assertEquals(root, access(FakeState(), log, root, null).acquireRoot(false))
    }

    @Test fun failedBackgroundOpenClearsTheFlag() {
        val state = FakeState(granted = true, grantedForever = true)
        assertNull(access(state, Log(), null, null).acquireRoot(false))
        assertFalse(state.grantedForever)
    }

    @Test fun backgroundDoesNotRetrySuAfterDenial() {
        val log = Log()
        access(FakeState(granted = true, denied = true, grantedForever = true), log, FakeShell(PrivilegedShell.Kind.ROOT), null).acquire(false)
        assertEquals(listOf("adb:false"), log.calls)
    }

    @Test fun promptingOrderIsRootThenAdbThenNothing() {
        val log = Log(); val state = FakeState()
        val adb = FakeShell(PrivilegedShell.Kind.ADB)
        assertEquals(adb, access(state, log, null, adb).acquire(true))
        assertEquals(listOf("su", "adb:true"), log.calls)
        assertTrue(state.denied); assertFalse(state.granted)
        log.calls.clear()
        assertNull(access(FakeState(), log, null, null).acquire(true))
        assertEquals(listOf("su", "adb:true"), log.calls)
    }

    @Test fun promptedRootReadsTheMagiskPolicyInTheSameSession() {
        val log = Log(); val state = FakeState(denied = true)
        val forever = FakeShell(PrivilegedShell.Kind.ROOT, "policy=2|until=0\n")
        assertEquals(forever, access(state, log, forever, FakeShell(PrivilegedShell.Kind.ADB)).acquire(true))
        assertEquals(listOf("su"), log.calls)
        assertEquals(listOf("magisk --sqlite \"SELECT policy,until FROM policies WHERE uid=10123\""), forever.commands)
        assertTrue(state.granted); assertFalse(state.denied); assertTrue(state.grantedForever)
    }

    @Test fun temporaryOrMissingMagiskPolicyIsNotForever() {
        for (answer in listOf("policy=2|until=1764400000", "policy=1|until=0", "magisk: not found", "")) {
            val state = FakeState()
            sessionOpen = false
            access(state, Log(), FakeShell(PrivilegedShell.Kind.ROOT, answer), null).acquire(true)
            assertTrue(answer, state.granted); assertFalse(answer, state.grantedForever)
        }
    }

    @Test fun magiskPolicyParserAcceptsOnlyAPermanentAllow() {
        assertTrue(MagiskPolicy.isForever("policy=2|until=0"))
        assertTrue(MagiskPolicy.isForever("policy=2\nuntil=0\n"))
        assertFalse(MagiskPolicy.isForever("policy=2|until=5"))
        assertFalse(MagiskPolicy.isForever("until=0"))
    }

    @Test fun ensureRunsOnlyMissingGrantsAndVerifies() {
        val granted = mutableSetOf(Grant.LOCATION)
        val shell = FakeShell(PrivilegedShell.Kind.ADB, onRun = { command ->
            if (command.contains("RECORD_AUDIO")) granted += Grant.MICROPHONE
        })
        val grants = PrivilegedGrants("ru.who.livanplay", { shell }, { it in granted })
        val outcome = grants.ensure(listOf(Grant.LOCATION, Grant.MICROPHONE, Grant.DUMP), mayPrompt = false)
        assertEquals(listOf(
            "pm grant ru.who.livanplay android.permission.RECORD_AUDIO",
            "pm grant ru.who.livanplay android.permission.DUMP",
        ), shell.commands)
        assertEquals(setOf(Grant.LOCATION, Grant.MICROPHONE), outcome.granted)
        assertEquals(setOf(Grant.DUMP), outcome.missing)
        assertEquals(PrivilegedShell.Kind.ADB, outcome.via)
        assertTrue(shell.closed)
    }

    @Test fun nothingMissingNeverAcquiresAShell() {
        var acquired = false
        val grants = PrivilegedGrants("ru.who.livanplay", { acquired = true; null }, { true })
        val outcome = grants.ensure(listOf(Grant.VPN), mayPrompt = true)
        assertTrue(outcome.complete); assertFalse(acquired); assertNull(outcome.via)
    }

    @Test fun noShellLeavesEverythingMissing() {
        val grants = PrivilegedGrants("ru.who.livanplay", { null }, { false })
        val outcome = grants.ensure(listOf(Grant.VPN, Grant.OVERLAY), mayPrompt = false)
        assertEquals(setOf(Grant.VPN, Grant.OVERLAY), outcome.missing)
        assertNull(outcome.via)
    }

    @Test fun commandForEachGrant() {
        val grants = PrivilegedGrants("ru.who.livanplay", { null }, { false })
        assertEquals(2, grants.commands(Grant.LOCATION).size)
        assertEquals("appops set ru.who.livanplay ACTIVATE_VPN allow", grants.commands(Grant.VPN).single())
        assertEquals("appops set ru.who.livanplay WRITE_SETTINGS allow", grants.commands(Grant.WRITE_SETTINGS).single())
        assertEquals("appops set ru.who.livanplay SYSTEM_ALERT_WINDOW allow", grants.commands(Grant.OVERLAY).single())
    }

    @Test fun commandThatChangesNothingStaysMissing() {
        val shell = FakeShell(PrivilegedShell.Kind.ROOT)
        val outcome = PrivilegedGrants("ru.who.livanplay", { shell }, { false }).ensure(listOf(Grant.DUMP), false)
        assertEquals(setOf(Grant.DUMP), outcome.missing)
    }
}
