package com.shilapi.xcertplay.privileged

/** Quoting, exit-status markers and the fixed command lines the helper is allowed to run. */
internal object PrivilegedCommands {
    private val PACKAGE = Regex("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+")
    private val NAME = Regex("[A-Za-z0-9_.]+")

    fun quote(value: String): String = "'" + value.replace("'", "'\\''") + "'"

    fun marker(nonce: String, sequence: Int): String = "__LVP_${nonce}_${sequence}_"

    /**
     * One line that runs [command] with a time limit, merges stderr, closes stdin and ends with a line
     * `<marker><exit status>`. Works both fed to a `su` session and as an ADB `shell:` command.
     */
    fun wrapped(command: String, timeoutMs: Long, marker: String): String {
        require(marker.matches(Regex("[A-Za-z0-9_]+")))
        val seconds = ((timeoutMs + 999) / 1000).coerceAtLeast(1)
        return "timeout $seconds sh -c ${quote(command)} 2>&1 </dev/null; printf '\\n$marker%s\\n' \"\$?\""
    }

    /** Splits [raw] into the output before the marker line and the exit status, or null if it never came. */
    fun parse(raw: String, marker: String): PrivilegedShell.Result? {
        val lines = raw.lines()
        for (index in lines.indices.reversed()) {
            val line = lines[index]
            if (!line.startsWith(marker)) continue
            val exit = line.substring(marker.length).trim().toIntOrNull() ?: continue
            return PrivilegedShell.Result(exit, lines.subList(0, index).joinToString("\n").trim())
        }
        return null
    }

    fun grantPermission(packageName: String, permission: String): String {
        require(PACKAGE.matches(packageName)) { "bad package" }
        require(NAME.matches(permission)) { "bad permission" }
        return "pm grant $packageName $permission"
    }

    fun appOpsAllow(packageName: String, operation: String): String {
        require(PACKAGE.matches(packageName)) { "bad package" }
        require(operation.matches(Regex("[A-Z][A-Z0-9_]*"))) { "bad operation" }
        return "appops set $packageName $operation allow"
    }

    /**
     * Turns an accessibility service on without replacing the services already enabled: reads the list,
     * appends [packageName]/[serviceClass] once and switches accessibility on. Same script as the
     * explicit USB setup in the app, so both paths leave the same result.
     */
    fun enableAccessibilityService(packageName: String, serviceClass: String): String {
        require(PACKAGE.matches(packageName)) { "bad package" }
        require(PACKAGE.matches(serviceClass)) { "bad service" }
        val service = quote("$packageName/$serviceClass")
        return """current=${'$'}(settings get secure enabled_accessibility_services) || exit 1;
            case "${'$'}current" in null|"") current="";; esac;
            case "${'$'}current" in *[!a-zA-Z0-9_./:${'$'}]*) exit 1;; esac;
            service=$service;
            case ":${'$'}current:" in *":${'$'}service:"*) ;; *)
                if [ -n "${'$'}current" ]; then current="${'$'}current:${'$'}service"; else current="${'$'}service"; fi;;
            esac;
            settings put secure enabled_accessibility_services "${'$'}current" &&
            settings put secure accessibility_enabled 1""".trimIndent().replace("\n", " ")
    }

    fun disableUserPackage(packageName: String): String {
        require(PACKAGE.matches(packageName)) { "bad package" }
        return "pm disable-user --user 0 $packageName"
    }

    /** With [asShellUid] the command runs as uid 2000 (shell) from inside a root session. */
    fun setInstaller(packageName: String, installer: String, asShellUid: Boolean): String {
        require(PACKAGE.matches(packageName)) { "bad package" }
        require(PACKAGE.matches(installer)) { "bad installer" }
        val command = "pm set-installer $packageName $installer"
        return if (asShellUid) "su 2000 -c ${quote(command)}" else command
    }
}
