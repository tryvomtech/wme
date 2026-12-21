package com.wme.player

import android.content.Context
import androidx.appcompat.app.AppCompatDelegate

/** User settings. */
object AppSettings {
    const val RESUME_ASK = 0
    const val RESUME_AUTO = 1
    const val RESUME_NEVER = 2
    val RESUME_NAMES = arrayOf("Ask me", "Resume automatically", "Start from beginning")
    val RESUME_SUBS = arrayOf(
        "Show a card with Resume and Start over",
        "Continue from where you stopped",
        "Always play from the start",
    )

    private fun prefs(c: Context) = c.getSharedPreferences("settings", Context.MODE_PRIVATE)

    fun resumeMode(c: Context): Int = prefs(c).getInt("resume_mode", RESUME_ASK)

    fun setResumeMode(c: Context, mode: Int) {
        prefs(c).edit().putInt("resume_mode", mode).apply()
    }

    // ---- theme ----

    val THEME_NAMES = arrayOf("System default", "Light", "Dark")
    val THEME_SUBS = arrayOf("Follow the phone setting", "White background", "Dark background")
    private val THEME_MODES = intArrayOf(
        AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM,
        AppCompatDelegate.MODE_NIGHT_NO,
        AppCompatDelegate.MODE_NIGHT_YES,
    )

    fun themeIndex(c: Context): Int = prefs(c).getInt("theme", 0).coerceIn(0, THEME_NAMES.size - 1)

    fun setTheme(c: Context, index: Int) {
        prefs(c).edit().putInt("theme", index).apply()
        applyTheme(c)
    }

    /** Light / dark for the whole app. Open screens redraw by themselves. */
    fun applyTheme(c: Context) {
        AppCompatDelegate.setDefaultNightMode(THEME_MODES[themeIndex(c)])
    }

    // ---- video list: sort order and list / grid ----

    val SORT_NAMES = arrayOf("Name A–Z", "Name Z–A", "Newest first", "Oldest first", "Largest first", "Longest first")

    fun sortMode(c: Context): Int = prefs(c).getInt("sort_mode", 0).coerceIn(0, SORT_NAMES.size - 1)

    fun setSortMode(c: Context, mode: Int) {
        prefs(c).edit().putInt("sort_mode", mode).apply()
    }

    fun gridView(c: Context): Boolean = prefs(c).getBoolean("grid_view", false)

    fun setGridView(c: Context, grid: Boolean) {
        prefs(c).edit().putBoolean("grid_view", grid).apply()
    }

    /** Sorts videos for the folder screen (and so for auto-play order). */
    fun sorted(videos: List<VideoItem>, mode: Int): List<VideoItem> = when (mode) {
        1 -> videos.sortedWith(compareByDescending(NaturalOrder) { it.name })
        2 -> videos.sortedByDescending { it.dateAdded }
        3 -> videos.sortedBy { it.dateAdded }
        4 -> videos.sortedByDescending { it.size }
        5 -> videos.sortedByDescending { it.duration }
        else -> videos.sortedWith(compareBy(NaturalOrder) { it.name })
    }
}
