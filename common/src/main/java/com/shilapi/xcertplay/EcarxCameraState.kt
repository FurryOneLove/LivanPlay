package com.shilapi.xcertplay

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.shilapi.xcertplay.platform.VehiclePlatform
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/**
 * "The factory camera is on screen" on ECARX IHU601/602, with no compile-time dependency on the
 * vendor jars. They sit in the head unit's BOOTCLASSPATH, so reflection reaches them without
 * `uses-library`. Anywhere else (or if the classes are missing) the state is always false.
 *
 * Primary source: `com.ecarx.xui.adaptapi.evs.EVS` (`IEvsCameraStatusObserver`, camera ids
 * 1 rear, 2 AVM, 3 DVR). Fallback, only when EVS is unavailable: the gear selection property
 * (ASSUMPTION: GEAR_SELECTION 0x11400400 == 2 means reverse on this VHAL; unverified on the car).
 *
 * Listeners are always called on the main thread.
 */
object EcarxCameraState {
    private const val TAG = "LivanPlay-Camera"
    private const val EVS_CLASS = "com.ecarx.xui.adaptapi.evs.EVS"
    private const val EVS_OBSERVER = "com.ecarx.xui.adaptapi.evs.EVS\$IEvsCameraStatusObserver"
    private val EVS_CAMERA_IDS = intArrayOf(1, 2, 3)
    private const val GEAR_SELECTION = 0x11400400
    private const val GEAR_REVERSE = 2

    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<(Boolean) -> Unit>()
    private val openCameras = HashSet<Int>()
    @Volatile private var reverseGear = false
    private var started = false
    private var evs: Any? = null
    private var evsObserver: Any? = null
    private var usingEvs = false

    /** Current state; starts the source on first use. Safe on any thread of a head unit, false elsewhere. */
    @JvmStatic
    fun isActive(context: Context): Boolean {
        if (!VehiclePlatform.isEcarxIhu) return false
        ensureStarted(context.applicationContext)
        return active()
    }

    /** Re-reads the EVS state, in case a callback was missed. */
    fun refresh() {
        if (!started) return
        runCatching { if (usingEvs) syncEvs() }.onFailure { Log.w(TAG, "refresh failed: $it") }
    }

    fun subscribe(context: Context, listener: (Boolean) -> Unit) {
        if (!VehiclePlatform.isEcarxIhu) return
        ensureStarted(context.applicationContext)
        onMain { listeners.add(listener) }
    }

    fun unsubscribe(listener: (Boolean) -> Unit) {
        onMain { listeners.remove(listener) }
    }

