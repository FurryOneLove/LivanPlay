package com.shilapi.xcertplay.privileged

import android.os.IBinder
import android.os.ParcelFileDescriptor

/**
 * Reads the wifi service's own dump through its binder, so the app needs the DUMP permission
 * (granted by [PrivilegedGrants]) but no root and no shell in the session.
 */
object WifiDumpReader {
    private const val READ_TIMEOUT_MS = 3_000L

    /** The raw dump, or null when the service, the permission or the pipe is not available. */
    fun read(): String? = runCatching {
        val binder = Class.forName("android.os.ServiceManager").getMethod("getService", String::class.java)
            .invoke(null, "wifi") as? IBinder ?: return null
        dump(binder)
    }.getOrNull()

    internal fun dump(binder: IBinder): String? {
        val pipe = ParcelFileDescriptor.createPipe()
        val reader = pipe[0]
        val writer = pipe[1]
        val collected = StringBuffer()
        val thread = Thread({
            runCatching { ParcelFileDescriptor.AutoCloseInputStream(reader).bufferedReader().use { collected.append(it.readText()) } }
        }, "wifi-dump-reader").apply { isDaemon = true; start() }
        try {
            binder.dump(writer.fileDescriptor, emptyArray())
        } catch (_: Exception) {
            return null
        } finally {
            runCatching { writer.close() }
        }
        thread.join(READ_TIMEOUT_MS)
        if (thread.isAlive) runCatching { reader.close() }
        return collected.toString().takeIf { it.isNotBlank() }
    }

    /** The soft AP section of the dump, or null. */
    fun softAp(iface: String? = null): SoftApDump? = read()?.let { SoftApDumpParser.parse(it, iface) }

    /**
     * Live frequency of the soft AP on [iface] in MHz. When [expectedSsid] is given, a dump that
     * names another network is not trusted.
     */
    fun frequencyMhz(iface: String, expectedSsid: String?): Int? {
        val dump = softAp(iface) ?: return null
        if (expectedSsid != null && dump.ssid != null && dump.ssid != expectedSsid) return null
        return dump.frequencyMhz
    }
}
