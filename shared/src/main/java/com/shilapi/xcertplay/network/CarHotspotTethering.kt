package com.shilapi.xcertplay.network

import android.content.Context
import android.net.ConnectivityManager
import android.os.Bundle
import android.os.ResultReceiver
import android.provider.Settings
import com.shilapi.xcertplay.adb.AdbKeys
import com.shilapi.xcertplay.adb.LocalAdb
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock

/**
 * Uses the car's saved hotspot configuration and never reconfigures it. [enable] starts the hotspot;
 * [disable] stops it and is meant only for a hotspot this app started (see HotspotOwnership).
 */
object CarHotspotTethering {
    private val startupLock = ReentrantLock()
    enum class Result(val diagnostic: String) {
        READY("Car hotspot is on"),
        PERMISSION_REQUIRED("Hotspot control permission is missing"),
        UNSUPPORTED("This firmware does not support automatic hotspot startup"),
        FAILED("The car could not start its hotspot"),
        TIMED_OUT("Timed out waiting for the car hotspot"),
        CANCELLED("Hotspot startup was cancelled"),
    }

    enum class DisableResult(val diagnostic: String) {
        OFF("Car hotspot is off"),
        PERMISSION_REQUIRED("Hotspot control permission is missing"),
        UNSUPPORTED("This firmware does not support stopping the hotspot"),
        FAILED("The car could not stop its hotspot"),
        TIMED_OUT("Timed out waiting for the car hotspot to stop"),
    }

    fun permitted(context: Context): Boolean = Settings.System.canWrite(context)

    /** Blocking. Stops the Wi-Fi tether (type 0) through the hidden connectivity API; needs WRITE_SETTINGS. */
    fun disable(
        context: Context,
        timeoutMillis: Long = 8_000L,
        log: (String) -> Unit = {},
    ): DisableResult = disable(
        timeoutMillis,
        canWrite = { permitted(context) },
        isEnabled = { CarHotspotStatus.isEnabled(context) },
        stop = {
            val manager = context.getSystemService(ConnectivityManager::class.java)
                ?: throw NoSuchMethodException("Connectivity manager unavailable")
            try {
                ConnectivityManager::class.java.getMethod("stopTethering", Int::class.javaPrimitiveType)
                    .invoke(manager, 0)
            } catch (_: NoSuchMethodException) {
                val service = ConnectivityManager::class.java.getDeclaredField("mService")
                    .apply { isAccessible = true }.get(manager)
                    ?: throw NoSuchMethodException("Connectivity service unavailable")
                service.javaClass.getMethod("stopTethering", Int::class.javaPrimitiveType, String::class.java)
                    .invoke(service, 0, context.packageName)
            }
        },
    ).also { log("car hotspot disable: ${it.diagnostic}") }

    internal fun disable(
        timeoutMillis: Long,
        canWrite: () -> Boolean,
        isEnabled: () -> Boolean?,
        stop: () -> Unit,
    ): DisableResult {
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        try {
            if (!startupLock.tryLock(timeoutMillis, TimeUnit.MILLISECONDS)) return DisableResult.TIMED_OUT
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
            return DisableResult.FAILED
        }
        try {
            if (isEnabled() == false) return DisableResult.OFF
            if (!canWrite()) return DisableResult.PERMISSION_REQUIRED
            try {
                stop()
            } catch (error: Exception) {
                val cause = (error as? InvocationTargetException)?.targetException ?: error
                return when {
                    cause is SecurityException -> DisableResult.PERMISSION_REQUIRED
                    error is ReflectiveOperationException && error !is InvocationTargetException -> DisableResult.UNSUPPORTED
                    else -> DisableResult.FAILED
                }
            }
            while (true) {
                if (isEnabled() == false) return DisableResult.OFF
                val remaining = (deadline - System.nanoTime()) / 1_000_000L
                if (remaining <= 0) return DisableResult.TIMED_OUT
                try {
                    Thread.sleep(minOf(250L, remaining))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return DisableResult.FAILED
                }
            }
        } finally {
            startupLock.unlock()
        }
    }

