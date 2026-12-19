package com.wme.player

import android.content.Context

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
}
