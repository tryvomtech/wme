package com.wme.player

import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.provider.MediaStore
import android.util.LruCache
import android.util.Size

object ThumbnailLoader {
    private val cache = object : LruCache<Long, Bitmap>((Runtime.getRuntime().maxMemory() / 1024 / 16).toInt()) {
        override fun sizeOf(key: Long, value: Bitmap) = value.byteCount / 1024
    }

    fun cached(id: Long): Bitmap? = cache.get(id)

    fun forget(id: Long) {
        cache.remove(id)
    }

    /** Call from a background thread. */
    @Suppress("DEPRECATION")
    fun load(context: Context, video: VideoItem): Bitmap? {
        cache.get(video.id)?.let { return it }
        val bmp = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                context.contentResolver.loadThumbnail(video.uri, Size(320, 180), null)
            } else {
                MediaStore.Video.Thumbnails.getThumbnail(
                    context.contentResolver, video.id, MediaStore.Video.Thumbnails.MINI_KIND, null
                )
            }
        } catch (_: Exception) {
            null
        }
        bmp?.let { cache.put(video.id, it) }
        return bmp
    }
}
