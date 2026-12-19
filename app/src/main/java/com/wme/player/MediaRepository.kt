package com.wme.player

import android.content.ContentUris
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.MediaStore

data class VideoItem(
    val id: Long,
    val uri: Uri,
    val name: String,
    val duration: Long,
    val size: Long,
    val path: String?,
    val bucketId: String,
    val bucketName: String,
)

data class FolderItem(val bucketId: String, val name: String, val count: Int)

/** Reads videos from Android's MediaStore (the system index of media files). */
object MediaRepository {

    private val collection: Uri
        get() = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }

    @Suppress("DEPRECATION") // DATA column is still the only way to get a file path for subtitles.
    fun loadVideos(context: Context, bucketId: String? = null): List<VideoItem> {
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DATA,
            MediaStore.Video.Media.BUCKET_ID,
            MediaStore.Video.Media.BUCKET_DISPLAY_NAME,
        )
        val selection = bucketId?.let { "${MediaStore.Video.Media.BUCKET_ID}=?" }
        val args = bucketId?.let { arrayOf(it) }
        val result = mutableListOf<VideoItem>()
        val base = collection
        context.contentResolver.query(base, projection, selection, args, null)?.use { c ->
            val idCol = c.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val durCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val sizeCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val dataCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATA)
            val bIdCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_ID)
            val bNameCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.BUCKET_DISPLAY_NAME)
            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                result += VideoItem(
                    id = id,
                    uri = ContentUris.withAppendedId(base, id),
                    name = c.getString(nameCol) ?: "Video $id",
                    duration = c.getLong(durCol),
                    size = c.getLong(sizeCol),
                    path = c.getString(dataCol),
                    bucketId = c.getString(bIdCol) ?: "0",
                    bucketName = c.getString(bNameCol) ?: "Internal storage",
                )
            }
        }
        return result.sortedWith(compareBy(NaturalOrder) { it.name })
    }

    fun folders(videos: List<VideoItem>): List<FolderItem> =
        videos.groupBy { it.bucketId }
            .map { (id, list) -> FolderItem(id, list.first().bucketName, list.size) }
            .sortedWith(compareBy(NaturalOrder) { it.name })
}

/** Sorts "Episode 2" before "Episode 10". */
object NaturalOrder : Comparator<String> {
    private val chunk = Regex("\\d+|\\D+")
    override fun compare(a: String, b: String): Int {
        val x = chunk.findAll(a.lowercase()).map { it.value }.toList()
        val y = chunk.findAll(b.lowercase()).map { it.value }.toList()
        for (i in 0 until minOf(x.size, y.size)) {
            val p = x[i]
            val q = y[i]
            val cmp = if (p[0].isDigit() && q[0].isDigit()) {
                val n = p.trimStart('0').length.compareTo(q.trimStart('0').length)
                if (n != 0) n else p.trimStart('0').compareTo(q.trimStart('0'))
            } else p.compareTo(q)
            if (cmp != 0) return cmp
        }
        return x.size.compareTo(y.size)
    }
}
