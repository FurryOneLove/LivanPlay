package com.shilapi.xcertplay.privileged

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HelperProtocolTest {
    @Test fun jsonRoundTripsEscapesAndNulls() {
        val map = linkedMapOf<String, Any?>("a" to "q\"uo\\te\nline", "b" to 7, "c" to true, "d" to null, "e" to -3L)
        val back = MiniJson.parse(MiniJson.write(map))!!
        assertEquals("q\"uo\\te\nline", back["a"]); assertEquals(7L, back["b"]); assertEquals(true, back["c"])
        assertTrue(back.containsKey("d")); assertNull(back["d"]); assertEquals(-3L, back["e"])
        assertNull(MiniJson.parse("{\"a\":}")); assertNull(MiniJson.parse("[1]")); assertNull(MiniJson.parse("{} x"))
        assertEquals(emptyMap<String, Any?>(), MiniJson.parse("{ }"))
    }

    @Test fun configSurvivesJson() {
        val config = HotspotConfig("Сеть \"1\"", "pass 'word'", 0, 6, false, 4, "api")
        assertEquals(config, HotspotConfig.fromJson(config.toJson()))
        assertNull(HotspotConfig.fromJson("{\"ssid\":\"x\"}"))
    }

    @Test fun commandPutsApkOnClassPathAndQuotesArguments() {
        val command = HelperClient("/data/app/ru.who.livanplay-1/base.apk").command("wifi-ap-restore", "{\"a\":\"it's\"}")
        assertEquals(
            "CLASSPATH='/data/app/ru.who.livanplay-1/base.apk' /system/bin/app_process /system/bin " +
                "com.shilapi.xcertplay.privileged.HelperMain 'wifi-ap-restore' '{\"a\":\"it'\\''s\"}'",
            command,
        )
    }

    @Test fun restoreJsonWithThePasswordGoesThroughAFileNotTheCommandLine() {
        val directory = java.nio.file.Files.createTempDirectory("helper-secret").toFile()
        var seen = ""; var content = ""; var filePath = ""
        val shell = object : PrivilegedShell {
            override val kind = PrivilegedShell.Kind.ROOT
            override fun run(command: String, timeoutMs: Long): PrivilegedShell.Result {
                seen = command
                filePath = Regex("'@([^']+)'").find(command)!!.groupValues[1]
                content = java.io.File(filePath).readText()
                return PrivilegedShell.Result(0, "LP_HELPER {\"ok\":true}")
            }
            override fun close() = Unit
        }
        val json = "{\"ssid\":\"S\",\"passphrase\":\"hunter2hunter2\"}"
        assertTrue(HelperClient("/apk", directory).call(shell, "wifi-ap-restore", json)!!.ok)
        assertFalse(seen.contains("hunter2")); assertEquals(json, content)
        assertFalse(java.io.File(filePath).exists())
        // Without a directory the password is refused rather than put in argv.
        assertNull(HelperClient("/apk").call(shell, "wifi-ap-restore", json))
    }

    @Test fun helperReadsAndDeletesAnArgumentFile() {
        val file = java.io.File.createTempFile("arg", ".json").apply { writeText("{\"x\":1}") }
        assertEquals("{\"x\":1}", HelperMain.argument("@" + file.absolutePath))
        assertFalse(file.exists())
        assertEquals("plain", HelperMain.argument("plain")); assertNull(HelperMain.argument(null))
    }

    @Test fun answerIsTheLastHelperLineAmongNoise() {
        val response = HelperClient.parse("warning: x\nLP_HELPER {\"ok\":false}\nLP_HELPER {\"ok\":true,\"ssid\":\"S\",\"authType\":0}\n")!!
        assertTrue(response.ok); assertEquals("S", response.config()!!.ssid)
        assertNull(HelperClient.parse("no helper line")); assertNull(HelperClient.parse("LP_HELPER nonsense"))
        assertFalse(HelperClient.parse("LP_HELPER {\"error\":\"boom\"}")!!.ok)
    }

    @Test fun hostapdStatusAnswerCarriesFrequencyBssidAndClients() {
        val answer = HelperMain.statusAnswer(HotspotParsersTest.HOSTAPD_STATUS)
        val status = HelperResponse(answer).apStatus()!!
        assertEquals(ApStatus(5180, 36, "02:00:00:00:00:01", "GEELY_000000", 0), status)
        val back = HelperClient.parse("LP_HELPER " + MiniJson.write(answer))!!.apStatus()
        assertEquals(status, back)
        assertFalse(HelperResponse(HelperMain.statusAnswer("Failed to connect to hostapd")).ok)
    }

    @Test fun describeNamesTheTargetOfAReflectiveFailure() {
        val failure = java.lang.reflect.InvocationTargetException(SecurityException("not allowed"))
        assertEquals("java.lang.SecurityException: not allowed", HelperMain.describe(failure))
        assertEquals("java.lang.IllegalStateException: x", HelperMain.describe(IllegalStateException("x")))
    }

    @Test fun packageComesFromTheClassPath() {
        assertEquals("ru.who.livanplay", HelperMain.packageFromClassPath("/data/app/ru.who.livanplay-AbC==/base.apk"))
        assertEquals("ru.who.livanplay.debug", HelperMain.packageFromClassPath("/data/app/ru.who.livanplay.debug-1/base.apk"))
        assertNull(HelperMain.packageFromClassPath("/system/framework/x.jar")); assertNull(HelperMain.packageFromClassPath(null))
    }
}
