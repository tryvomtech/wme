package com.wme.player

import android.content.Context
import android.graphics.Color
import android.net.Uri
import androidx.annotation.OptIn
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

    /** Finds "movie.srt" next to "movie.mp4", if the app is allowed to read it. */
    fun findSidecar(videoPath: String?): List<MediaItem.SubtitleConfiguration> {
        if (videoPath.isNullOrEmpty()) return emptyList()
        val base = videoPath.substringBeforeLast('.')
        return EXTENSIONS.mapNotNull { ext ->
            val f = File("$base.$ext")
            try {
                if (f.exists() && f.canRead()) {
                    MediaItem.SubtitleConfiguration.Builder(Uri.fromFile(f))
                        .setMimeType(mimeFor(f.name))
                        .setLabel(f.name)
                        .setId("side-$ext")
                        .build()
                } else null
            } catch (_: SecurityException) {
                null
            }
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
