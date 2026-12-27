package com.smartledger.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** 仅从用户自有 GitHub 仓库的 latest release 检查和下载更新。 */
object UpdateChecker {
    internal const val MANIFEST_URL =
        "https://github.com/Qiumu0o0/Bsoul/releases/latest/download/update.json"
    internal const val API_URL =
        "https://api.github.com/repos/Qiumu0o0/Bsoul/releases/latest"

    data class UpdateInfo(
        val versionName: String,
        val releaseNotes: String,
        val apkUrl: String
    )

    sealed class CheckResult {
        data class HasUpdate(val info: UpdateInfo) : CheckResult()
        data class UpToDate(val version: String) : CheckResult()
        data class Failed(val message: String) : CheckResult()
    }

    fun currentVersion(context: Context): String =
        context.packageManager.getPackageInfo(context.packageName, 0)
            .versionName.orEmpty().removePrefix("v")

    suspend fun check(context: Context): CheckResult = withContext(Dispatchers.IO) {
        checkVersion(currentVersion(context), ::fetchJson)
    }

    /** 优先读取发布附件，避免所有用户共享 GitHub 匿名 API 的 IP 限额。 */
    internal fun checkVersion(local: String, fetch: (String) -> JSONObject): CheckResult {
        var failure = "网络错误"
        for (url in listOf(MANIFEST_URL, API_URL)) {
            try {
                return parseUpdate(local, fetch(url))
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                failure = error.message ?: "网络错误"
            }
        }
        return CheckResult.Failed(failure)
    }

    private fun fetchJson(url: String): JSONObject {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 10_000
            readTimeout = 10_000
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "Bsoul-Android")
        }
        return try {
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                val body = connection.errorStream?.bufferedReader()?.use { it.readText().take(2048) }.orEmpty()
                throw IOException(httpFailure(code, connection.getHeaderField("X-RateLimit-Remaining"), body))
            }
            connection.inputStream.bufferedReader().use { JSONObject(it.readText()) }
        } finally {
            connection.disconnect()
        }
    }

    internal fun httpFailure(code: Int, remaining: String?, body: String): String = when {
        code == 429 || (code == 403 && (remaining == "0" || body.contains("rate limit", ignoreCase = true))) ->
            "GitHub 更新接口请求限额已用完，请稍后重试或从发布页下载"
        code == 403 -> "更新服务暂时拒绝访问（HTTP 403），请稍后重试或从发布页下载"
        else -> "更新服务返回 HTTP $code"
    }

    private fun parseUpdate(local: String, json: JSONObject): CheckResult {
        val manifest = json.has("versionName")
        val remote = json.getString(if (manifest) "versionName" else "tag_name").removePrefix("v")
        require(remote.matches(Regex("\\d+(\\.\\d+)*"))) { "更新版本信息无效" }
        if (!isNewer(local, remote)) return CheckResult.UpToDate(remote)

        val apkUrl = if (manifest) {
            json.getString("apkUrl")
        } else {
            val assets = json.optJSONArray("assets")
            var found: String? = null
            if (assets != null) {
                for (index in 0 until assets.length()) {
                    val asset = assets.getJSONObject(index)
                    if (asset.optString("name").endsWith(".apk", ignoreCase = true)) {
                        found = asset.getString("browser_download_url")
                        break
                    }
                }
            }
            requireNotNull(found) { "Release 中没有 APK 附件" }
        }
        val url = URL(apkUrl)
        require(url.protocol == "https" && url.host == "github.com" &&
            listOf("/Qiumu0o0/Bsoul/releases/download/", "/zixiwang0o0/Bsoul/releases/download/")
                .any { url.path.startsWith(it, ignoreCase = true) }) { "更新下载地址无效" }
        return CheckResult.HasUpdate(
            UpdateInfo(remote, json.optString(if (manifest) "releaseNotes" else "body").take(600), apkUrl)
        )
    }

    suspend fun download(
        context: Context,
        info: UpdateInfo,
        onProgress: (Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val directory = File(context.cacheDir, "apk").apply { mkdirs() }
            val output = File(directory, "Bsoul-${info.versionName}.apk")
            val connection = (URL(info.apkUrl).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = true
                connectTimeout = 15_000
                readTimeout = 60_000
                setRequestProperty("User-Agent", "Bsoul-Android")
            }
            val total = connection.contentLengthLong
            connection.inputStream.use { input ->
                output.outputStream().use { target ->
                    val buffer = ByteArray(16 * 1024)
                    var downloaded = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        target.write(buffer, 0, count)
                        downloaded += count
                        if (total > 0) onProgress(((downloaded * 100) / total).toInt())
                    }
                }
            }
            connection.disconnect()
            require(output.length() > 0) { "下载文件为空" }
            output
        }
    }

    fun install(context: Context, apk: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
            })
            return false
        }
        val uri = FileProvider.getUriForFile(
            context, "${context.packageName}.fileprovider", apk
        )
        context.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        })
        return true
    }

    private fun isNewer(local: String, remote: String): Boolean {
        val left = local.split('.').map { it.toIntOrNull() ?: 0 }
        val right = remote.split('.').map { it.toIntOrNull() ?: 0 }
        repeat(maxOf(left.size, right.size)) { index ->
            val comparison = right.getOrElse(index) { 0 }
                .compareTo(left.getOrElse(index) { 0 })
            if (comparison != 0) return comparison > 0
        }
        return false
    }
}
