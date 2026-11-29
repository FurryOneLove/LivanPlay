package com.shilapi.xcertplay.privileged

import java.io.File
import java.lang.reflect.Method

/**
 * Runs as root outside the app:
 * `CLASSPATH='<apk>' /system/bin/app_process /system/bin com.shilapi.xcertplay.privileged.HelperMain <op> [arg]`.
 * Prints exactly one line, `LP_HELPER {json}`. Hidden APIs are reached by reflection.
 *
 * Operations: `wifi-ap-get`, `wifi-ap-status [iface]`, `wifi-ap-set-band5`, `wifi-ap-restore <json|@file>`,
 * `usb-default <vid> <pid> [package]`. An argument that starts with `@` names a file whose text is the
 * argument (read once and deleted), so a password never appears in a process list.
 */
object HelperMain {
    const val PREFIX = "LP_HELPER "
    const val CLASS_NAME = "com.shilapi.xcertplay.privileged.HelperMain"
    private const val SOFTAP_CONF = "/data/misc/wifi/softap.conf"
    private const val HOSTAPD_CONF = "/data/vendor/wifi/hostapd/hostapd_ap0.conf"
    private const val DEFAULT_PACKAGE = "ru.who.livanplay"
    private const val HOSTAPD_CLI = "/vendor/bin/hostapd_cli"
    private const val DEFAULT_AP_INTERFACE = "ap0"

    @JvmStatic
    fun main(args: Array<String>) {
        val answer = try {
            run(args.toList())
        } catch (error: Throwable) {
            linkedMapOf<String, Any?>("ok" to false, "error" to "${error.javaClass.simpleName}: ${error.message}")
        }
        println(PREFIX + MiniJson.write(answer))
        System.out.flush()
        System.exit(0)
    }

    internal fun run(args: List<String>): Map<String, Any?> = when (args.firstOrNull()) {
        "wifi-ap-get" -> apGet()
        "wifi-ap-set-band5" -> apSetBand5()
        "wifi-ap-status" -> apStatus(args.getOrNull(1))
        "wifi-ap-restore" -> apRestore(argument(args.getOrNull(1)))
        "usb-default" -> usbDefault(args.getOrNull(1), args.getOrNull(2), args.getOrNull(3))
        else -> fail("unknown operation ${args.firstOrNull()}")
    }

    /** `@path` means: the argument is the content of that file, which is removed after reading. */
    internal fun argument(raw: String?): String? {
        if (raw == null || !raw.startsWith("@")) return raw
        val file = File(raw.substring(1))
        return try {
            file.readText()
        } finally {
            file.delete()
        }
    }

    private fun fail(message: String): Map<String, Any?> = linkedMapOf("ok" to false, "error" to message)

    // ---- Wi-Fi hotspot ----

    private fun apGet(): Map<String, Any?> {
        val config = readConfig() ?: return fail("no hotspot configuration found")
        return linkedMapOf<String, Any?>("ok" to true).apply { putAll(config.toMap()) }
    }

    /** Live state of the running access point from the vendor hostapd; needs root. */
    private fun apStatus(iface: String?): Map<String, Any?> {
        val name = iface?.takeIf { Regex("[A-Za-z0-9_]{1,15}").matches(it) } ?: DEFAULT_AP_INTERFACE
        val output = runCatching {
            val process = ProcessBuilder(HOSTAPD_CLI, "-i", name, "status").redirectErrorStream(true).start()
            val text = process.inputStream.bufferedReader().readText()
            process.waitFor()
            text
        }.getOrElse { return fail("hostapd_cli failed: ${it.javaClass.simpleName}: ${it.message}") }
        return statusAnswer(output)
    }

    internal fun statusAnswer(output: String): Map<String, Any?> {
        val status = HostapdStatusParser.parse(output) ?: return fail("hostapd reported no access point")
        return linkedMapOf(
            "ok" to true, "freq" to status.frequencyMhz, "channel" to status.channel,
            "bssid" to status.bssid, "ssid" to status.ssid, "clients" to status.clients,
        )
    }

    /** Platform API first, then the files the platform and the vendor HAL keep. */
    private fun readConfig(): HotspotConfig? {
        runCatching { readFromApi() }.getOrNull()?.let { return it }
        runCatching { File(SOFTAP_CONF).takeIf { it.canRead() }?.readBytes()?.let(SoftApConfigParser::parse) }
            .getOrNull()?.let { return it }
        return runCatching { File(HOSTAPD_CONF).takeIf { it.canRead() }?.readText()?.let(HostapdConfParser::parse) }.getOrNull()
    }

    private fun wifiService(): Any {
        val binder = serviceBinder("wifi")
        return Class.forName("android.net.wifi.IWifiManager\$Stub")
            .getMethod("asInterface", android.os.IBinder::class.java).invoke(null, binder)
            ?: error("wifi service unavailable")
    }

    private fun serviceBinder(name: String): android.os.IBinder =
        Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
            .invoke(null, name) as? android.os.IBinder ?: error("$name service unavailable")

    private fun apConfiguration(service: Any): android.net.wifi.WifiConfiguration? =
        service.javaClass.getMethod("getWifiApConfiguration").invoke(service) as? android.net.wifi.WifiConfiguration

    private fun readFromApi(): HotspotConfig? {
        val wifi = apConfiguration(wifiService()) ?: return null
        val ssid = wifi.SSID?.takeIf { it.isNotEmpty() } ?: return null
        val auth = when {
            wifi.allowedKeyManagement.get(HotspotConfig.AUTH_WPA2_PSK) -> HotspotConfig.AUTH_WPA2_PSK
            wifi.allowedKeyManagement.get(HotspotConfig.AUTH_WPA_PSK) -> HotspotConfig.AUTH_WPA_PSK
            else -> HotspotConfig.AUTH_NONE
        }
        return HotspotConfig(
            ssid = ssid,
            passphrase = if (auth == HotspotConfig.AUTH_NONE) "" else wifi.preSharedKey,
            band = intField(wifi, "apBand"),
            channel = intField(wifi, "apChannel") ?: 0,
            hidden = wifi.hiddenSSID,
            authType = auth,
            source = "api",
        )
    }

