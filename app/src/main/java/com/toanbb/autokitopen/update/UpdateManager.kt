package com.toanbb.autokitopen.update

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.toanbb.autokitopen.R
import com.toanbb.autokitopen.log.FileLogger
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLSocketFactory

object UpdateManager {
    const val TAG = "Update"
    private const val API_URL = "https://api.github.com/repos/toanbbpro/AutoKitOpen/releases/latest"
    private const val CHECK_INTERVAL_MS = 6L * 60L * 60L * 1000L
    private const val CONNECT_TIMEOUT_MS = 10_000
    private const val READ_TIMEOUT_MS = 15_000
    private const val MAX_REDIRECTS = 5
    private const val PREFS_NAME = "autokit_update"
    private const val KEY_LAST_CHECK = "lastCheckMs"
    private const val KEY_AUTO_UPDATE = "autoUpdate"
    private const val KEY_DL_VERSION = "downloadedVersion"
    private const val KEY_DL_PATH = "downloadedPath"
    private const val APK_MIME = "application/vnd.android.package-archive"

    sealed class Result {
        data class UpToDate(val localVersion: String) : Result()
        data class Downloaded(val version: String, val file: File, val notes: String) : Result()
        data class Skipped(val reason: String) : Result()
        data class Error(val message: String) : Result()
    }

    private val GITHUB_SSL_HOSTS = setOf(
        "api.github.com",
        "github.com",
        "objects.githubusercontent.com",
        "release-assets.githubusercontent.com"
    )
    private val checking = AtomicBoolean(false)
    @Volatile
    private var sslFactory: SSLSocketFactory? = null