    private fun active(): Boolean = synchronized(openCameras) { openCameras.isNotEmpty() } || reverseGear

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else main.post(block)
    }

    @Synchronized
    private fun ensureStarted(app: Context) {
        if (started) return
        started = true
        usingEvs = runCatching { startEvs(app) }
            .onFailure { Log.w(TAG, "EVS unavailable: $it") }
            .getOrDefault(false)
        if (!usingEvs) {
            runCatching { startGearFallback(app) }
                .onFailure { Log.w(TAG, "gear fallback unavailable: $it") }
        }
        Log.i(TAG, "started source=${if (usingEvs) "EVS" else "gear-fallback"} active=${active()}")
    }

    private fun startEvs(app: Context): Boolean {
        val evsClass = Class.forName(EVS_CLASS)
        val observerClass = Class.forName(EVS_OBSERVER)
        val instance = evsClass.getMethod("create", Context::class.java).invoke(null, app) ?: run {
            Log.w(TAG, "EVS.create returned null")
            return false
        }
        val handler = InvocationHandler { proxy, method, args -> handleObserver(proxy, method, args) }
        val observer = Proxy.newProxyInstance(observerClass.classLoader, arrayOf(observerClass), handler)
        val attached = evsClass.getMethod("attachEvsCameraStatusObserver", observerClass)
            .invoke(instance, observer) as? Boolean ?: false
        if (!attached) {
            Log.w(TAG, "attachEvsCameraStatusObserver returned false")
            return false
        }
        evs = instance
        evsObserver = observer
        syncEvs()
        return true
    }

    private fun syncEvs() {
        val instance = evs ?: return
        val isOpened = instance.javaClass.getMethod("isCameraOpened", Int::class.javaPrimitiveType)
        val opened = EVS_CAMERA_IDS.filter { runCatching { isOpened.invoke(instance, it) as? Boolean }.getOrNull() == true }
        val before = active()
        synchronized(openCameras) {
            openCameras.clear()
            openCameras.addAll(opened)
        }
        if (before != active()) notifyChanged()
    }

    private fun handleObserver(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
        when (method.name) {
            "onEvsCameraOpened", "onEvsCameraClosed" -> {
                val id = (args?.getOrNull(0) as? Int) ?: return null
                val opened = method.name == "onEvsCameraOpened"
                Log.i(TAG, "EVS camera id=$id ${if (opened) "opened" else "closed"}")
                val before = active()
                synchronized(openCameras) { if (opened) openCameras.add(id) else openCameras.remove(id) }
                if (before != active()) notifyChanged()
                return null
            }
            "hashCode" -> return System.identityHashCode(proxy)
            "equals" -> return proxy === args?.getOrNull(0)
            "toString" -> return "EcarxCameraObserver"
        }
        return when (method.returnType) {
            java.lang.Boolean.TYPE -> false
            Integer.TYPE -> 0
            else -> null
        }
    }

    private fun startGearFallback(app: Context) {
        val carClass = Class.forName("android.car.Car")
        val connectionClass = Class.forName("android.content.ServiceConnection")
        var car: Any? = null
        val connection = Proxy.newProxyInstance(connectionClass.classLoader, arrayOf(connectionClass)) { proxy, method, args ->
            when (method.name) {
                "onServiceConnected" -> {
                    runCatching { attachGear(carClass, car) }.onFailure { Log.w(TAG, "gear attach failed: $it") }
                    null
                }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.getOrNull(0)
                else -> null
            }
        }
        // ASSUMPTION: on this Android 9 build createCar(Context, ServiceConnection) connects by itself.
        car = carClass.getMethod("createCar", Context::class.java, connectionClass).invoke(null, app, connection)
        Log.i(TAG, "gear fallback: Car created, waiting for service")
    }

    private fun attachGear(carClass: Class<*>, car: Any?) {
        car ?: return
        val manager = carClass.getMethod("getCarManager", String::class.java).invoke(car, "property") ?: return
        val callbackClass = Class.forName("android.car.hardware.property.CarPropertyManager\$CarPropertyEventCallback")
        val callback = Proxy.newProxyInstance(callbackClass.classLoader, arrayOf(callbackClass)) { proxy, method, args ->
            when (method.name) {
                "onChangeEvent" -> {
                    runCatching {
                        val value = args!![0]
                        val v = value.javaClass.getMethod("getValue").invoke(value) as? Int
                        if (v != null) onGear(v)
                    }
                    null
                }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === args?.getOrNull(0)
                else -> null
            }
        }
        manager.javaClass.getMethod(
            "registerCallback", callbackClass, Int::class.javaPrimitiveType, Float::class.javaPrimitiveType,
        ).invoke(manager, callback, GEAR_SELECTION, 5f)
        runCatching {
            val v = manager.javaClass.getMethod("getIntProperty", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
                .invoke(manager, GEAR_SELECTION, 0) as Int
            onGear(v)
        }
        Log.i(TAG, "gear fallback attached")
    }

    private fun onGear(value: Int) {
        val before = active()
        reverseGear = value == GEAR_REVERSE
        Log.i(TAG, "gear selection=$value reverse=$reverseGear")
        if (before != active()) notifyChanged()
    }

    private fun notifyChanged() {
        val state = active()
        onMain { listeners.toList().forEach { runCatching { it(state) }.onFailure { e -> Log.w(TAG, "listener failed: $e") } } }
    }

    // --- Deferred launches: nothing may raise an activity over an open camera. ---

    private var pendingLaunch: Pair<Context, Intent>? = null
    private val launchWhenClosed: (Boolean) -> Unit = { active ->
        main.removeCallbacks(runPending)
        if (!active) main.postDelayed(runPending, EcarxCameraPolicy.RETURN_DELAY_MILLIS)
    }
    private val runPending = Runnable {
        val pending = pendingLaunch ?: return@Runnable
        if (isActive(pending.first)) return@Runnable
        pendingLaunch = null
        unsubscribe(launchWhenClosed)
        // An automatic launch waited for the camera: the toggle or a manual stop may have changed meanwhile.
        if (!AutoStart.deferredLaunchAllowed(pending.first, pending.second)) {
            Log.i(TAG, "camera closed, deferred auto-start dropped (disabled or stopped by the driver)")
            return@Runnable
        }
        Log.i(TAG, "camera closed, starting deferred launch ${pending.second.component?.shortClassName}")
        runCatching { pending.first.startActivity(pending.second) }
            .onFailure { Log.w(TAG, "deferred launch failed: $it") }
    }

    /**
     * Starts [intent] now, or after the camera closes when it is open. Returns true when it was deferred.
     * A later deferred launch replaces an earlier one.
     */
    @JvmStatic
    fun launchOrDefer(context: Context, intent: Intent): Boolean {
        val app = context.applicationContext
        if (!EcarxCameraPolicy.shouldDeferLaunch(isActive(app))) {
            context.startActivity(intent)
            return false
        }
        Log.i(TAG, "camera open, deferring launch ${intent.component?.shortClassName}")
        onMain {
            pendingLaunch = app to intent
            listeners.add(launchWhenClosed)
        }
        return true
    }
}
