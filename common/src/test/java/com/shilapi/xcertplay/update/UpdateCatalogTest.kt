package com.shilapi.xcertplay.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29])
class UpdateCatalogTest {
    private val releaseJson = """
        [
          {
            "tag_name": "v0.2.15",
            "draft": true,
            "assets": [
              {"name": "LivanPlay-0.2.15.apk", "browser_download_url": "https://github.com/FurryOneLove/LivanPlay/releases/download/v0.2.15/LivanPlay-0.2.15.apk"},
              {"name": "SHA256SUMS.txt", "browser_download_url": "https://github.com/FurryOneLove/LivanPlay/releases/download/v0.2.15/SHA256SUMS.txt"}
            ]
          },
          {
            "tag_name": "v0.2.14",
            "draft": false,
            "prerelease": false,
            "assets": [
              {"name": "LivanPlay-0.2.14.apk", "browser_download_url": "https://github.com/FurryOneLove/LivanPlay/releases/download/v0.2.14/LivanPlay-0.2.14.apk"},
              {"name": "SHA256SUMS.txt", "browser_download_url": "https://github.com/FurryOneLove/LivanPlay/releases/download/v0.2.14/SHA256SUMS.txt"}
            ]
          }
        ]
    """.trimIndent()

    @Test
    fun skipsDraftsAndReturnsTheFirstPublishedRelease() {
        val release = UpdateCatalog.parse(releaseJson)
        assertEquals("v0.2.14", release?.tagName)
        assertEquals("LivanPlay-0.2.14.apk", release?.apkName)
        assertEquals(
            "https://github.com/FurryOneLove/LivanPlay/releases/download/v0.2.14/LivanPlay-0.2.14.apk",
            release?.apkUrl,
        )
        assertEquals(
            "https://github.com/FurryOneLove/LivanPlay/releases/download/v0.2.14/SHA256SUMS.txt",
            release?.checksumsUrl,
        )
    }

    @Test
    fun returnsNullWithoutAnApkAsset() {
        val json = """
            [
              {"tag_name": "v0.2.14", "draft": false, "assets": [
                {"name": "source.zip", "browser_download_url": "https://example.com/source.zip"}
              ]}
            ]
        """.trimIndent()
        assertNull(UpdateCatalog.parse(json))
    }

    @Test
    fun returnsNullWithoutChecksums() {
        val json = """
            [
              {"tag_name": "v0.2.14", "draft": false, "assets": [
                {"name": "LivanPlay-0.2.14.apk", "browser_download_url": "https://example.com/LivanPlay-0.2.14.apk"}
              ]}
            ]
        """.trimIndent()
        assertNull(UpdateCatalog.parse(json))
    }

    @Test
    fun returnsNullForAnEmptyReleaseList() {
        assertNull(UpdateCatalog.parse("[]"))
    }

    private fun entry(tag: String, preview: Boolean = false): String {
        val apk = "LivanPlay-${tag.drop(1)}.apk"
        val base = "https://github.com/FurryOneLove/LivanPlay/releases/download/$tag"
        return """{"tag_name":"$tag","prerelease":$preview,"assets":[
            {"name":"$apk","browser_download_url":"$base/$apk"},
            {"name":"SHA256SUMS.txt","browser_download_url":"$base/SHA256SUMS.txt"}]}"""
    }

    @Test fun onlyStableCompleteReleasesFromThisRepositoryAreOffered() {
        val json = listOf(entry("v2.0.0", true), entry("v1.0.0-rc1"),
            entry("v1.5.0").replace("SHA256SUMS.txt","partial"),
            entry("v0.9.0"), entry("v0.10.0"), entry("v0.11.0").replace("FurryOneLove", "other"))
        assertEquals("v0.10.0", UpdateCatalog.parse(json.joinToString(",", "[", "]"))?.tagName)
        assertNull(UpdateCatalog.release("v1.0.0/../app"))
        assertNull(UpdateCatalog.parse("[${entry("v0.3.0", true)}]"))
    }

    @Test fun dailyCheckRetriesOfflineAndKeepsOfferUntilNextSuccessfulCheck() {
        val app = org.robolectric.RuntimeEnvironment.getApplication()
        val schedule = UpdateSchedule(app, "0.3.0-diplay0.2.15")
        val now = 100000000L
        assertEquals(true, schedule.due(now))
        schedule.started(now)
        assertEquals(false, schedule.due(now + 899999))
        assertEquals(true, schedule.due(now + 900000))
        schedule.completed(UpdateCatalog.release("v0.4.0"))
        assertEquals(false, schedule.due(now + 86399999))
        assertEquals(true, schedule.due(now + 86400000))
        assertEquals(true, schedule.due(now - 1))
        schedule.started(now + 86400000)
        assertEquals("v0.4.0", UpdateSchedule(app, "0.3.0").cached()?.tagName)
        assertNull(UpdateSchedule(app, "0.4.0-diplay0.2.15").cached())
        schedule.completed(null)
        assertNull(schedule.cached())
    }
}
