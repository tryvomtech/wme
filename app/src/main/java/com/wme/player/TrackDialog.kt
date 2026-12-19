package com.wme.player

import android.content.Context
import android.widget.Toast
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import java.util.Locale

/** Dialogs to pick audio and subtitle tracks. */
object TrackDialog {

    class Option(val group: Tracks.Group, val index: Int, val label: String, val selected: Boolean, val supported: Boolean)

    fun options(player: Player, type: Int): List<Option> {
        val list = mutableListOf<Option>()
        var n = 1
        for (group in player.currentTracks.groups) {
            if (group.type != type) continue
            for (i in 0 until group.length) {
                val supported = group.isTrackSupported(i)
                var label = trackLabel(group.getTrackFormat(i), n++, type)
                if (!supported) label += " (not supported)"
                list += Option(group, i, label, group.isTrackSelected(i), supported)
            }
        }
        return list
    }

    fun select(player: Player, type: Int, group: Tracks.Group, index: Int) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(type, false)
            .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, index))
            .build()
    }

    fun showAudio(context: Context, player: Player) {
        val opts = options(player, C.TRACK_TYPE_AUDIO)
        if (opts.isEmpty()) {
            Toast.makeText(context, "No audio tracks", Toast.LENGTH_SHORT).show()
            return
        }
        OptionSheet.show(
            context, "Audio track",
            opts.map { OptionSheet.Option(it.label, selected = it.selected) },
        ) { w ->
            val o = opts[w]
            if (o.supported) select(player, C.TRACK_TYPE_AUDIO, o.group, o.index)
            else Toast.makeText(context, "This audio format is not supported on this phone", Toast.LENGTH_LONG).show()
        }
    }

    fun showSubtitles(context: Context, player: Player, onLoadFile: () -> Unit, onStyle: () -> Unit) {
        val opts = options(player, C.TRACK_TYPE_TEXT)
        val disabled = C.TRACK_TYPE_TEXT in player.trackSelectionParameters.disabledTrackTypes
        val anySelected = opts.any { it.selected }
        val list = buildList {
            add(OptionSheet.Option("Off", selected = disabled || !anySelected))
            opts.forEach { add(OptionSheet.Option(it.label, selected = !disabled && it.selected)) }
            add(OptionSheet.Option("Load subtitle file", "Pick a .srt, .vtt or .ass file", R.drawable.ic_open))
            add(OptionSheet.Option("Subtitle style", "Size, colour and background", R.drawable.ic_subtitles))
        }
        OptionSheet.show(context, "Subtitles", list) { w ->
            when {
                w == 0 -> player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true).build()
                w <= opts.size -> {
                    val o = opts[w - 1]
                    select(player, C.TRACK_TYPE_TEXT, o.group, o.index)
                }
                w == opts.size + 1 -> onLoadFile()
                else -> onStyle()
            }
        }
    }

    private fun codecName(mime: String?): String? = when (mime) {
        null -> null
        MimeTypes.AUDIO_AAC, "audio/mp4a-latm" -> "AAC"
        MimeTypes.AUDIO_AC3 -> "AC3"
        MimeTypes.AUDIO_E_AC3, MimeTypes.AUDIO_E_AC3_JOC -> "E-AC3"
        MimeTypes.AUDIO_DTS, MimeTypes.AUDIO_DTS_HD -> "DTS"
        MimeTypes.AUDIO_MPEG -> "MP3"
        MimeTypes.AUDIO_OPUS -> "Opus"
        MimeTypes.AUDIO_VORBIS -> "Vorbis"
        MimeTypes.AUDIO_FLAC -> "FLAC"
        MimeTypes.AUDIO_RAW -> "PCM"
        else -> mime.substringAfter('/').uppercase()
    }

    private fun trackLabel(f: Format, n: Int, type: Int): String {
        val parts = mutableListOf<String>()
        f.label?.takeIf { it.isNotBlank() }?.let { parts += it }
        f.language?.takeIf { it.isNotBlank() && it != "und" }?.let { lang ->
            val name = Locale.forLanguageTag(lang).displayLanguage.ifBlank { lang }
            if (parts.none { it.contains(name, ignoreCase = true) }) parts += name
        }
        if (type == C.TRACK_TYPE_AUDIO) {
            when (f.channelCount) {
                1 -> parts += "Mono"
                2 -> parts += "Stereo"
                6 -> parts += "5.1"
                8 -> parts += "7.1"
                Format.NO_VALUE -> Unit
                else -> parts += "${f.channelCount} ch"
            }
            codecName(f.sampleMimeType)?.let { parts += it }
        }
        return if (parts.isEmpty()) "Track $n" else parts.joinToString(" · ")
    }
}
