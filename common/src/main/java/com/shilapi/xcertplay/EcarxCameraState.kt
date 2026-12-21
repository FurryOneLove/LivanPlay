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
    private var evsEventSeq = 0L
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
        val seqBefore = synchronized(openCameras) { evsEventSeq }
        val readings = EVS_CAMERA_IDS.associateWith { id ->
            runCatching { isOpened.invoke(instance, id) as? Boolean }.getOrNull()
        }
        val changedState: Boolean? = synchronized(openCameras) {
            // If an observer callback updated openCameras while IPC was in flight, do not overwrite it.
            if (evsEventSeq != seqBefore) return
            val before = openCameras.isNotEmpty() || reverseGear
            for ((id, opened) in readings) {
                // Transient IPC/reflection failure (null) must not wipe a known-open camera.
                if (opened == true) openCameras.add(id) else if (opened == false) openCameras.remove(id)
            }
            val after = openCameras.isNotEmpty() || reverseGear
            if (before != after) after else null
        }
        if (changedState != null) notifyChanged(changedState)
    }

    private fun handleObserver(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
        when (method.name) {
            "onEvsCameraOpened", "onEvsCameraClosed" -> {
                val id = (args?.getOrNull(0) as? Int) ?: return null
                val opened = method.name == "onEvsCameraOpened"
                Log.i(TAG, "EVS camera id=$id ${if (opened) "opened" else "closed"}")
                val changedState: Boolean? = synchronized(openCameras) {
                    evsEventSeq += 1
                    val before = openCameras.isNotEmpty() || reverseGear
                    if (opened) openCameras.add(id) else openCameras.remove(id)
                    val after = openCameras.isNotEmpty() || reverseGear
                    if (before != after) after else null
                }
                if (changedState != null) notifyChanged(changedState)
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
        val changedState: Boolean? = synchronized(openCameras) {
            val before = openCameras.isNotEmpty() || reverseGear
            reverseGear = value == GEAR_REVERSE
            Log.i(TAG, "gear selection=$value reverse=$reverseGear")
            val after = openCameras.isNotEmpty() || reverseGear
            if (before != after) after else null
        }
        if (changedState != null) notifyChanged(changedState)
    }

    private fun notifyChanged(state: Boolean = active()) {
        onMain { listeners.toList().forEach { runCatching { it(state) }.onFailure { e -> Log.w(TAG, "listener failed: $e") } } }
    }

    // --- Deferred launches: nothing may raise an activity over an open camera. ---

    private data class LaunchRequest(val app: Context, val intent: Intent, val targets: Set<String>, val id: Long)
    private val latestLaunch = java.util.concurrent.atomic.AtomicLong()
    private var pendingTimer: Runnable? = null
    private val launchWhenClosed: (Boolean) -> Unit = { active ->
        deferredLaunch.onCameraChanged(active)
    }
    private val deferredLaunch: DeferredCameraLaunch<LaunchRequest> by lazy {
        DeferredCameraLaunch(
            isCameraActive = { active() },
            refreshCamera = { refresh() },
            scheduleTimer = { delayMillis, action ->
                lateinit var task: Runnable
                task = Runnable {
                    if (pendingTimer === task) pendingTimer = null
                    action()
                }
                pendingTimer = task
                main.postDelayed(task, delayMillis)
            },
            cancelTimer = {
                pendingTimer?.let(main::removeCallbacks)
                pendingTimer = null
            },
            onSubscribe = { listeners.add(launchWhenClosed) },
            onUnsubscribe = { listeners.remove(launchWhenClosed) },
            isStillAllowed = { request ->
                request.id == latestLaunch.get() &&
                    AutoStart.deferredLaunchAllowed(request.app, request.intent, request.targets)
            },
            launch = { (app, intent) ->
                Log.i(TAG, "camera closed, starting deferred launch ${intent.component?.shortClassName}")
                runCatching { app.startActivity(intent) }
                    .onFailure { Log.w(TAG, "deferred launch failed: $it") }
            },
            onDropped = {
                Log.i(TAG, "camera closed, deferred launch no longer applicable")
            },
        )
    }

    /** Serialize watcher requests with UI launches and the camera return timer. */
    @JvmStatic
    fun launchOrDefer(context: Context, intent: Intent, targetAddress: String? = null) {
        val app = context.applicationContext
        val id = latestLaunch.incrementAndGet()
        val wasActive = isActive(app)
        val queued = Looper.myLooper() != Looper.getMainLooper()
        onMain {
            if (id != latestLaunch.get()) return@onMain
            if (!wasActive && !EcarxCameraPolicy.shouldDeferLaunch(isActive(app))) {
                deferredLaunch.cancel()
                if (queued) {
                    runCatching { context.startActivity(intent) }
                        .onFailure { Log.w(TAG, "queued launch failed", it) }
                } else context.startActivity(intent)
                return@onMain
            }
            val targets = when {
                !intent.getBooleanExtra(AutoStart.EXTRA_AUTO_START, false) -> emptySet()
                intent.action == android.hardware.usb.UsbManager.ACTION_USB_DEVICE_ATTACHED -> emptySet()
                targetAddress != null -> setOf(targetAddress.uppercase())
                else -> AutoStart.bluetoothTargets(app)
            }
            Log.i(TAG, "camera open, deferring launch ${intent.component?.shortClassName}")
            deferredLaunch.defer(LaunchRequest(app, Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), targets, id))
        }
    }
}