    private fun githubSslFactory(context: Context): SSLSocketFactory =
        sslFactory ?: synchronized(this) {
            sslFactory ?: context.applicationContext.resources
                .openRawResource(R.raw.github_roots)
                .use { BundledTrust.sslSocketFactory(it) }
                .also { sslFactory = it }
        }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun isAutoUpdateEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_AUTO_UPDATE, true)

    fun setAutoUpdateEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_AUTO_UPDATE, enabled).apply()
    }

    fun localVersionName(context: Context): String = try {
        @Suppress("DEPRECATION")
        context.packageManager.getPackageInfo(context.packageName, 0).versionName ?: "0.0.0"
    } catch (_: Throwable) {
        "0.0.0"
    }

    @Suppress("DEPRECATION")
    fun isOnWifi(context: Context): Boolean {
        return try {
            val cm = context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
                ?: return false
            val info = cm.activeNetworkInfo ?: return false
            info.isConnected && info.type == ConnectivityManager.TYPE_WIFI
        } catch (_: Throwable) {
            false
        }
    }

    fun updatesDir(context: Context): File {
        val ext = context.applicationContext.getExternalFilesDir(null)
        if (ext == null) {
            FileLogger.w(TAG, "getExternalFilesDir(null) is null; falling back to internal filesDir (installer may not read on Android 6)")
        }
        val dir = File(ext ?: context.applicationContext.filesDir, "updates")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun pendingUpdate(context: Context): Pair<String, File>? {
        val p = prefs(context)
        val ver = p.getString(KEY_DL_VERSION, null) ?: return null
        val path = p.getString(KEY_DL_PATH, null) ?: return null
        val file = File(path)
        val local = localVersionName(context)
        if (!file.exists() || !Version.isNewer(ver, local)) {
            if (file.exists() && !Version.isNewer(ver, local)) {
                try {
                    file.delete()
                } catch (_: Throwable) {
                }
            }
            p.edit().remove(KEY_DL_VERSION).remove(KEY_DL_PATH).apply()
            return null
        }
        return ver to file
    }

    fun installIntent(context: Context, file: File): Intent {
        if (Build.VERSION.SDK_INT >= 26 && !context.packageManager.canRequestPackageInstalls()) {
            return Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val uri: Uri
        val intent = Intent(Intent.ACTION_VIEW)
        if (Build.VERSION.SDK_INT >= 24) {
            uri = ApkProvider.uriFor(file)
            intent.setDataAndType(uri, APK_MIME)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } else {
            try {
                file.setReadable(true, false)
            } catch (_: Throwable) {
            }
            if (!file.absolutePath.startsWith(context.applicationContext.getExternalFilesDir(null)?.absolutePath ?: "\u0000")) {
                FileLogger.w(TAG, "APK file may not be readable by package installer on API < 24: ${file.absolutePath}")
            }
            uri = Uri.fromFile(file)
            intent.setDataAndType(uri, APK_MIME)
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return intent
    }

    fun checkAsync(
        context: Context,
        force: Boolean = false,
        onDownloaded: ((String, File, String) -> Unit)? = null,
        listener: ((Result) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        if (!force) {
            if (!isAutoUpdateEnabled(appCtx)) {
                listener?.invoke(Result.Skipped("autoUpdate disabled"))
                return
            }
            if (!isOnWifi(appCtx)) {
                listener?.invoke(Result.Skipped("not on Wi-Fi"))
                return
            }
            val last = prefs(appCtx).getLong(KEY_LAST_CHECK, 0L)
            if (System.currentTimeMillis() - last < CHECK_INTERVAL_MS) {
                listener?.invoke(Result.Skipped("checked recently"))
                return
            }
        }
        if (!checking.compareAndSet(false, true)) {
            listener?.invoke(Result.Skipped("check already in progress"))
            return
        }

        Thread({
            try {
                val res = checkNow(appCtx)
                if (res is Result.Downloaded) {
                    onDownloaded?.invoke(res.version, res.file, res.notes)
                }
                listener?.invoke(res)
            } catch (t: SSLHandshakeException) {
                FileLogger.e(TAG, "SSLHandshakeException (Android 6 root CA issue?)", t)
                listener?.invoke(Result.Error("Lỗi SSL: ${t.message}"))
            } catch (t: Throwable) {
                FileLogger.e(TAG, "Update check failed", t)
                listener?.invoke(Result.Error(t.message ?: t.javaClass.simpleName))
            } finally {
                checking.set(false)
            }
        }, "UpdateCheck").apply {
            isDaemon = true
            start()
        }
    }

    private fun checkNow(context: Context): Result {
        val local = localVersionName(context)
        val ua = "AutoKitOpen/$local"
        FileLogger.i(TAG, "Checking GitHub latest release (local=$local)")

        val conn = openWithRedirects(context, API_URL, ua, "application/vnd.github+json")
        val code = conn.responseCode
        if (code != HttpURLConnection.HTTP_OK) {
            conn.disconnect()
            FileLogger.w(TAG, "GitHub API HTTP $code")
            return Result.Error("HTTP $code")
        }
        val bodyText = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
        conn.disconnect()

        prefs(context).edit().putLong(KEY_LAST_CHECK, System.currentTimeMillis()).apply()

        val json = JSONObject(bodyText)
        val tag = json.optString("tag_name", "").trim()
        val notes = json.optString("body", "")
        if (tag.isEmpty()) {
            return Result.Error("Thiếu tag_name trong release")
        }
        if (!Version.isNewer(tag, local)) {
            FileLogger.i(TAG, "Up to date: remote=$tag local=$local")
            return Result.UpToDate(local)
        }

        // Reuse already downloaded file if valid
        pendingUpdate(context)?.let { (dlVer, dlFile) ->
            if (!Version.isNewer(tag, dlVer) && dlFile.exists()) {
                FileLogger.i(TAG, "Already downloaded $dlVer at ${dlFile.absolutePath}")
                return Result.Downloaded(dlVer, dlFile, notes)
            }
        }

        val assets = json.optJSONArray("assets")
            ?: return Result.Error("Release $tag không có file APK")
        var apkUrl: String? = null
        var apkSize = -1L
        var apkName = ""
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            val name = a.optString("name", "")
            if (name.endsWith(".apk", ignoreCase = true)) {
                apkName = name
                apkUrl = a.optString("browser_download_url", "")
                apkSize = a.optLong("size", -1L)
                break
            }
        }
        if (apkUrl.isNullOrEmpty()) {
            return Result.Error("Release $tag không có file .apk")
        }

        FileLogger.i(TAG, "Downloading $apkName ($apkSize bytes) from $apkUrl")
        val dir = updatesDir(context)
        val safeTag = tag.replace(Regex("[^A-Za-z0-9._-]"), "_")
        val destFile = File(dir, "AutoKitOpen-$safeTag.apk")
        val partFile = File(dir, "AutoKitOpen-$safeTag.apk.part")
        if (partFile.exists()) partFile.delete()

        val dlConn = openWithRedirects(context, apkUrl, ua, "*/*")
        val dlCode = dlConn.responseCode
        if (dlCode != HttpURLConnection.HTTP_OK) {
            dlConn.disconnect()
            FileLogger.w(TAG, "APK download HTTP $dlCode")
            return Result.Error("Tải APK lỗi HTTP $dlCode")
        }

        var written = 0L
        try {
            BufferedInputStream(dlConn.inputStream, 16 * 1024).use { input ->
                FileOutputStream(partFile).use { output ->
                    val buf = ByteArray(16 * 1024)
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        output.write(buf, 0, n)
                        written += n
                    }
                    output.flush()
                    try {
                        output.fd.sync()
                    } catch (_: Throwable) {
                    }
                }
            }
        } finally {
            dlConn.disconnect()
        }

        if (apkSize > 0 && written != apkSize) {
            partFile.delete()
            FileLogger.w(TAG, "APK size mismatch: got=$written expected=$apkSize")
            return Result.Error("Kích thước file tải không khớp ($written/$apkSize)")
        }

        if (destFile.exists()) destFile.delete()
        if (!partFile.renameTo(destFile)) {
            partFile.delete()
            return Result.Error("Không thể lưu file cập nhật")
        }
        val archiveInfo = try {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageArchiveInfo(destFile.absolutePath, 0)
        } catch (_: Throwable) {
            null
        }
        if (archiveInfo == null || archiveInfo.packageName != context.packageName) {
            FileLogger.w(TAG, "Downloaded APK failed archive check (pkg=${archiveInfo?.packageName})")
            destFile.delete()
            return Result.Error("File APK tải về không hợp lệ")
        }
        try {
            destFile.setReadable(true, false)
        } catch (_: Throwable) {
        }

        // Remove older APKs
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.absolutePath != destFile.absolutePath && (f.name.endsWith(".apk") || f.name.endsWith(".part"))) {
                f.delete()
            }
        }

        prefs(context).edit()
            .putString(KEY_DL_VERSION, tag)
            .putString(KEY_DL_PATH, destFile.absolutePath)
            .apply()

        FileLogger.i(TAG, "Downloaded update $tag -> ${destFile.absolutePath} ($written bytes)")
        return Result.Downloaded(tag, destFile, notes)
    }

    private fun openWithRedirects(
        context: Context,
        startUrl: String,
        userAgent: String,
        accept: String
    ): HttpURLConnection {
        var current = startUrl
        for (hop in 0..MAX_REDIRECTS) {
            val url = URL(current)
            val conn = (url.openConnection() as HttpURLConnection).apply {
                if (this is HttpsURLConnection && url.host.lowercase(Locale.ROOT) in GITHUB_SSL_HOSTS) {
                    sslSocketFactory = githubSslFactory(context)
                }
                instanceFollowRedirects = false
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", userAgent)
                setRequestProperty("Accept", accept)
            }
            val code = conn.responseCode
            if (code == HttpURLConnection.HTTP_MOVED_PERM ||
                code == HttpURLConnection.HTTP_MOVED_TEMP ||
                code == HttpURLConnection.HTTP_SEE_OTHER ||
                code == 307 || code == 308
            ) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrEmpty()) {
                    throw java.io.IOException("Redirect HTTP $code without Location")
                }
                current = URL(url, loc).toString()
                continue
            }
            return conn
        }
        throw java.io.IOException("Too many redirects (> $MAX_REDIRECTS)")
    }
}
