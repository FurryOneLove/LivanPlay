package com.shilapi.xcertplay.connect

import android.content.Context

/**
 * What the auto-start gate remembers between calls. It lives in preferences, not in memory, so a
 * crash loop cannot reset its own budget. [bootCount] is `Settings.Global.BOOT_COUNT` at the last
 * write; [launches] are `elapsedRealtime` values, which only mean something inside one boot.
 */
data class AutoStartState(
    val bootCount: Int = UNKNOWN_BOOT,
    val blockedUsb: Boolean = false,
    val blockedBluetooth: Boolean = false,
    val launches: List<Long> = emptyList(),
    val lastLaunchAt: Long = NEVER,
) {
    fun encode(): String = listOf(
        bootCount, if (blockedUsb) 1 else 0, if (blockedBluetooth) 1 else 0, lastLaunchAt,
        launches.joinToString(","),
    ).joinToString(";")

    companion object {
        const val UNKNOWN_BOOT = -1
        const val NEVER = Long.MIN_VALUE

        fun decode(text: String?): AutoStartState {
            if (text.isNullOrBlank()) return AutoStartState()
            return runCatching {
                val parts = text.split(";")
                AutoStartState(
                    bootCount = parts[0].toInt(),
                    blockedUsb = parts[1] == "1",
                    blockedBluetooth = parts[2] == "1",
                    lastLaunchAt = parts[3].toLong(),
                    launches = parts.getOrNull(4).orEmpty().split(",").filter { it.isNotEmpty() }.map { it.toLong() },
                )
            }.getOrDefault(AutoStartState())
        }
    }
}

interface AutoStartStore {
    fun load(): AutoStartState
    fun save(state: AutoStartState)
}

class InMemoryAutoStartStore(var state: AutoStartState = AutoStartState()) : AutoStartStore {
    override fun load() = state
    override fun save(state: AutoStartState) { this.state = state }
}

/** Committed synchronously: the budget must survive the process dying right after a launch. */
class PrefsAutoStartStore(context: Context) : AutoStartStore {
    private val prefs = context.applicationContext.getSharedPreferences("diplay_auto_start", Context.MODE_PRIVATE)
    override fun load() = AutoStartState.decode(prefs.getString("state", null))
    override fun save(state: AutoStartState) { prefs.edit().putString("state", state.encode()).commit() }
}