    private fun intField(target: Any, name: String): Int? =
        runCatching { target.javaClass.getField(name).getInt(target) }.getOrNull()

    private fun apSetBand5(): Map<String, Any?> {
        val service = wifiService()
        val current = apConfiguration(service) ?: return fail("hotspot configuration is not readable through the API")
        val previous = readFromApi() ?: return fail("hotspot configuration has no SSID")
        current.javaClass.getField("apBand").setInt(current, HotspotConfig.BAND_5)
        current.javaClass.getField("apChannel").setInt(current, 0)
        val written = writeConfiguration(service, current)
        return linkedMapOf<String, Any?>("ok" to written.ok, "prev" to previous.toJson(), "error" to written.error)
    }

    private fun apRestore(json: String?): Map<String, Any?> {
        val config = json?.let(HotspotConfig::fromJson) ?: return fail("restore needs the configuration JSON")
        val service = wifiService()
        val wifi = android.net.wifi.WifiConfiguration().apply {
            SSID = config.ssid
            hiddenSSID = config.hidden
            if (config.authType != HotspotConfig.AUTH_NONE) {
                allowedKeyManagement.set(config.authType)
                preSharedKey = config.passphrase
            } else {
                allowedKeyManagement.set(android.net.wifi.WifiConfiguration.KeyMgmt.NONE)
            }
        }
        config.band?.let { wifi.javaClass.getField("apBand").setInt(wifi, it) }
        wifi.javaClass.getField("apChannel").setInt(wifi, config.channel)
        val written = writeConfiguration(service, wifi)
        return linkedMapOf("ok" to written.ok, "error" to written.error)
    }

    internal class WriteOutcome(val ok: Boolean, val error: String?)

    /** Android 9 takes a caller package, 8.x does not; uid 0 is accepted under the name "root". */
    private fun writeConfiguration(service: Any, config: android.net.wifi.WifiConfiguration): WriteOutcome {
        val method: Method = service.javaClass.methods.firstOrNull { it.name == "setWifiApConfiguration" }
            ?: return WriteOutcome(false, "setWifiApConfiguration is missing")
        val reasons = mutableListOf<String>()
        if (method.parameterTypes.size == 1) {
            return try {
                val ok = method.invoke(service, config).let { it !is Boolean || it }
                WriteOutcome(ok, if (ok) null else "setWifiApConfiguration returned false")
            } catch (failure: Throwable) {
                WriteOutcome(false, describe(failure))
            }
        }
        for (pkg in listOf("root", "com.android.shell", "android")) {
            try {
                val result = method.invoke(service, config, pkg)
                if (result == true || (result == null && method.returnType == Void.TYPE)) return WriteOutcome(true, null)
                reasons += "$pkg: returned $result"
            } catch (failure: Throwable) {
                reasons += "$pkg: ${describe(failure)}"
            }
        }
        return WriteOutcome(false, "setWifiApConfiguration was refused (${reasons.joinToString("; ")})")
    }

    /** The exception behind a reflective call: class and message of the target, not of the wrapper. */
    internal fun describe(failure: Throwable): String {
        val cause = (failure as? java.lang.reflect.InvocationTargetException)?.targetException ?: failure
        return "${cause.javaClass.name}: ${cause.message}"
    }

    // ---- USB default app ----

    private fun usbDefault(vid: String?, pid: String?, packageArg: String?): Map<String, Any?> {
        val vendor = vid?.toIntOrNull() ?: return fail("usb-default needs a vendor id")
        val product = pid?.toIntOrNull() ?: return fail("usb-default needs a product id")
        val pkg = packageArg ?: packageFromClassPath() ?: DEFAULT_PACKAGE
        val uid = runCatching { android.system.Os.stat("/data/data/$pkg").st_uid }.getOrNull()
            ?: return fail("package $pkg has no data directory")
        val usb = Class.forName("android.hardware.usb.IUsbManager\$Stub")
            .getMethod("asInterface", android.os.IBinder::class.java).invoke(null, serviceBinder("usb"))
            ?: return fail("usb service unavailable")
        val bundle = android.os.Bundle()
        usb.javaClass.getMethod("getDeviceList", android.os.Bundle::class.java).invoke(usb, bundle)
        val device = bundle.keySet().mapNotNull { bundle.get(it) as? android.hardware.usb.UsbDevice }
            .firstOrNull { it.vendorId == vendor && it.productId == product } ?: return fail("device not attached")
        usb.javaClass.getMethod("setDevicePackage", android.hardware.usb.UsbDevice::class.java,
            String::class.java, Int::class.javaPrimitiveType).invoke(usb, device, pkg, 0)
        usb.javaClass.getMethod("grantDevicePermission", android.hardware.usb.UsbDevice::class.java,
            Int::class.javaPrimitiveType).invoke(usb, device, uid)
        return linkedMapOf("ok" to true, "package" to pkg, "uid" to uid)
    }

    /** `/data/app/<package>-<hash>/base.apk` carries the package name of the app that started us. */
    internal fun packageFromClassPath(classPath: String? = System.getenv("CLASSPATH")): String? {
        val name = classPath?.substringAfter("/data/app/", "")?.substringBefore('/')?.substringBefore('-') ?: return null
        return name.takeIf { it.contains('.') }
    }
}
