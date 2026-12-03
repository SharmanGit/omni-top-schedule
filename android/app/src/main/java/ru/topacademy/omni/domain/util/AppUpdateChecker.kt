package ru.topacademy.omni.domain.util

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class AppUpdateInfo(
    val latestVersion: String,
    val downloadUrl: String
)

object AppUpdateChecker {

    private const val RELEASES_URL =
        "https://api.github.com/repos/SharmanGit/omni-top-schedule/releases/latest"

    fun getCurrentVersionName(context: Context): String {
        return try {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "2.0.0"
        } catch (_: Exception) {
            "2.0.0"
        }
    }

    suspend fun checkLatestRelease(currentVersion: String): Result<AppUpdateInfo?> = withContext(Dispatchers.IO) {
        try {
            val client = OkHttpClient.Builder()
                .connectTimeout(15, TimeUnit.SECONDS)
                .readTimeout(15, TimeUnit.SECONDS)
                .followRedirects(true)
                .build()

            val request = Request.Builder()
                .url(RELEASES_URL)
                .header("Accept", "application/vnd.github.v3+json")
                .header("User-Agent", "OmniTOP-Android/$currentVersion")
                .build()

            client.newCall(request).execute().use { response ->
                if (response.code == 404) {
                    return@withContext Result.success(null)
                }
                if (!response.isSuccessful) {
                    return@withContext Result.failure(Exception("Ошибка HTTP ${response.code}"))
                }

                val jsonStr = response.body?.string() ?: ""
                val json = JSONObject(jsonStr)
                val tagName = json.optString("tag_name", "").removePrefix("v").trim()
                val htmlUrl = json.optString(
                    "html_url",
                    "https://github.com/SharmanGit/omni-top-schedule/releases/latest"
                )
                var downloadUrl = htmlUrl
                val assets = json.optJSONArray("assets")
                if (assets != null) {
                    for (i in 0 until assets.length()) {
                        val asset = assets.getJSONObject(i)
                        val name = asset.optString("name", "")
                        if (name.endsWith(".apk", ignoreCase = true)) {
                            downloadUrl = asset.optString("browser_download_url", htmlUrl)
                            break
                        }
                    }
                }

                if (tagName.isNotEmpty() && isNewerVersion(currentVersion, tagName)) {
                    Result.success(AppUpdateInfo(latestVersion = tagName, downloadUrl = downloadUrl))
                } else {
                    Result.success(null)
                }
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun isNewerVersion(current: String, latest: String): Boolean {
        val curParts = current.removePrefix("v").split("-")[0].split(".").mapNotNull { it.toIntOrNull() }
        val newParts = latest.removePrefix("v").split("-")[0].split(".").mapNotNull { it.toIntOrNull() }
        val maxLen = maxOf(curParts.size, newParts.size)
        for (i in 0 until maxLen) {
            val n = newParts.getOrElse(i) { 0 }
            val c = curParts.getOrElse(i) { 0 }
            if (n > c) return true
            if (n < c) return false
        }
        return false
    }
}
