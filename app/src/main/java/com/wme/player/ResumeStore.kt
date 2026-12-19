package com.wme.player

import android.content.Context

/**
 * Remembers where the user stopped each video. Key = video URI string.
 * Stores: key -> position, key#d -> duration, key#t -> last watched time.
 */
class ResumeStore(context: Context) {
    private val prefs = context.getSharedPreferences("resume", Context.MODE_PRIVATE)

    fun position(key: String): Long = prefs.getLong(key, 0L)

    fun duration(key: String): Long = prefs.getLong("$key#d", 0L)

    /** Returns 0..1 watched fraction, or null if the video was not started. */
    fun progress(key: String): Float? {
        val pos = prefs.getLong(key, 0L)
        val dur = prefs.getLong("$key#d", 0L)
        return if (pos > 0 && dur > 0) (pos.toFloat() / dur).coerceIn(0f, 1f) else null
    }

    fun save(key: String, position: Long, duration: Long) {
        if (duration > 0 && position > MIN_MS && position < duration - END_MS) {
            prefs.edit()
                .putLong(key, position)
                .putLong("$key#d", duration)
                .putLong("$key#t", System.currentTimeMillis())
                .apply()
        } else if (duration > 0 && position >= duration - END_MS) {
            clear(key) // finished watching
        }
    }

    /** Keys of started videos, most recent first. */
    fun recentKeys(): List<String> =
        prefs.all.keys
            .filter { it.endsWith("#t") }
            .map { it.removeSuffix("#t") }
            .filter { prefs.getLong(it, 0L) > 0 }
            .sortedByDescending { prefs.getLong("$it#t", 0L) }

    fun clear(key: String) {
        prefs.edit().remove(key).remove("$key#d").remove("$key#t").apply()
    }

    fun clearAll() {
        prefs.edit().clear().apply()
    }

    companion object {
        private const val MIN_MS = 5_000L
        private const val END_MS = 5_000L
    }
}
