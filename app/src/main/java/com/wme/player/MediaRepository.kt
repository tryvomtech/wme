package com.wme.player

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.core.content.ContextCompat
import java.io.File

data class VideoItem(
    val id: Long,
    val uri: Uri,
    val name: String,
    val duration: Long,
    val size: Long,
    val path: String?,
    val bucketId: String,
    val bucketName: String,
    val dateAdded: Long = 0L, // seconds since 1970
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
            MediaStore.Video.Media.DATE_ADDED,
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
            val dateCol = c.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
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
                    dateAdded = c.getLong(dateCol),
                )
            }
        }
        return result.sortedWith(compareBy(NaturalOrder) { it.name })
    }

    fun hasReadPermission(context: Context): Boolean {
        val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_VIDEO
        else Manifest.permission.READ_EXTERNAL_STORAGE
        return ContextCompat.checkSelfPermission(context, perm) == PackageManager.PERMISSION_GRANTED
    }

    /**
     * For a video opened from another app (file manager, WhatsApp...), finds the other
     * videos in the same folder. Returns the folder list and the index of this video,
     * or null when the video cannot be matched.
     */
    @Suppress("DEPRECATION")
    fun findFolderOf(context: Context, uri: Uri, knownPath: String?): Pair<List<VideoItem>, Int>? {
        if (!hasReadPermission(context)) return null
        val all = loadVideos(context)
        if (all.isEmpty()) return null

        var match: VideoItem? = null
        // 1. A MediaStore link: match by id.
        if (uri.authority == MediaStore.AUTHORITY) {
            val id = runCatching { ContentUris.parseId(uri) }.getOrNull()
            match = all.firstOrNull { it.id == id }
        }
        // 2. Match by file path (file:// links, or providers that expose the _data column).
        if (match == null) {
            val path = knownPath ?: queryString(context, uri, MediaStore.MediaColumns.DATA)
            if (!path.isNullOrEmpty()) match = all.firstOrNull { it.path == path }
        }
        // 3. Match by name and size, only if exactly one video fits.
        if (match == null && uri.scheme == "content") {
            val name = queryString(context, uri, OpenableColumns.DISPLAY_NAME)
            val size = queryString(context, uri, OpenableColumns.SIZE)?.toLongOrNull()
            if (name != null && size != null) {
                match = all.filter { it.name == name && it.size == size }.singleOrNull()
            }
        }
        match ?: return null

        val folder = AppSettings.sorted(all.filter { it.bucketId == match.bucketId }, AppSettings.sortMode(context))
        val index = folder.indexOfFirst { it.id == match.id }
        return if (index >= 0) folder to index else null
    }

    private fun queryString(context: Context, uri: Uri, column: String): String? = try {
        context.contentResolver.query(uri, arrayOf(column), null, null, null)?.use { c ->
            if (c.moveToFirst() && !c.isNull(0)) c.getString(0) else null
        }
    } catch (_: Exception) {
        null // the provider does not have this column
    }

    /**
     * Renames a video file. On Android 10+ the caller must already have write access
     * (see VideoActions). Throws on failure.
     */
    @Suppress("DEPRECATION")
    fun rename(context: Context, video: VideoItem, newName: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply { put(MediaStore.MediaColumns.DISPLAY_NAME, newName) }
            val rows = context.contentResolver.update(video.uri, values, null, null)
            check(rows > 0) { "The file was not renamed" }
        } else {
            // Android 8-9: rename the file, then tell MediaStore the new path.
            val oldFile = File(video.path ?: error("Unknown file path"))
            val newFile = File(oldFile.parentFile, newName)
            check(!newFile.exists()) { "A file with this name already exists" }
            check(oldFile.renameTo(newFile)) { "The file was not renamed" }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DATA, newFile.absolutePath)
                put(MediaStore.MediaColumns.DISPLAY_NAME, newName)
            }
            context.contentResolver.update(video.uri, values, null, null)
            MediaScannerConnection.scanFile(context, arrayOf(oldFile.absolutePath, newFile.absolutePath), null, null)
        }
    }

    /** Deletes a video file. On Android 10+ the caller must already have write access. */
    @Suppress("DEPRECATION")
    fun delete(context: Context, video: VideoItem) {
        val rows = context.contentResolver.delete(video.uri, null, null)
        if (rows == 0 && Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            video.path?.let { File(it).delete() }
        }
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
