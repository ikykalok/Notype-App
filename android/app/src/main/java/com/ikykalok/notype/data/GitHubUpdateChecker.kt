package com.ikykalok.notype.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

data class UpdateCheckResult(
    val currentVersion: String,
    val latestVersion: String,
    val hasUpdate: Boolean,
    val releaseTitle: String,
    val releaseNotes: String,
    val releasePageUrl: String,
    val apkDownloadUrl: String?
)

/**
 * Privacy-first on-demand GitHub Releases checker (no background telemetry).
 */
object GitHubUpdateChecker {
    private const val LATEST_RELEASE_API = "https://api.github.com/repos/ikykalok/Notype-App/releases/latest"
    private const val RELEASES_PAGE = "https://github.com/ikykalok/Notype-App/releases"
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun checkLatest(
        httpClient: OkHttpClient,
        currentVersion: String
    ): Result<UpdateCheckResult> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(LATEST_RELEASE_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "Notype-Android/$currentVersion")
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("GitHub API returned HTTP ${resp.code}")
                }
                val body = resp.body?.string().orEmpty()
                parseReleaseJson(body, currentVersion)
            }
        }
    }

    fun parseReleaseJson(rawJson: String, currentVersion: String): UpdateCheckResult {
        val obj = json.parseToJsonElement(rawJson).jsonObject
        val tagName = obj["tag_name"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val latest = tagName.removePrefix("v").removePrefix("V").trim()
        val title = obj["name"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { "Notype $tagName" }
        val notes = obj["body"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val htmlUrl = obj["html_url"]?.jsonPrimitive?.contentOrNull.orEmpty().ifBlank { RELEASES_PAGE }
        val assets = obj["assets"]?.jsonArray.orEmpty()
        val apkUrl = assets.firstNotNullOfOrNull { el ->
            val assetObj = el.jsonObject
            val name = assetObj["name"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val url = assetObj["browser_download_url"]?.jsonPrimitive?.contentOrNull
            if (name.endsWith(".apk", ignoreCase = true) && !url.isNullOrBlank()) url else null
        }

        val hasUpdate = compareSemVer(latest, currentVersion) > 0
        return UpdateCheckResult(
            currentVersion = currentVersion,
            latestVersion = latest.ifBlank { currentVersion },
            hasUpdate = hasUpdate,
            releaseTitle = title,
            releaseNotes = notes,
            releasePageUrl = htmlUrl,
            apkDownloadUrl = apkUrl
        )
    }

    fun compareSemVer(a: String, b: String): Int {
        fun parseParts(v: String): List<Int> {
            val clean = v.trim().removePrefix("v").removePrefix("V").substringBefore("-").substringBefore("+")
            return clean.split(".").map { it.toIntOrNull() ?: 0 }.let { parts ->
                List(3) { idx -> parts.getOrElse(idx) { 0 } }
            }
        }
        val pa = parseParts(a)
        val pb = parseParts(b)
        for (i in 0 until 3) {
            if (pa[i] != pb[i]) return pa[i].compareTo(pb[i])
        }
        return 0
    }
}