    /** Blocking; serialize startup and connection requests, checking cancellation after acquiring the lock. */
    fun enable(
        context: Context,
        isCancelled: () -> Boolean,
        timeoutMillis: Long = WirelessStartupPolicy.HOTSPOT_READY_MILLIS,
        log: (String) -> Unit,
    ): Result {
        val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
        val observedAdbState = AtomicReference<Boolean?>()
        val startReflection: (ResultReceiver) -> Unit = { receiver ->
            val service = ConnectivityManager::class.java.getDeclaredField("mService")
                .apply { isAccessible = true }
                .get(context.getSystemService(ConnectivityManager::class.java))
                ?: throw NoSuchMethodException("Connectivity service unavailable")
            service.javaClass.getMethod(
                "startTethering", Int::class.javaPrimitiveType, ResultReceiver::class.java,
                Boolean::class.javaPrimitiveType, String::class.java,
            ).invoke(service, 0, receiver, false, context.packageName)
        }
        val startAdb: () -> Boolean = {
            val client = AtomicReference<LocalAdb?>()
            CarHotspotAdbFallback.bounded(deadline, isCancelled,
                abort = { client.get()?.cancelPendingOperations() }) {
                val adb = LocalAdb(AdbKeys.load(context))
                client.set(adb)
                adb.use {
                    if (isCancelled() || Thread.currentThread().isInterrupted || System.nanoTime() >= deadline) false
                    else if (adb.connect(mayAsk = false) != LocalAdb.Access.READY) false
                    else CarHotspotAdbFallback.start(deadline, isCancelled,
                        state = { CarHotspotStatus.isEnabled(context) }, shell = adb::shell, log = log)
                        .also { if (it) observedAdbState.set(true) }
                }
            }
        }
        return enableUntil(
            deadline,
            isCancelled,
            { permitted(context) },
            stateWithAdbObservation({ CarHotspotStatus.isEnabled(context) }, observedAdbState),
            startFallback = startAdb,
            start = startReflection,
        ).also { log("car hotspot auto-enable: ${it.diagnostic}") }
    }

    /** An ADB observation supplements hidden platform status, but never overrides a current off state. */
    internal fun stateWithAdbObservation(
        platformState: () -> Boolean?,
        observation: AtomicReference<Boolean?>,
    ): () -> Boolean? = { platformState() ?: observation.get() }

    internal fun enable(
        timeoutMillis: Long,
        isCancelled: () -> Boolean,
        canWrite: () -> Boolean,
        isEnabled: () -> Boolean?,
        start: (ResultReceiver) -> Unit,
    ): Result = enable(timeoutMillis, isCancelled, canWrite, isEnabled, null, start)

    internal fun enable(
        timeoutMillis: Long,
        isCancelled: () -> Boolean,
        canWrite: () -> Boolean,
        isEnabled: () -> Boolean?,
        startFallback: (() -> Boolean)?,
        start: (ResultReceiver) -> Unit,
    ): Result = enableUntil(System.nanoTime() + timeoutMillis * 1_000_000L,
        isCancelled, canWrite, isEnabled, startFallback, start)

    private fun enableUntil(
        deadline: Long,
        isCancelled: () -> Boolean,
        canWrite: () -> Boolean,
        isEnabled: () -> Boolean?,
        startFallback: (() -> Boolean)?,
        start: (ResultReceiver) -> Unit,
    ): Result {
        fun stopped(): Result? = when {
            isCancelled() || Thread.currentThread().isInterrupted -> Result.CANCELLED
            System.nanoTime() >= deadline -> Result.TIMED_OUT
            else -> null
        }
        while (true) {
            stopped()?.let { return it }
            val remaining = (deadline - System.nanoTime()) / 1_000_000L
            if (remaining <= 0) return Result.TIMED_OUT
            try {
                if (startupLock.tryLock(minOf(250L, remaining), TimeUnit.MILLISECONDS)) break
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return Result.CANCELLED
            }
        }
        try {
            stopped()?.let { return it }
            val initialState = isEnabled()
            stopped()?.let { return it }
            if (initialState == true) return Result.READY
            val permission = canWrite()
            stopped()?.let { return it }
            if (!permission) return Result.PERMISSION_REQUIRED
            fun fallback(): Boolean {
                stopped()?.let { return false }
                return try { startFallback?.invoke() == true } catch (error: Exception) {
                    if (error is InterruptedException) Thread.currentThread().interrupt()
                    false
                }
            }
            val unknown = initialState == null
            if (unknown) {
                if (!fallback()) return stopped() ?: Result.UNSUPPORTED
            }
            val response = AtomicInteger(-1)
            try {
                stopped()?.let { return it }
                if (!unknown) {
                    start(object : ResultReceiver(null) {
                        override fun onReceiveResult(resultCode: Int, resultData: Bundle?) {
                            response.set(resultCode)
                        }
                    })
                }
            } catch (error: Exception) {
                val adbRecovered = ((error is ReflectiveOperationException && error !is InvocationTargetException) ||
                    error is SecurityException ||
                    (error is InvocationTargetException && error.targetException is SecurityException)) &&
                    fallback()
                if (!adbRecovered) {
                    stopped()?.let { return it }
                    return when {
                        error is InvocationTargetException -> if (error.targetException is SecurityException) Result.PERMISSION_REQUIRED else Result.FAILED
                        error is ReflectiveOperationException -> Result.UNSUPPORTED
                        error is SecurityException -> Result.PERMISSION_REQUIRED
                        else -> Result.FAILED
                    }
                }
            }
            while (true) {
                stopped()?.let { return it }
                val enabled = isEnabled()
                stopped()?.let { return it }
                if (enabled == true) return Result.READY
                if (response.get() > 0) return Result.FAILED
                val remainingMillis = (deadline - System.nanoTime()) / 1_000_000L
                if (remainingMillis <= 0) return Result.TIMED_OUT
                try {
                    Thread.sleep(minOf(250L, remainingMillis))
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return Result.CANCELLED
                }
            }
        } finally {
            startupLock.unlock()
        }
    }
}
