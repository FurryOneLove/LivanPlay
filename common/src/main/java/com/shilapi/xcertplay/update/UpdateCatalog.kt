package com.shilapi.xcertplay.update

import org.json.JSONArray

/** The published release that a newer build can be downloaded from. */
internal data class UpdateRelease(
    val tagName: String,
    val apkName: String,
    val apkUrl: String,
    val checksumsUrl: String,
)

internal object UpdateCatalog {
    internal const val CHECKSUMS_FILE = "SHA256SUMS.txt"

    private val stableTag = Regex("v[0-9]{1,6}\\.[0-9]{1,6}\\.[0-9]{1,6}")

    // Reconstruct URLs from a validated tag, including when restoring a cached offer offline.
    fun release(tag: String): UpdateRelease? {
        if (!stableTag.matches(tag)) return null
        val base = "https://github.com/FurryOneLove/LivanPlay/releases/download/$tag"
        val apk = "LivanPlay-${tag.drop(1)}.apk"
        return UpdateRelease(tag, apk, "$base/$apk", "$base/$CHECKSUMS_FILE")
    }

    /** Ignore drafts, previews and incomplete releases, regardless of GitHub publication order. */
    fun parse(json: String): UpdateRelease? {
        val releases = JSONArray(json)
        var newest: UpdateRelease? = null
        for (index in 0 until releases.length()) {
            val item = releases.optJSONObject(index) ?: continue
            if (item.optBoolean("draft") || item.optBoolean("prerelease")) continue
            val candidate = release(item.optString("tag_name")) ?: continue
            val assets = item.optJSONArray("assets") ?: continue
            fun hasAsset(name: String, url: String) = (0 until assets.length()).any { i ->
                val asset = assets.optJSONObject(i)
                asset?.optString("name") == name && asset.optString("browser_download_url") == url
            }
            if (!hasAsset(candidate.apkName, candidate.apkUrl) ||
                !hasAsset(CHECKSUMS_FILE, candidate.checksumsUrl)) continue
            if (newest == null || UpdateVersion.isNewer(candidate.tagName, newest.tagName)) newest = candidate
        }
        return newest
    }
}
