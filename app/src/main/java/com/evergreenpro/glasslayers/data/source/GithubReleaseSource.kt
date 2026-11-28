package com.evergreenpro.glasslayers.data.source

import com.evergreenpro.glasslayers.domain.model.UpdateInfo
import java.net.HttpURLConnection
import java.net.URL
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Reads the newest published release from GitHub. Drafts and pre-releases never show up here. */
class GithubReleaseSource(private val repo: String = REPO) {

    suspend fun latest(): UpdateInfo? = withContext(Dispatchers.IO) {
        try {
            val connection = (URL("https://api.github.com/repos/$repo/releases/latest").openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", USER_AGENT)
            }
            try {
                if (connection.responseCode != HttpURLConnection.HTTP_OK) return@withContext null
                val json = JSONObject(connection.inputStream.bufferedReader().use { it.readText() })
                if (json.optBoolean("draft") || json.optBoolean("prerelease")) return@withContext null
                val tag = json.optString("tag_name").takeIf { it.isNotBlank() } ?: return@withContext null
                val url = json.optString("html_url").ifBlank { "https://github.com/$repo/releases/latest" }
                UpdateInfo(tag.removePrefix("v").removePrefix("V"), url)
            } finally {
                connection.disconnect()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        const val REPO = "Evergreenpro/glasslayers"
        const val USER_AGENT = "GlassLayers-update-check"
        const val TIMEOUT_MS = 8000
    }
}
