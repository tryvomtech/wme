package com.wme.player

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.LayoutInflater
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

/**
 * Checks GitHub for a newer wme release, downloads it inside the app and
 * hands it to Android's installer. Together with casting, this is the only
 * thing wme uses the internet for.
 */
object UpdateChecker {

    private const val LATEST_API = "https://api.github.com/repos/tryvomtech/wme/releases/latest"
    private const val FALLBACK_APK = "https://github.com/tryvomtech/wme/releases/latest/download/wme.apk"

    class Release(val version: String, val notes: String, val apkUrl: String, val apkSize: Long)

    /** A downloaded update waiting for the "install unknown apps" permission. */
    private var pendingApk: File? = null
    private var downloadJob: Job? = null

    /** The automatic check runs once each time the app starts (not on every screen rotation). */
    private var autoChecked = false

    @Suppress("DEPRECATION")
    private fun packageInfo(c: Context) = if (Build.VERSION.SDK_INT >= 33) {
        c.packageManager.getPackageInfo(c.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
    } else {
        c.packageManager.getPackageInfo(c.packageName, 0)
    }

    fun currentVersion(c: Context): String = try {
        packageInfo(c).versionName ?: "0"
    } catch (_: Exception) {
        "0"
    }

    @Suppress("DEPRECATION")
    private fun currentCode(c: Context): Long = try {
        val info = packageInfo(c)
        if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
    } catch (_: Exception) {
        0L
    }

    // ------------------------------------------------------------------ check

    /**
     * Automatic check when the app opens. Quiet: no message when there is no update
     * or no internet. "Later" means: ask again the next time the app opens.
     */
    suspend fun autoCheck(activity: AppCompatActivity) {
        if (autoChecked) return
        autoChecked = true
        val latest = fetchLatest() ?: run { autoChecked = false; return } // no internet: try next time
        if (isNewer(latest.version, currentVersion(activity)) && !activity.isFinishing) {
            showDialog(activity, latest)
        }
    }

    /** "Check for updates" in Settings: always tells the user the result. */
    suspend fun manualCheck(activity: AppCompatActivity) {
        Toast.makeText(activity, "Checking for updates…", Toast.LENGTH_SHORT).show()
        val latest = fetchLatest()
        if (activity.isFinishing) return
        when {
            latest == null -> Toast.makeText(activity, "Could not check. Is the internet on?", Toast.LENGTH_LONG).show()
            isNewer(latest.version, currentVersion(activity)) -> showDialog(activity, latest)
            else -> Toast.makeText(
                activity, "You have the latest version (${currentVersion(activity)})", Toast.LENGTH_LONG,
            ).show()
        }
    }

    private suspend fun fetchLatest(): Release? = withContext(Dispatchers.IO) {
        var conn: HttpURLConnection? = null
        try {
            conn = (URL(LATEST_API).openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 6000
                setRequestProperty("Accept", "application/vnd.github+json")
                setRequestProperty("User-Agent", "wme-android")
            }
            if (conn.responseCode != 200) return@withContext null
            val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
            val tag = json.optString("tag_name").removePrefix("v").trim()
            if (tag.isEmpty()) return@withContext null
            // The file attached to the release, named exactly wme.apk.
            var url = FALLBACK_APK
            var size = 0L
            val assets = json.optJSONArray("assets")
            for (i in 0 until (assets?.length() ?: 0)) {
                val a = assets!!.getJSONObject(i)
                if (a.optString("name") == "wme.apk") {
                    url = a.optString("browser_download_url", FALLBACK_APK)
                    size = a.optLong("size", 0L)
                }
            }
            Release(tag, cleanNotes(json.optString("body")), url, size)
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    /** "1.0.10" > "1.0.9". Non-number parts count as 0. */
    fun isNewer(latest: String, current: String): Boolean {
        val a = latest.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        val b = current.split('.').map { it.filter(Char::isDigit).toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(a.size, b.size)) {
            val x = a.getOrElse(i) { 0 }
            val y = b.getOrElse(i) { 0 }
            if (x != y) return x > y
        }
        return false
    }

    /** Release notes are Markdown; keep only the bullet points, as plain text. */
    private fun cleanNotes(md: String): String =
        md.lines()
            .map { it.trim() }
            .filter { it.startsWith("- ") }
            .take(8)
            .joinToString("\n") { "• " + it.removePrefix("- ").replace("**", "").replace("`", "") }

    private fun showDialog(activity: AppCompatActivity, r: Release) {
        MaterialAlertDialogBuilder(activity)
            .setTitle("Update available: ${r.version}")
            .setMessage(
                buildString {
                    append("You have ${currentVersion(activity)}.")
                    if (r.notes.isNotBlank()) append("\n\nWhat's new:\n").append(r.notes)
                    append("\n\nYour watch history and settings stay.")
                }
            )
            .setNegativeButton("Later", null)
            .setPositiveButton("Update") { _, _ -> download(activity, r) }
            .show()
    }

    // ------------------------------------------------------------------ download

    private fun updatesDir(c: Context) = File(c.cacheDir, "updates").apply { mkdirs() }

    private fun download(activity: AppCompatActivity, r: Release) {
        if (downloadJob?.isActive == true) return
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_download, null)
        val bar = view.findViewById<LinearProgressIndicator>(R.id.downloadBar)
        val text = view.findViewById<TextView>(R.id.downloadText)
        val dialog: AlertDialog = MaterialAlertDialogBuilder(activity)
            .setTitle("Downloading ${r.version}")
            .setView(view)
            .setCancelable(false)
            .setNegativeButton("Cancel") { _, _ -> downloadJob?.cancel() }
            .show()

        downloadJob = activity.lifecycleScope.launch {
            val apk = File(updatesDir(activity), "wme-${r.version}.apk")
            val error = withContext(Dispatchers.IO) {
                try {
                    updatesDir(activity).listFiles()?.forEach { it.delete() } // old downloads
                    fetchFile(r.apkUrl, apk) { done, total ->
                        activity.runOnUiThread { showProgress(bar, text, done, total.takeIf { it > 0 } ?: r.apkSize) }
                    }
                    null
                } catch (e: CancellationException) {
                    apk.delete()
                    throw e
                } catch (e: Exception) {
                    apk.delete()
                    e.message ?: "Download failed"
                }
            }
            dialog.dismiss()
            if (error != null) {
                Toast.makeText(activity, "Download failed: $error", Toast.LENGTH_LONG).show()
                return@launch
            }
            if (!isValidUpdate(activity, apk)) {
                apk.delete()
                Toast.makeText(activity, "The downloaded file is not a newer wme", Toast.LENGTH_LONG).show()
                return@launch
            }
            install(activity, apk)
        }
        downloadJob?.invokeOnCompletion { if (dialog.isShowing) dialog.dismiss() }
    }

    private fun showProgress(bar: LinearProgressIndicator, text: TextView, done: Long, total: Long) {
        if (total > 0) {
            bar.isIndeterminate = false
            bar.setProgressCompat((done * 1000 / total).toInt(), true)
            text.text = "${mb(done)} of ${mb(total)}"
        } else {
            text.text = mb(done)
        }
    }

    private fun mb(bytes: Long) = String.format(Locale.US, "%.1f MB", bytes / 1048576.0)

    private suspend fun fetchFile(url: String, out: File, progress: (Long, Long) -> Unit) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000
            readTimeout = 30000
            instanceFollowRedirects = true // GitHub sends the file from another address
            setRequestProperty("User-Agent", "wme-android")
        }
        try {
            if (conn.responseCode !in 200..299) error("server answered ${conn.responseCode}")
            val total = conn.contentLengthLong
            conn.inputStream.use { input ->
                out.outputStream().use { output ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var lastShown = 0L
                    while (true) {
                        kotlin.coroutines.coroutineContext.ensureActive() // stop when cancelled
                        val n = input.read(buf)
                        if (n < 0) break
                        output.write(buf, 0, n)
                        done += n
                        if (done - lastShown > 128 * 1024 || done == total) {
                            lastShown = done
                            progress(done, total)
                        }
                    }
                }
            }
        } finally {
            conn.disconnect()
        }
    }

