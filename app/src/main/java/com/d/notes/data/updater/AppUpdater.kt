package com.d.notes.data.updater

import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import com.d.notes.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** An update found on GitHub Releases that is newer than the installed build. */
data class UpdateInfo(
    val versionCode: Int,
    val versionName: String,
    val apkUrl: String,
    val notes: String,
)

/**
 * Self-update from GitHub Releases. The latest release's tag must start with the integer
 * version code (e.g. tag "v3" for versionCode 3) and carry the app's APK as a release asset.
 *
 * Android cannot install silently for a normal app, so [installDownloadedApk] launches the
 * system installer; the user confirms with one tap.
 */
class AppUpdater(context: Context) {

    private val appContext = context.applicationContext

    /** Returns update details if the latest release is newer than this build, else null. */
    suspend fun checkForUpdate(): UpdateInfo? = withContext(Dispatchers.IO) {
        runCatching {
            val json = httpGet("https://api.github.com/repos/$OWNER/$REPO/releases/latest")
                ?: return@runCatching null
            val release = JSONObject(json)
            if (release.optBoolean("draft") || release.optBoolean("prerelease")) return@runCatching null

            val tag = release.optString("tag_name")
            val releaseCode = tag.filter { it.isDigit() }.toIntOrNull() ?: return@runCatching null
            if (releaseCode <= BuildConfig.VERSION_CODE) return@runCatching null

            val assets = release.optJSONArray("assets") ?: return@runCatching null
            val apkUrl = (0 until assets.length())
                .map { assets.getJSONObject(it) }
                .firstOrNull { it.optString("name").endsWith(".apk", ignoreCase = true) }
                ?.optString("browser_download_url")
                ?: return@runCatching null

            UpdateInfo(
                versionCode = releaseCode,
                versionName = release.optString("name").ifBlank { tag },
                apkUrl = apkUrl,
                notes = release.optString("body"),
            )
        }.getOrNull()
    }

    /** Downloads the update APK to the cache; returns the file, or null on failure. */
    suspend fun downloadApk(info: UpdateInfo): File? = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(appContext.cacheDir, "updates").apply { mkdirs() }
            // A fresh name per version avoids serving a stale cached APK to the installer.
            val target = File(dir, "update-${info.versionCode}.apk")
            dir.listFiles()?.forEach { if (it != target) it.delete() }

            val connection = (URL(info.apkUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", USER_AGENT)
                connectTimeout = 30_000
                readTimeout = 60_000
            }
            connection.inputStream.use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
            if (connection.responseCode !in 200..299) {
                target.delete()
                null
            } else {
                target
            }
        }.getOrNull()
    }

    /** Launches the system installer for a downloaded APK (user confirms the install). */
    fun installDownloadedApk(file: File) {
        val uri = FileProvider.getUriForFile(appContext, "${appContext.packageName}.fileprovider", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        appContext.startActivity(intent)
    }

    private fun httpGet(url: String): String? {
        val connection = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            setRequestProperty("User-Agent", USER_AGENT)
            setRequestProperty("Accept", "application/vnd.github+json")
            connectTimeout = 15_000
            readTimeout = 15_000
        }
        return connection.use { conn ->
            if (conn.responseCode in 200..299) {
                conn.inputStream.bufferedReader().use { it.readText() }
            } else {
                null
            }
        }
    }

    private inline fun <T> HttpURLConnection.use(block: (HttpURLConnection) -> T): T =
        try {
            block(this)
        } finally {
            disconnect()
        }

    private companion object {
        const val OWNER = "MKumardmk"
        const val REPO = "notes"
        const val USER_AGENT = "notes-app-updater"
    }
}
