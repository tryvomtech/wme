package com.wme.player

import android.content.Context
import android.graphics.Color
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.CaptionStyleCompat
import androidx.media3.ui.SubtitleView
import java.io.File

/** External subtitle files and subtitle look (size, colour, background). */
object SubtitleHelper {

    private val EXTENSIONS = listOf("srt", "vtt", "ass", "ssa")

    fun mimeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "vtt" -> MimeTypes.TEXT_VTT
        "ass", "ssa" -> MimeTypes.TEXT_SSA
        else -> MimeTypes.APPLICATION_SUBRIP
    }

    /**
     * Finds subtitle files next to the video: "movie.srt", and also "movie.en.srt",
     * "movie.tamil.srt" and so on. The first one found is switched on automatically.
     */
    @OptIn(UnstableApi::class)
    fun findSidecar(videoPath: String?): List<MediaItem.SubtitleConfiguration> {
        if (videoPath.isNullOrEmpty()) return emptyList()
        val video = File(videoPath)
        val base = video.name.substringBeforeLast('.')
        val found = linkedSetOf<File>()
        try {
            // Exact name first: it is the best match.
            EXTENSIONS.map { File(video.parentFile, "$base.$it") }.filterTo(found) { it.isFile && it.canRead() }
            // Then "movie.<language>.srt". The folder may not be listable; that is fine.
            video.parentFile?.listFiles()
                ?.filter { f ->
                    f.isFile && f.canRead() &&
                        f.name.startsWith("$base.", ignoreCase = true) &&
                        f.extension.lowercase() in EXTENSIONS
                }
                ?.sortedBy { it.name.lowercase() }
                ?.let { found += it }
        } catch (_: SecurityException) {
        }
        return found.mapIndexed { i, f ->
            MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(f))
                .setMimeType(mimeFor(f.name))
                .setLabel(f.name)
                .setId("side-$i")
                .setSelectionFlags(if (i == 0) C.SELECTION_FLAG_DEFAULT else 0)
                .build()
        }
    }

    // ---- style ----

    private val SIZES = floatArrayOf(0.75f, 1f, 1.3f, 1.6f)
    private val SIZE_NAMES = arrayOf("Small", "Normal", "Large", "Extra large")

    // Space below subtitles, as a fraction of the video height.
    private val POSITIONS = floatArrayOf(0.0f, 0.04f, 0.08f, 0.14f, 0.20f, 0.28f, 0.38f)
    private val POSITION_NAMES = arrayOf(
        "Lowest", "Low", "Normal", "Slightly higher", "Higher", "Much higher", "Highest",
    )
    private const val DEFAULT_POSITION = 2
    private val COLOURS = intArrayOf(Color.WHITE, Color.YELLOW, Color.GREEN, Color.CYAN)
    private val COLOUR_NAMES = arrayOf("White", "Yellow", "Green", "Cyan")

    private fun prefs(c: Context) = c.getSharedPreferences("subtitle_style", Context.MODE_PRIVATE)

    @OptIn(UnstableApi::class)
    fun apply(context: Context, view: SubtitleView?) {
        view ?: return
        val p = prefs(context)
        val colour = COLOURS[p.getInt("colour", 0)]
        val background = p.getBoolean("background", false)
        val style = CaptionStyleCompat(
            colour,
            if (background) 0x99000000.toInt() else Color.TRANSPARENT,
            Color.TRANSPARENT,
            if (background) CaptionStyleCompat.EDGE_TYPE_NONE else CaptionStyleCompat.EDGE_TYPE_OUTLINE,
            Color.BLACK,
            null,
        )
        view.setApplyEmbeddedStyles(false)
        view.setApplyEmbeddedFontSizes(false)
        view.setStyle(style)
        view.setFractionalTextSize(SubtitleView.DEFAULT_TEXT_SIZE_FRACTION * SIZES[p.getInt("size", 1)])
        view.setBottomPaddingFraction(POSITIONS[p.getInt("position", DEFAULT_POSITION)])
    }

    fun showStyleDialog(context: Context, view: SubtitleView?) {
        val p = prefs(context)
        val bgOn = p.getBoolean("background", false)
        OptionSheet.show(
            context, "Subtitle style",
            listOf(
                OptionSheet.Option("Text size", SIZE_NAMES[p.getInt("size", 1)]),
                OptionSheet.Option("Text colour", COLOUR_NAMES[p.getInt("colour", 0)]),
                OptionSheet.Option("Background", if (bgOn) "On" else "Off"),
                OptionSheet.Option("Position", POSITION_NAMES[p.getInt("position", DEFAULT_POSITION)]),
            ),
        ) { which ->
            when (which) {
                0 -> choose(context, "Text size", SIZE_NAMES, p.getInt("size", 1)) {
                    p.edit().putInt("size", it).apply(); apply(context, view)
                }
                1 -> choose(context, "Text colour", COLOUR_NAMES, p.getInt("colour", 0)) {
                    p.edit().putInt("colour", it).apply(); apply(context, view)
                }
                3 -> choose(context, "Subtitle position", POSITION_NAMES, p.getInt("position", DEFAULT_POSITION)) {
                    p.edit().putInt("position", it).apply(); apply(context, view)
                }
                else -> choose(context, "Background", arrayOf("Off", "On"), if (bgOn) 1 else 0) {
                    p.edit().putBoolean("background", it == 1).apply(); apply(context, view)
                }
            }
        }
    }

    private fun choose(context: Context, title: String, names: Array<String>, checked: Int, onPick: (Int) -> Unit) {
        OptionSheet.show(
            context, title,
            names.mapIndexed { i, n -> OptionSheet.Option(n, selected = i == checked) },
            onPick,
        )
    }
}
