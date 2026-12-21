package com.wme.player

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * Checks GitHub for a newer wme release and offers to download it.
 * This is the only thing wme uses the internet for.
 */
object UpdateChecker {

    private const val LATEST_API = "https://api.github.com/repos/tryvomtech/wme/releases/latest"
    const val DOWNLOAD_URL = "https://github.com/tryvomtech/wme/releases/latest/download/wme.apk"
    private const val CHECK_EVERY_MS = 24L * 60 * 60 * 1000 // automatic check at most once a day

    class Release(val version: String, val notes: String)

    private fun prefs(c: Context) = c.getSharedPreferences("update", Context.MODE_PRIVATE)

    fun currentVersion(c: Context): String = try {
        val info = if (Build.VERSION.SDK_INT >= 33) {
            c.packageManager.getPackageInfo(c.packageName, android.content.pm.PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            c.packageManager.getPackageInfo(c.packageName, 0)
        }
        info.versionName ?: "0"
    } catch (_: Exception) {
        "0"
    }

    /** Automatic check from the home screen. Quiet: no message when there is no update or no internet. */
    suspend fun autoCheck(activity: Activity) {
        val p = prefs(activity)
        val now = System.currentTimeMillis()
        if (now - p.getLong("last_check", 0L) < CHECK_EVERY_MS) return
        val latest = fetchLatest() ?: return
        p.edit().putLong("last_check", now).apply()
        if (isNewer(latest.version, currentVersion(activity)) && !activity.isFinishing) {
            showDialog(activity, latest)
        }
    }

    /** "Check for updates" in Settings: always tells the user the result. */
    suspend fun manualCheck(activity: Activity) {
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
            if (tag.isEmpty()) null else Release(tag, cleanNotes(json.optString("body")))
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

    private fun showDialog(activity: Activity, r: Release) {
        MaterialAlertDialogBuilder(activity)
            .setTitle("Update available: ${r.version}")
            .setMessage(
                buildString {
                    append("You have ${currentVersion(activity)}.")
                    if (r.notes.isNotBlank()) append("\n\nWhat's new:\n").append(r.notes)
                    append("\n\nTap Update to download wme.apk, then open it to install. Your watch history stays.")
                }
            )
            .setNegativeButton("Later", null)
            .setPositiveButton("Update") { _, _ ->
                try {
                    activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(DOWNLOAD_URL)))
                } catch (_: ActivityNotFoundException) {
                    Toast.makeText(activity, "No browser found", Toast.LENGTH_LONG).show()
                }
            }
            .show()
    }
}
