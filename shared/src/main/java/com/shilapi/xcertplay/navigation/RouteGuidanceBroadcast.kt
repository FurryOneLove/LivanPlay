package com.shilapi.xcertplay.navigation

import android.content.Context
import android.content.Intent
import android.util.Log
import com.shilapi.xcertplay.iap2.wire.Iap2Frame
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/** What goes out on the route broadcast; the sender turns it into an Intent. */
internal sealed interface RouteGuidanceEvent {
    data class Live(val message: RouteGuidanceMessage) : RouteGuidanceEvent
    data object Clear : RouteGuidanceEvent
}

/**
 * The route logic without Android: keeps the CarPlay route and decides what to emit and when.
 * A live route is emitted at once on a maneuver, road or live change (changes of distances and times at most every
 * [DISTANCE_THROTTLE_MILLIS]) and repeated every [REPEAT_MILLIS]; the end of a route emits one
 * [RouteGuidanceEvent.Clear]. Worker thread only.
 */
internal class RouteGuidanceOutput(
    private val emit: (RouteGuidanceEvent) -> Unit,
    private val log: (String) -> Unit = {},
) {
    private val route = RouteGuidanceState()
    private var shown: RouteGuidanceMessage? = null
    private var shownAtMillis = 0L

    /** True when the route changed and a tick is due. */
    fun accept(messageId: Int, payload: ByteArray): Boolean =
        runCatching { route.accept(messageId, payload) }.getOrNull().let { it == null || it != RouteGuidanceChange.NONE }

    fun clearRoute() { route.clear() }

    fun tick(elapsedMillis: Long, epochSeconds: Long) {
        val message = route.current()?.let { RouteGuidanceMessage.from(it, epochSeconds) }
        if (message == null) {
            if (shown != null) {
                shown = null
                log("route broadcast: live=false")
                emit(RouteGuidanceEvent.Clear)
            }
            return
        }
        if (message == shown && elapsedMillis - shownAtMillis < REPEAT_MILLIS) return
        // Distances and times change ~18 times a second; hold them back, the next tick sends the latest.
        if (shown != null && message.sameExceptDistances(shown!!) && elapsedMillis - shownAtMillis < DISTANCE_THROTTLE_MILLIS) return
        if (shown == null) log("route broadcast: live maneuver=${message.maneuver} toManeuver=${message.distanceToManeuver}")
        shown = message
        shownAtMillis = elapsedMillis
        emit(RouteGuidanceEvent.Live(message))
    }

    private fun RouteGuidanceMessage.sameExceptDistances(other: RouteGuidanceMessage) =
        copy(
            distanceToManeuver = other.distanceToManeuver,
            distanceToDestination = other.distanceToDestination,
            timeToDestination = other.timeToDestination,
            arrivalTime = other.arrivalTime,
        ) == other

    companion object {
        const val REPEAT_MILLIS = 2_000L
        const val DISTANCE_THROTTLE_MILLIS = 500L
    }
}

/**
 * Publishes the iPhone's route guidance as a generic implicit broadcast any app can receive at runtime
 * (contract: docs/ROUTE_GUIDANCE_BROADCAST.md). It is addressed to nobody: no package, no permission.
 * Nothing is sent while CarPlay has no route.
 */
object RouteGuidanceBroadcast {
    const val ACTION = "ru.who.livanplay.ROUTE_GUIDANCE"
    const val VERSION = 1

    private const val TAG = "LivanPlay-Route"
    private const val TICK_MILLIS = 1_000L

    private val worker: ScheduledExecutorService = Executors.newSingleThreadScheduledExecutor { task ->
        Thread(task, "route-guidance-broadcast").apply { isDaemon = true }
    }

    // Worker thread only.
    private var context: Context? = null
    private var ticker: ScheduledFuture<*>? = null
    private val output = RouteGuidanceOutput(
        emit = { event -> context?.let { send(it, event) } },
        log = { Log.i(TAG, it) },
    )

    /** A CarPlay session is starting; safe to call again. */
    internal fun start(context: Context) {
        val app = context.applicationContext
        worker.execute {
            this.context = app
            if (ticker != null) return@execute
            ticker = worker.scheduleWithFixedDelay(::tick, TICK_MILLIS, TICK_MILLIS, TimeUnit.MILLISECONDS)
        }
    }

    internal fun onFrame(frame: Iap2Frame) {
        if (frame.messageId != RouteGuidanceState.ROUTE_GUIDANCE_UPDATE &&
            frame.messageId != RouteGuidanceState.ROUTE_GUIDANCE_MANEUVER_UPDATE) return
        worker.execute { if (output.accept(frame.messageId, frame.payload)) tick() }
    }

    /** The session ended: tell receivers the route is gone. */
    internal fun end() {
        worker.execute {
            ticker?.cancel(false)
            ticker = null
            output.clearRoute()
            tick()
        }
    }

    private fun tick() = output.tick(android.os.SystemClock.elapsedRealtime(), System.currentTimeMillis() / 1000)

    private fun send(context: Context, event: RouteGuidanceEvent) {
        val intent = Intent(ACTION).putExtra("version", VERSION)
        when (event) {
            RouteGuidanceEvent.Clear -> intent.putExtra("live", false)
            is RouteGuidanceEvent.Live -> with(event.message) {
                intent.putExtra("live", true)
                    .putExtra("maneuver", maneuver)
                    .putExtra("maneuver_type", maneuverType)
                    .putExtra("distance_to_maneuver", distanceToManeuver)
                    .putExtra("distance_to_destination", distanceToDestination)
                    .putExtra("time_to_destination", timeToDestination)
                    .putExtra("arrival_time", arrivalTime)
                    .putExtra("road", road)
                    .putExtra("driving_side", drivingSide)
            }
        }
        runCatching { context.sendBroadcast(intent) }
            .onFailure { Log.w(TAG, "route broadcast failed", it) }
    }
}