    /** Same app and a higher version code. Android checks the signature during install. */
    @Suppress("DEPRECATION")
    private fun isValidUpdate(c: Context, apk: File): Boolean {
        val info = c.packageManager.getPackageArchiveInfo(apk.path, 0) ?: return false
        val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
        return info.packageName == c.packageName && code > currentCode(c)
    }

    // ------------------------------------------------------------------ install

    private fun install(activity: AppCompatActivity, apk: File) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !activity.packageManager.canRequestPackageInstalls()) {
            // Android needs a one-time "Allow from this source" for wme.
            pendingApk = apk
            MaterialAlertDialogBuilder(activity)
                .setTitle("Allow wme to install updates")
                .setMessage("Android asks once. On the next screen, turn on \"Allow from this source\", then go back. The update continues by itself.")
                .setNegativeButton("Cancel") { _, _ -> pendingApk = null }
                .setPositiveButton("Open setting") { _, _ ->
                    try {
                        activity.startActivity(
                            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
                        )
                    } catch (_: ActivityNotFoundException) {
                        Toast.makeText(activity, "Open Settings → Apps → wme → Install unknown apps", Toast.LENGTH_LONG).show()
                    }
                }
                .show()
            return
        }
        pendingApk = null
        val uri = FileProvider.getUriForFile(activity, "${activity.packageName}.files", apk)
        try {
            activity.startActivity(
                Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            )
        } catch (_: ActivityNotFoundException) {
            Toast.makeText(activity, "Could not open the installer", Toast.LENGTH_LONG).show()
        }
    }

    /**
     * Deletes downloaded update files. The APK is only kept while it is being
     * downloaded or waiting for the install permission; it is never stored after that.
     */
    fun deleteDownloads(c: Context) {
        if (downloadJob?.isActive == true || pendingApk != null) return
        File(c.cacheDir, "updates").listFiles()?.forEach { it.delete() }
    }

    /**
     * Call from onResume. Continues the install after the user allowed it in Settings;
     * otherwise (back from the installer, or a fresh start) deletes the APK.
     */
    fun resumePendingInstall(activity: AppCompatActivity) {
        val apk = pendingApk ?: return deleteDownloads(activity)
        if (!apk.exists()) {
            pendingApk = null
            return
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || activity.packageManager.canRequestPackageInstalls()) {
            install(activity, apk)
        }
    }
}
