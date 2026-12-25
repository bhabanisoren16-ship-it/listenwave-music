package com.wave.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateCheckTest {
    @Test fun comparesNumberByNumber() {
        assertTrue(UpdateCheck.isNewer("1.10", "1.9"))
        assertTrue(UpdateCheck.isNewer("2.0.1", "2.0"))
        assertFalse(UpdateCheck.isNewer("1.0", "1.0.0"))
        assertFalse(UpdateCheck.isNewer("0.9", "1.0"))
    }

    private val release = Json.parseToJsonElement(
        """
        {"tag_name":"v0.3.0","html_url":"https://github.com/bhabanisoren16-ship-it/add-free-music/releases/tag/v0.3.0","body":"Notes",
         "assets":[
          {"name":"OpenTune-v0.3.0-armeabi-v7a.apk","browser_download_url":"https://x/v7a.apk","size":9000000},
          {"name":"OpenTune-v0.3.0-arm64-v8a.apk","browser_download_url":"https://x/arm64.apk","size":9300000},
          {"name":"OpenTune-v0.3.0-universal.apk","browser_download_url":"https://x/universal.apk","size":11800000},
          {"name":"SHA256SUMS.txt","browser_download_url":"https://x/sums","size":300}
         ]}
        """,
    ).jsonObject

    @Test fun picksTheApkForThePhonesProcessor() {
        val r = UpdateCheck.parse(release, listOf("arm64-v8a", "armeabi-v7a", "armeabi"))!!
        assertEquals("0.3.0", r.version)
        assertEquals("OpenTune-v0.3.0-arm64-v8a.apk", r.apk?.name)
        assertEquals(9_300_000L, r.apk?.bytes)
        assertEquals("SHA256SUMS.txt", r.sums?.name)
        assertEquals("Notes", r.notes)
    }

    @Test fun fallsBackToUniversal() {
        assertEquals("OpenTune-v0.3.0-universal.apk", UpdateCheck.parse(release, listOf("riscv64"))?.apk?.name)
    }

    @Test fun readsTheVersionFromAnApkName() {
        assertEquals("0.5.0", Updater.versionOf("OpenTune-v0.5.0-arm64-v8a.apk"))
        assertEquals("0.4.10", Updater.versionOf("OpenTune-v0.4.10-universal.apk"))
        assertEquals("1.2", Updater.versionOf("OpenTune-v1.2-x86_64.apk"))
        assertEquals("1.2.0", Updater.versionOf("Wave-v1.2.0-arm64-v8a.apk"))
        assertNull(Updater.versionOf("Wave-TV-v1.2.0.apk"))
        assertNull(Updater.versionOf("OpenTune-v0.5.0-arm64-v8a.apk.part"))
        assertNull(Updater.versionOf("notes.txt"))
    }

    @Test fun readsSha256sumOutput() {
        val sums = """
            0f1e2d3c  OpenTune-v0.3.0-arm64-v8a.apk
            aabbccdd *OpenTune-v0.3.0-universal.apk
        """.trimIndent()
        assertEquals("0f1e2d3c", Updater.expectedSum(sums, "OpenTune-v0.3.0-arm64-v8a.apk"))
        assertEquals("aabbccdd", Updater.expectedSum(sums, "OpenTune-v0.3.0-universal.apk"))
        assertNull(Updater.expectedSum(sums, "OpenTune-v0.3.0-x86_64.apk"))
    }

    @Test fun readsTheLatestReleaseFromWhereTheReleasesPageLeads() {
        val r = UpdateCheck.fromPage("https://github.com/bhabanisoren16-ship-it/add-free-music/releases/tag/v1.2.0", listOf("arm64-v8a", "armeabi-v7a"))!!
        assertEquals("1.2.0", r.version)
        assertEquals("Wave-v1.2.0-Android-Phone-64bit-arm64-v8a.apk", r.apk?.name)
        assertEquals("https://github.com/bhabanisoren16-ship-it/add-free-music/releases/download/v1.2.0/Wave-v1.2.0-Android-Phone-64bit-arm64-v8a.apk", r.apk?.url)
        assertEquals("https://github.com/bhabanisoren16-ship-it/add-free-music/releases/download/v1.2.0/SHA256SUMS.txt", r.sums?.url)
        // A processor releases have no APK of their own for gets the universal one.
        assertEquals("Wave-v1.2.0-Android-All-Devices-universal.apk", UpdateCheck.fromPage("https://github.com/bhabanisoren16-ship-it/add-free-music/releases/tag/v1.2.0", listOf("riscv64"))!!.apk?.name)
        // No release yet: the page stays on the release list.
        assertNull(UpdateCheck.fromPage("https://github.com/bhabanisoren16-ship-it/add-free-music/releases", listOf("arm64-v8a")))
        // New repository location derives matching download base too.
        val moved = UpdateCheck.fromPage("https://github.com/bhabanisoren16-ship-it/listenwave-music/releases/tag/v1.2.10", listOf("arm64-v8a"))!!
        assertEquals("https://github.com/bhabanisoren16-ship-it/listenwave-music/releases/download/v1.2.10/Wave-v1.2.10-Android-Phone-64bit-arm64-v8a.apk", moved.apk?.url)
    }

    @Test fun picksNewestNonPrereleaseAndroidFromSiteFeed() {
        val feed = Json.parseToJsonElement(
            """
            [
              {"tag_name":"ios","prerelease":true,"assets":[{"name":"Wave-iOS.ipa","browser_download_url":"https://x/Wave-iOS.ipa","size":1286565}]},
              {"tag_name":"v1.2.10","prerelease":false,"html_url":"https://github.com/bhabanisoren16-ship-it/listenwave-music/releases/tag/v1.2.10","highlights":["Clearer audio"],"assets":[{"name":"Wave-v1.2.10-Android-Phone-64bit-arm64-v8a.apk","browser_download_url":"https://x/10.apk","size":38333472}]},
              {"tag_name":"v1.2.9","prerelease":false,"html_url":"https://github.com/bhabanisoren16-ship-it/listenwave-music/releases/tag/v1.2.9","assets":[{"name":"Wave-v1.2.9-Android-Phone-64bit-arm64-v8a.apk","browser_download_url":"https://x/9.apk","size":38333472}]}
            ]
            """,
        ) as kotlinx.serialization.json.JsonArray
        val picked = UpdateCheck.newestFromFeed(feed, listOf("arm64-v8a"))!!
        assertEquals("1.2.10", picked.version)
        assertEquals("• Clearer audio", picked.notes)
        assertEquals("Wave-v1.2.10-Android-Phone-64bit-arm64-v8a.apk", picked.apk?.name)
    }

    @Test fun formatsNotificationSummaryFromReleaseNotes() {
        val raw = """
            **What's new in Wave v1.2.15**
            - **Auto update alerts**: Sends rich notifications with the latest changes.
            - **Post-update notes**: Opens What's New automatically after updating.
            - Line 3
            - Line 4
            - Line 5
        """.trimIndent()
        assertEquals(
            "- Auto update alerts: Sends rich notifications with the latest changes.\n- Post-update notes: Opens What's New automatically after updating.\n- Line 3\n- Line 4",
            UpdateCheck.notificationSummary(raw),
        )
    }
}
