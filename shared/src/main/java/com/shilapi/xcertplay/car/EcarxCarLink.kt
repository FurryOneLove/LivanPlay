package com.shilapi.xcertplay.car

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.util.Log
import dalvik.system.PathClassLoader
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Proxy

/** The two reads this app needs from the car; null when there is no value. Call on [EcarxCarLink.handler]. */
internal interface CarSensors {
    fun value(type: Int): Float?
    fun event(type: Int): Int?
}

/**
 * One connection per process to the head unit's own ECARX car SDK, reached by reflection.
 *
 * The connection is asynchronous. Before `onConnected` the sensor manager answers "no data" for good, so it is
 * looked up only in that callback and dropped in `onDisConnected`. Empty readings never tear the connection
 * down: the SDK holds one signal manager per process, and a new `CarImpl` would get the same one.
 */
internal class EcarxCarLink private constructor(private val app: Context) {
    private val thread = HandlerThread("livanplay-car", Process.THREAD_PRIORITY_BACKGROUND).apply { start() }
    val handler = Handler(thread.looper)

    @Volatile private var sensors: CarSensors? = null
    @Volatile var state = "connecting"
        private set

    // Handler thread only.
    private var car: Any? = null
    private var attempts = 0
    private val connect = Runnable { connectNow() }

    /** The sensors, or null while the car service is not connected. */
    fun sensors(): CarSensors? = sensors

    private fun connectNow() {
        if (sensors != null) return
        try {
            val car = car ?: create().also { car = it }
            car.javaClass.getMethod("connect").invoke(car)
        } catch (error: Throwable) {
            val cause = (error as? InvocationTargetException)?.targetException ?: error
            state = "failed ${cause.javaClass.simpleName}"
            Log.w(TAG, "car connection failed", cause)
            // The SDK is missing or has another shape; asking again cannot change that.
            if (cause is ReflectiveOperationException || cause is LinkageError) return
        }
        // Until onConnected arrives, ask again, less and less often.
        handler.postDelayed(connect, retryDelayMillis(attempts++))
    }

    private fun create(): Any {
        val loader = sdkLoader(app)
        val car = loader.loadClass(CAR_IMPL).getConstructor(Context::class.java).newInstance(app)
        val watcherType = loader.loadClass(CONNECT_WATCHER)
        val watcher = Proxy.newProxyInstance(watcherType.classLoader, arrayOf(watcherType)) { proxy, method, args ->
            when (method.name) {
                "onConnected" -> handler.post { connected(car) }
                "onDisConnected" -> handler.post { disconnected() }
                "hashCode" -> return@newProxyInstance System.identityHashCode(proxy)
                "equals" -> return@newProxyInstance proxy === args?.getOrNull(0)
                "toString" -> return@newProxyInstance "LivanPlayCarWatcher"
            }
            null
        }
        car.javaClass.getMethod("registerConnectWatcher", watcherType).invoke(car, watcher)
        return car
    }

    private fun connected(car: Any) {
        val manager = runCatching { car.javaClass.getMethod("getSensorManager").invoke(car) }
            .onFailure { Log.w(TAG, "no sensor manager", it) }.getOrNull()
        sensors = manager?.let { runCatching { ReflectedSensors(it) }.getOrNull() }
        state = if (sensors != null) "connected" else "connected without sensors"
        attempts = 0
        handler.removeCallbacks(connect)
        Log.i(TAG, "car $state")
    }

    private fun disconnected() {
        sensors = null
        state = "disconnected"
        Log.w(TAG, "car disconnected")
        handler.removeCallbacks(connect)
        handler.postDelayed(connect, retryDelayMillis(attempts++))
    }

    private class ReflectedSensors(private val manager: Any) : CarSensors {
        private val latestValue = manager.javaClass.getMethod("getSensorLatestValue", Int::class.javaPrimitiveType)
        private val sensorEvent = manager.javaClass.getMethod("getSensorEvent", Int::class.javaPrimitiveType)

        override fun value(type: Int): Float? = runCatching { latestValue.invoke(manager, type) as? Float }.getOrNull()
        override fun event(type: Int): Int? = runCatching { sensorEvent.invoke(manager, type) as? Int }.getOrNull()
    }

    companion object {
        private const val TAG = "LivanPlay-Car"
        private const val CAR_IMPL = "com.ecarx.xui.adaptapi.car.impl.CarImpl"
        private const val CONNECT_WATCHER = "com.ecarx.xui.adaptapi.binder.IConnectable\$IConnectWatcher"
        private const val SDK_JARS = "/system/framework/AdapterAPI.jar:/system/framework/AdapterAPIImpl.jar:" +
            "/system/framework/ecarx.jar:/system/framework/ecarxSignalAPI.jar"
        private val RETRY_MILLIS = longArrayOf(3_000L, 5_000L, 10_000L, 30_000L)

        @Volatile private var shared: EcarxCarLink? = null

        /** Starts the connection on first use; later calls return the same one. */
        fun get(context: Context): EcarxCarLink = shared ?: synchronized(this) {
            shared ?: EcarxCarLink(context.applicationContext).also {
                shared = it
                it.handler.post(it.connect)
            }
        }

        internal fun retryDelayMillis(attempt: Int): Long = RETRY_MILLIS[attempt.coerceIn(RETRY_MILLIS.indices)]

        /** The SDK is in the boot class path on IHU601/602; the jars are the fallback for a build where it is not. */
        private fun sdkLoader(context: Context): ClassLoader {
            val own = context.classLoader
            return if (runCatching { own.loadClass(CAR_IMPL) }.isSuccess) own else PathClassLoader(SDK_JARS, own)
        }
    }
}
