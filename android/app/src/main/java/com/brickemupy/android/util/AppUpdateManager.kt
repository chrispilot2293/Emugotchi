package com.brickemupy.android.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

data class AppUpdateInfo(
    val versionName: String,
    val apkFileName: String,
    val downloadUrl: String,
    val expectedSha256: String?
)

data class AppUpdateUiState(
    val currentVersion: String = "",
    val isChecking: Boolean = false,
    val availableUpdate: AppUpdateInfo? = null,
    val dismissedVersion: String? = null,
    val isDownloading: Boolean = false,
    val downloadPercent: Int = 0,
    val statusText: String = ""
)

/**
 * Pure-Android self-updater for Emugotchi:
 * - Queries `apk-releases/SHA256SUMS.txt` on GitHub (`chrispilot2293/Emugotchi`) for the latest
 *   signed `Emugotchi-Android-v<X.Y.Z>-signed.apk` and its expected SHA-256 digest.
 * - Compares semantic versions against the installed APK (`BuildConfig.VERSION_NAME`).
 * - Downloads the signed APK into `cacheDir/app_updates/`, verifies SHA-256, and hands off
 *   to Android's package installer via `FileProvider`.
 */
object AppUpdateManager {

    private const val SHA256_SUMS_URL =
        "https://raw.githubusercontent.com/chrispilot2293/Emugotchi/apk-releases/SHA256SUMS.txt"
    private const val APK_DOWNLOAD_BASE =
        "https://github.com/chrispilot2293/Emugotchi/raw/apk-releases/"

    private val APK_LINE_REGEX = Regex(
        """^\s*([0-9a-fA-F]{64})\s+\*?(Emugotchi-Android-v([0-9]+(?:\.[0-9]+)*)-signed\.apk)\s*$"""
    )

    /** Compares dot-separated semantic versions (`"3.5.6"` > `"3.5.5"` > `"3.5.3"`). */
    fun compareVersions(a: String, b: String): Int {
        val pa = a.trim().removePrefix("v").removePrefix("V").split('.').map { it.toIntOrNull() ?: 0 }
        val pb = b.trim().removePrefix("v").removePrefix("V").split('.').map { it.toIntOrNull() ?: 0 }
        val n = maxOf(pa.size, pb.size)
        for (i in 0 until n) {
            val va = pa.getOrElse(i) { 0 }
            val vb = pb.getOrElse(i) { 0 }
            if (va != vb) return va.compareTo(vb)
        }
        return 0
    }

    /** Parses `SHA256SUMS.txt` lines to extract the highest published Android release APK info. */
    fun parseLatestFromSha256Sums(text: String): AppUpdateInfo? {
        var best: AppUpdateInfo? = null
        for (rawLine in text.lineSequence()) {
            val m = APK_LINE_REGEX.matchEntire(rawLine.trim()) ?: continue
            val sha = m.groupValues[1].lowercase()
            val fileName = m.groupValues[2]
            val version = m.groupValues[3]
            val candidate = AppUpdateInfo(
                versionName = version,
                apkFileName = fileName,
                downloadUrl = APK_DOWNLOAD_BASE + fileName,
                expectedSha256 = sha
            )
            if (best == null || compareVersions(candidate.versionName, best.versionName) > 0) {
                best = candidate
            }
        }
        return best
    }

    suspend fun checkForUpdate(currentVersion: String): Result<AppUpdateInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            val conn = (URL(SHA256_SUMS_URL).openConnection() as HttpURLConnection).apply {
                connectTimeout = 12_000
                readTimeout = 15_000
                setRequestProperty("User-Agent", "Emugotchi/$currentVersion (Android)")
                setRequestProperty("Cache-Control", "no-cache")
            }
            try {
                val code = conn.responseCode
                if (code !in 200..299) {
                    throw IllegalStateException("Update server returned HTTP $code")
                }
                val body = conn.inputStream.bufferedReader().use { it.readText() }
                val latest = parseLatestFromSha256Sums(body) ?: return@runCatching null
                if (compareVersions(latest.versionName, currentVersion) > 0) latest else null
            } finally {
                conn.disconnect()
            }
        }
    }

    suspend fun downloadUpdateApk(
        context: Context,
        update: AppUpdateInfo,
        currentVersion: String,
        onProgress: (percent: Int) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = File(context.cacheDir, "app_updates").apply { mkdirs() }
            // Remove older cached update APKs
            dir.listFiles()?.forEach { f ->
                if (f.name != update.apkFileName) runCatching { f.delete() }
            }
            val tmpFile = File(dir, "${update.apkFileName}.part")
            val finalFile = File(dir, update.apkFileName)

            var currentUrl = update.downloadUrl
            var activeConn: HttpURLConnection? = null
            var redirects = 0
            while (redirects < 8) {
                val c = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = false
                    connectTimeout = 20_000
                    readTimeout = 45_000
                    setRequestProperty("User-Agent", "Emugotchi/$currentVersion (Android)")
                }
                val code = c.responseCode
                if (code in 300..399) {
                    val loc = c.getHeaderField("Location")
                    c.disconnect()
                    if (loc.isNullOrBlank()) throw IllegalStateException("Missing redirect location")
                    currentUrl = URL(URL(currentUrl), loc).toString()
                    redirects++
                } else if (code in 200..299) {
                    activeConn = c
                    break
                } else {
                    c.disconnect()
                    throw IllegalStateException("Download failed (HTTP $code)")
                }
            }
            val conn = activeConn ?: throw IllegalStateException("Too many redirects downloading update")
            try {
                val total = conn.contentLengthLong
                val digest = MessageDigest.getInstance("SHA-256")
                val buf = ByteArray(32 * 1024)
                var done = 0L
                var lastPct = -1
                BufferedInputStream(conn.inputStream).use { inp ->
                    FileOutputStream(tmpFile).use { out ->
                        while (true) {
                            val n = inp.read(buf)
                            if (n <= 0) break
                            out.write(buf, 0, n)
                            digest.update(buf, 0, n)
                            done += n
                            val pct = if (total > 0L) ((done * 100L) / total).toInt().coerceIn(1, 99)
                            else ((done / (512L * 1024L)).toInt() % 95).coerceAtLeast(1)
                            if (pct != lastPct) {
                                lastPct = pct
                                onProgress(pct)
                            }
                        }
                    }
                }
                val actualSha = digest.digest().joinToString("") { "%02x".format(it) }
                if (!update.expectedSha256.isNullOrBlank() && !actualSha.equals(update.expectedSha256, ignoreCase = true)) {
                    runCatching { tmpFile.delete() }
                    throw IllegalStateException("Update SHA-256 verification failed")
                }
                if (finalFile.exists()) finalFile.delete()
                if (!tmpFile.renameTo(finalFile)) {
                    tmpFile.copyTo(finalFile, overwrite = true)
                    tmpFile.delete()
                }
                onProgress(100)
                finalFile
            } finally {
                conn.disconnect()
            }
        }
    }

    fun createInstallIntent(context: Context, apkFile: File): Intent {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            return Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile
        )
        return Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }
}
