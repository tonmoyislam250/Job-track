package com.example.jobwidget.updater

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.pm.PackageInfoCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit

sealed class UpdateCheckResult {
    data class Available(val release: ReleaseInfo) : UpdateCheckResult()
    data class UpToDate(val currentVersion: String) : UpdateCheckResult()
    data class Error(val message: String) : UpdateCheckResult()
}

data class ReleaseInfo(
    val tagName: String,
    val title: String,
    val notes: String,
    val apkDownloadUrl: String,
    val apkSizeBytes: Long
)

object AppUpdateManager {
    private const val REPO_SLUG = "tonmoyislam250/Job-track"
    private const val LATEST_RELEASE_API_URL =
        "https://api.github.com/repos/$REPO_SLUG/releases/latest"
    private const val LATEST_RELEASE_WEB_URL =
        "https://github.com/$REPO_SLUG/releases/latest"
    private const val RELEASES_ATOM_URL =
        "https://github.com/$REPO_SLUG/releases.atom"
    private const val UPDATES_DIR = "updates"
    const val ACTION_INSTALL_STATUS = "com.example.jobwidget.ACTION_INSTALL_STATUS"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val noRedirectClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false)
        .build()

    fun cleanupOldApks(context: Context) {
        val dir = File(context.cacheDir, UPDATES_DIR)
        if (dir.exists() && dir.isDirectory) {
            dir.listFiles()?.forEach { file ->
                if (file.name.endsWith(".apk", ignoreCase = true) ||
                    file.name.endsWith(".tmp", ignoreCase = true)
                ) {
                    file.delete()
                }
            }
        }
    }

    fun getCurrentVersionName(context: Context): String {
        return try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            info.versionName ?: "1.0"
        } catch (_: Exception) {
            "1.0"
        }
    }

    fun getCurrentVersionCode(context: Context): Long {
        return try {
            val info = context.packageManager.getPackageInfo(context.packageName, 0)
            PackageInfoCompat.getLongVersionCode(info)
        } catch (_: Exception) {
            1L
        }
    }

    fun canRequestPackageInstalls(context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }
    }

    fun buildInstallPermissionIntent(context: Context): Intent {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            )
        } else {
            Intent(Settings.ACTION_SECURITY_SETTINGS)
        }
    }

    suspend fun checkForUpdate(context: Context): ReleaseInfo? {
        return when (val result = checkForUpdateDetailed(context)) {
            is UpdateCheckResult.Available -> result.release
            else -> null
        }
    }

    suspend fun checkForUpdateDetailed(context: Context): UpdateCheckResult = withContext(Dispatchers.IO) {
        try {
            val currentVersion = getCurrentVersionName(context)

            val apiRelease = fetchLatestViaApi()
            val release = apiRelease ?: fetchLatestViaWebRedirect()
                ?: return@withContext UpdateCheckResult.UpToDate(currentVersion)

            if (isNewerVersion(release.tagName, currentVersion)) {
                UpdateCheckResult.Available(release)
            } else {
                UpdateCheckResult.UpToDate(currentVersion)
            }
        } catch (e: Exception) {
            UpdateCheckResult.Error(e.message ?: "Network error")
        }
    }

    private fun fetchLatestViaApi(): ReleaseInfo? {
        return try {
            val request = Request.Builder()
                .url(LATEST_RELEASE_API_URL)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "JobTracking-Updater/1.0")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return null
                parseLatestRelease(response.body?.string().orEmpty())
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun fetchLatestViaWebRedirect(): ReleaseInfo? {
        val headOrGet = Request.Builder()
            .url(LATEST_RELEASE_WEB_URL)
            .header("User-Agent", "JobTracking-Updater/1.0")
            .build()

        val tagName = noRedirectClient.newCall(headOrGet).execute().use { response ->
            val location = response.header("Location").orEmpty()
            extractTagFromReleaseUrl(location)
                ?: extractTagFromReleaseUrl(response.request.url.toString())
        } ?: return null

        val apkUrl = "https://github.com/$REPO_SLUG/releases/download/$tagName/app-release.apk"
        val headApk = Request.Builder()
            .url(apkUrl)
            .head()
            .header("User-Agent", "JobTracking-Updater/1.0")
            .build()

        val apkSize = client.newCall(headApk).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.header("Content-Length")?.toLongOrNull() ?: 0L
        }

        val notes = fetchNotesFromAtomFeed(tagName)

        return ReleaseInfo(
            tagName = tagName,
            title = "Release $tagName",
            notes = notes,
            apkDownloadUrl = apkUrl,
            apkSizeBytes = apkSize
        )
    }

    private fun fetchNotesFromAtomFeed(tagName: String): String {
        return try {
            val req = Request.Builder()
                .url(RELEASES_ATOM_URL)
                .header("User-Agent", "JobTracking-Updater/1.0")
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return ""
                parseNotesFromAtom(resp.body?.string().orEmpty(), tagName)
            }
        } catch (_: Exception) {
            ""
        }
    }

    internal fun parseNotesFromAtom(atomXml: String, tagName: String): String {
        if (atomXml.isBlank()) return ""
        val entryRegex = Regex("(?s)<entry>(.*?)</entry>")
        for (match in entryRegex.findAll(atomXml)) {
            val entry = match.groupValues[1]
            if (!entry.contains("/$tagName\"") && !entry.contains("/$tagName<")) continue
            val contentMatch = Regex("(?s)<content[^>]*>(.*?)</content>").find(entry) ?: continue
            val decoded = decodeXmlEntities(contentMatch.groupValues[1])
            return formatReleaseNotes(decoded)
        }
        return ""
    }

    internal fun formatReleaseNotes(raw: String): String {
        if (raw.isBlank()) return ""
        var text = raw
            .replace(Regex("(?i)<li[^>]*>"), "\n• ")
            .replace(Regex("(?i)</li>"), "")
            .replace(Regex("(?i)<h[1-6][^>]*>"), "\n")
            .replace(Regex("(?i)</h[1-6]>|</p>|<br\\s*/?>"), "\n")
            .replace(Regex("<[^>]+>"), "")
        text = decodeXmlEntities(text)
        return text.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .map { line ->
                when {
                    line.startsWith("### ") -> line.removePrefix("### ").trim()
                    line.startsWith("## ") -> line.removePrefix("## ").trim()
                    line.startsWith("- ") -> "• " + line.removePrefix("- ").trim()
                    line.startsWith("* ") -> "• " + line.removePrefix("* ").trim()
                    else -> line
                }
            }
            .joinToString("\n")
    }

    private fun decodeXmlEntities(input: String): String {
        return input
            .replace("&lt;", "<")
            .replace("&gt;", ">")
            .replace("&amp;", "&")
            .replace("&quot;", "\"")
            .replace("&#39;", "'")
            .replace("&apos;", "'")
            .replace("&nbsp;", " ")
    }

    internal fun extractTagFromReleaseUrl(url: String): String? {
        val marker = "/releases/tag/"
        val idx = url.indexOf(marker)
        if (idx == -1) return null
        val tag = url.substring(idx + marker.length)
            .substringBefore("?")
            .substringBefore("#")
            .trim()
        return tag.takeIf { it.isNotEmpty() }
    }

    suspend fun downloadAndInstallUpdate(
        context: Context,
        release: ReleaseInfo,
        onProgress: (percent: Int) -> Unit
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val updatesDir = File(context.cacheDir, UPDATES_DIR).apply { mkdirs() }
        val apkFile = File(updatesDir, "update-${release.tagName.replace(Regex("[^A-Za-z0-9._-]"), "_")}.apk")
        val tempFile = File(updatesDir, "${apkFile.name}.tmp")

        try {
            val request = Request.Builder()
                .url(release.apkDownloadUrl)
                .header("User-Agent", "CFGovtJobs-Updater/1.0")
                .build()

            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code}")
                }
                val body = response.body ?: throw IOException("Empty APK response")
                val totalBytes = body.contentLength().takeIf { it > 0 } ?: release.apkSizeBytes

                body.byteStream().use { input ->
                    tempFile.outputStream().use { output ->
                        val buffer = ByteArray(16 * 1024)
                        var downloaded = 0L
                        var lastPercent = -1
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            output.write(buffer, 0, read)
                            downloaded += read
                            if (totalBytes > 0) {
                                val pct = ((downloaded * 100) / totalBytes).toInt().coerceIn(0, 100)
                                if (pct != lastPercent) {
                                    lastPercent = pct
                                    withContext(Dispatchers.Main) { onProgress(pct) }
                                }
                            }
                        }
                    }
                }
            }

            if (apkFile.exists()) apkFile.delete()
            if (!tempFile.renameTo(apkFile)) {
                tempFile.copyTo(apkFile, overwrite = true)
                tempFile.delete()
            }

            installViaPackageInstaller(context, apkFile)
            // APK bytes are now staged in PackageInstaller session; remove downloaded file immediately.
            cleanupOldApks(context)
            Result.success(Unit)
        } catch (e: Exception) {
            cleanupOldApks(context)
            Result.failure(e)
        }
    }

    private fun installViaPackageInstaller(context: Context, apkFile: File) {
        val packageInstaller = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(
            PackageInstaller.SessionParams.MODE_FULL_INSTALL
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }

        val sessionId = packageInstaller.createSession(params)
        packageInstaller.openSession(sessionId).use { session ->
            apkFile.inputStream().use { input ->
                session.openWrite("app_update", 0, apkFile.length()).use { output ->
                    input.copyTo(output)
                    session.fsync(output)
                }
            }

            val callbackIntent = Intent(context, InstallStatusReceiver::class.java).apply {
                action = ACTION_INSTALL_STATUS
            }
            val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
            } else {
                PendingIntent.FLAG_UPDATE_CURRENT
            }
            val pendingIntent = PendingIntent.getBroadcast(
                context,
                sessionId,
                callbackIntent,
                flags
            )
            session.commit(pendingIntent.intentSender)
        }
    }

    internal fun parseLatestRelease(jsonString: String): ReleaseInfo? {
        if (jsonString.isBlank()) return null
        return try {
            val root = JSONObject(jsonString)
            if (root.optBoolean("draft", false)) return null
            val tag = root.optString("tag_name", "").trim()
            if (tag.isEmpty()) return null

            val assets = root.optJSONArray("assets") ?: return null
            var apkUrl: String? = null
            var apkSize = 0L
            for (i in 0 until assets.length()) {
                val asset = assets.getJSONObject(i)
                val name = asset.optString("name", "")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    apkUrl = asset.optString("browser_download_url", "").trim()
                    apkSize = asset.optLong("size", 0L)
                    if (name.contains("release", ignoreCase = true)) break
                }
            }
            val url = apkUrl?.takeIf { it.isNotEmpty() } ?: return null

            ReleaseInfo(
                tagName = tag,
                title = root.optString("name", tag).ifBlank { tag },
                notes = formatReleaseNotes(root.optString("body", "").trim()),
                apkDownloadUrl = url,
                apkSizeBytes = apkSize
            )
        } catch (_: Exception) {
            null
        }
    }

    internal fun isNewerVersion(remoteTag: String, currentVersion: String): Boolean {
        val remoteParts = parseVersionParts(remoteTag)
        val currentParts = parseVersionParts(currentVersion)
        if (remoteParts.isEmpty() || currentParts.isEmpty()) return false

        val maxLen = maxOf(remoteParts.size, currentParts.size)
        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        return false
    }

    private fun parseVersionParts(version: String): List<Int> {
        val cleaned = version.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore("-")
            .substringBefore("+")
        if (cleaned.isEmpty()) return emptyList()
        return cleaned.split(".")
            .mapNotNull { part -> part.trim().toIntOrNull() }
    }
}

class InstallStatusReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AppUpdateManager.ACTION_INSTALL_STATUS) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirmIntent: Intent? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                confirmIntent?.let {
                    it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(it)
                }
            }
            PackageInstaller.STATUS_SUCCESS -> {
                AppUpdateManager.cleanupOldApks(context)
            }
            else -> {
                AppUpdateManager.cleanupOldApks(context)
            }
        }
    }
}
