package com.shilapi.xcertplay.update

import android.content.Context

/** Share the check window across activity recreation and process restarts. */
internal class UpdateSchedule(context: Context, private val installed: String) {
    private val prefs = context.getSharedPreferences("livanplay_updates", Context.MODE_PRIVATE)

    fun cached(): UpdateRelease? = UpdateCatalog.release(prefs.getString("tag", null).orEmpty())
        ?.takeIf { UpdateVersion.isNewer(it.tagName, installed) }

    fun due(now: Long): Boolean {
        if (prefs.getString("version", null) != installed) return true
        val last = prefs.getLong("last", 0)
        val interval = if (prefs.getBoolean("success", false)) 86_400_000L else 900_000L
        return now < last || now - last >= interval
    }

    fun started(now: Long) {
        prefs.edit().putString("version", installed).putLong("last", now)
            .putBoolean("success", false).apply()
    }

    fun completed(release: UpdateRelease?) {
        prefs.edit().putString("tag", release?.tagName).putBoolean("success", true).apply()
    }
}
