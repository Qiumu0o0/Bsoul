package com.smartledger.util

import java.io.IOException
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class UpdateCheckerTest {
    private val apk = "https://github.com/Qiumu0o0/Bsoul/releases/download/v1.0.37/app-release.apk"

    private fun manifest(version: String = "1.0.37") = JSONObject()
        .put("versionName", version)
        .put("releaseNotes", "更新说明")
        .put("apkUrl", apk)

    private fun api() = JSONObject("""{
        "tag_name": "v1.0.37", "body": "更新说明",
        "assets": [{"name": "app-release.apk", "browser_download_url": "$apk"}]
    }""")

    @Test fun manifestWorksWithoutCallingRateLimitedApi() {
        val requested = mutableListOf<String>()
        val result = UpdateChecker.checkVersion("1.0.36") { url ->
            requested += url
            if (url == UpdateChecker.API_URL) throw IOException("HTTP 403")
            manifest()
        }
        assertEquals(listOf(UpdateChecker.MANIFEST_URL), requested)
        val info = (result as UpdateChecker.CheckResult.HasUpdate).info
        assertEquals("1.0.37", info.versionName)
        assertEquals(apk, info.apkUrl)
    }

    @Test fun missingManifestFallsBackToReleaseApi() {
        val requested = mutableListOf<String>()
        val result = UpdateChecker.checkVersion("1.0.36") { url ->
            requested += url
            if (url == UpdateChecker.MANIFEST_URL) throw IOException("HTTP 404")
            api()
        }
        assertEquals(listOf(UpdateChecker.MANIFEST_URL, UpdateChecker.API_URL), requested)
        assertTrue(result is UpdateChecker.CheckResult.HasUpdate)
    }

    @Test fun brokenManifestFallsBackToApi() {
        val result = UpdateChecker.checkVersion("1.0.36") { url ->
            if (url == UpdateChecker.MANIFEST_URL) JSONObject().put("versionName", "invalid") else api()
        }
        assertTrue(result is UpdateChecker.CheckResult.HasUpdate)
    }

    @Test fun sameOrOlderReleaseDoesNotOfferDowngrade() {
        for (remote in listOf("1.0.37", "1.0.36")) {
            assertTrue(UpdateChecker.checkVersion("1.0.37") { manifest(remote) }
                is UpdateChecker.CheckResult.UpToDate)
        }
    }

    @Test fun versionsAreComparedNumerically() {
        assertTrue(UpdateChecker.checkVersion("1.0.9") { manifest("v1.0.10") }
            is UpdateChecker.CheckResult.HasUpdate)
    }

    @Test fun bothSourcesFailReturnsFailureInsteadOfUpToDate() {
        val message = UpdateChecker.httpFailure(403, "0", "rate limit exceeded")
        val result = UpdateChecker.checkVersion("1.0.36") { throw IOException(message) }
        assertEquals(message, (result as UpdateChecker.CheckResult.Failed).message)
        assertTrue(message.contains("请求限额"))
    }

    @Test fun generic403DoesNotClaimRateLimiting() {
        assertFalse(UpdateChecker.httpFailure(403, null, "Forbidden").contains("请求限额"))
        assertTrue(UpdateChecker.httpFailure(429, null, "").contains("请求限额"))
    }

    @Test fun unrelatedDownloadHostIsRejected() {
        val result = UpdateChecker.checkVersion("1.0.36") {
            manifest().put("apkUrl", "https://example.com/update.apk")
        }
        assertTrue(result is UpdateChecker.CheckResult.Failed)
    }

    @Test fun newReleaseWithoutApkFails() {
        val result = UpdateChecker.checkVersion("1.0.36") { api().put("assets", org.json.JSONArray()) }
        assertTrue(result is UpdateChecker.CheckResult.Failed)
    }
}
