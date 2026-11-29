package com.shilapi.xcertplay.privileged

import java.io.File

/** One answer of [HelperMain]: the single `LP_HELPER {json}` line it prints. */
class HelperResponse(val values: Map<String, Any?>) {
    val ok: Boolean get() = values["ok"] == true
    val error: String? get() = values["error"] as? String

    /** The hotspot configuration the answer carries, if any. */
    fun config(): HotspotConfig? = HotspotConfig.fromMap(values)

    /** The configuration that was replaced, as JSON, for `wifi-ap-restore`. */
    fun previousJson(): String? = values["prev"] as? String

    /** The live access point of `wifi-ap-status`, if the answer carries one. */
    fun apStatus(): ApStatus? {
        if (!ok) return null
        fun int(key: String) = (values[key] as? Number)?.toInt()
        return ApStatus(int("freq"), int("channel"), values["bssid"] as? String, values["ssid"] as? String, int("clients"))
    }
}

/**
 * Runs [HelperMain] through a root shell with the app's APK on the class path. An argument that
 * carries a password is not put on the command line (any process can list it): it goes into a file
 * only the app and root can read, in [secretDirectory], and the helper reads and deletes it.
 */
class HelperClient(private val apkPath: String, private val secretDirectory: File? = null) {
    internal fun command(op: String, arg: String?): String = buildString {
        append("CLASSPATH=").append(PrivilegedCommands.quote(apkPath))
        append(" /system/bin/app_process /system/bin ").append(HelperMain.CLASS_NAME)
        append(' ').append(PrivilegedCommands.quote(op))
        if (arg != null) append(' ').append(PrivilegedCommands.quote(arg))
    }

    /** Null when the shell failed or printed no helper line. */
    fun call(shell: PrivilegedShell, op: String, arg: String? = null, timeoutMs: Long = TIMEOUT_MS): HelperResponse? {
        val secret = arg != null && op in SECRET_OPERATIONS
        val file = if (secret) writeSecret(arg!!) else null
        if (secret && file == null) return null // never fall back to a command line that shows the password
        try {
            val result = shell.run(command(op, if (file != null) "@" + file.absolutePath else arg), timeoutMs)
            return parse(result.output)
        } finally {
            file?.delete()
        }
    }

    private fun writeSecret(text: String): File? {
        val directory = secretDirectory ?: return null
        return runCatching {
            directory.mkdirs()
            File.createTempFile("helper-", ".arg", directory).also { file ->
                // Owner only, before any content is written.
                file.setReadable(false, false); file.setWritable(false, false)
                file.setReadable(true, true); file.setWritable(true, true)
                file.writeText(text)
            }
        }.getOrNull()
    }

    companion object {
        const val TIMEOUT_MS = 20_000L
        internal val SECRET_OPERATIONS = setOf("wifi-ap-restore")

        fun parse(output: String): HelperResponse? {
            val line = output.lineSequence().map { it.trim() }.lastOrNull { it.startsWith(HelperMain.PREFIX) } ?: return null
            val json = line.removePrefix(HelperMain.PREFIX).trim()
            return MiniJson.parse(json)?.let(::HelperResponse)
        }
    }
}
