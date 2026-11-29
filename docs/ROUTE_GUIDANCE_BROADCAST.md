# Route guidance broadcast

LivanPlay publishes the iPhone's CarPlay route guidance as a generic Android broadcast. It is not addressed to any app: any app can receive it, and receivers such as LivanDim adapt to this contract.

## Contract, version 1

- Action: `ru.who.livanplay.ROUTE_GUIDANCE`
- Implicit broadcast: no target package, no permission. Register a receiver **at runtime** with `registerReceiver`. A receiver declared in the manifest does not get implicit broadcasts on Android 8 and later.
- Nothing is sent while CarPlay has no route.
- While a route is live the broadcast is sent at once on every change and repeated every 2 seconds even when nothing changed. Drop the route after 5 seconds of silence.
- `live=false` is sent once when the route ends, and when the CarPlay session ends while a route was shown.
- An unknown number is `-1`; an unknown string is `""`. Receivers decide what to show.
- Changes of distances and times alone are sent at most every 500 ms; a change of maneuver, road or `live` is sent at once.

**Privacy.** The broadcast is unprotected: any app on the head unit can read the current road name, the distances and the ETA without a location permission. It carries no destination address and no coordinates.

| Extra | Type | Meaning |
| --- | --- | --- |
| `version` | int | Contract version, `1`. Always present. |
| `live` | boolean | `false`: there is no route. Always present. The extras below are sent only when `true`. |
| `maneuver` | String | `STRAIGHT`, `LEFT`, `RIGHT`, `SLIGHT_LEFT`, `SLIGHT_RIGHT`, `HARD_LEFT`, `HARD_RIGHT`, `UTURN_LEFT`, `UTURN_RIGHT`, `EXIT_LEFT`, `EXIT_RIGHT`, `FORK_LEFT`, `FORK_RIGHT`, `ENTER_ROUNDABOUT`, `LEAVE_ROUNDABOUT`, `FINISH`, `BOARD_FERRY`, `LEAVE_FERRY` |
| `maneuver_type` | int | Apple's raw RouteGuidanceManeuverType, `-1` if unknown |
| `distance_to_maneuver` | int | Meters to the next maneuver, `-1` if unknown |
| `distance_to_destination` | int | Meters to the destination, `-1` if unknown. There is no fallback to the maneuver distance. |
| `time_to_destination` | int | Seconds to the destination: the iPhone's remaining time, else arrival time minus now, else `-1` |
| `arrival_time` | long | Arrival time in epoch seconds, `-1` if unknown |
| `road` | String | Road after the maneuver, `""` if unknown |
| `driving_side` | int | `0` right-hand traffic, `1` left-hand, `-1` unknown |

CarPlay route guidance carries no speed limit, so the contract has none.

## Minimal receiver

```kotlin
class RouteListener(private val context: Context) {
    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getIntExtra("version", 0) != 1) return
            if (!intent.getBooleanExtra("live", false)) {
                // no route: clear the display
                return
            }
            val maneuver = intent.getStringExtra("maneuver") ?: "STRAIGHT"
            val toManeuver = intent.getIntExtra("distance_to_maneuver", -1)
            val toDestination = intent.getIntExtra("distance_to_destination", -1)
            val seconds = intent.getIntExtra("time_to_destination", -1)
            val road = intent.getStringExtra("road").orEmpty()
            // show it; treat the route as gone after 5 seconds without a broadcast
        }
    }

    fun start() = context.registerReceiver(receiver, IntentFilter("ru.who.livanplay.ROUTE_GUIDANCE"))
    fun stop() = context.unregisterReceiver(receiver)
}
```

Log tag on the LivanPlay side: `LivanPlay-Route` ("route broadcast: live maneuver=… toManeuver=…", "route broadcast: live=false").
