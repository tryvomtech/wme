package com.wme.player

import android.content.Context
import android.net.Uri
import android.view.Menu
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaQueueItem
import com.google.android.gms.cast.MediaTrack
import com.google.android.gms.cast.framework.CastButtonFactory
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.cast.framework.media.NotificationOptions
import com.google.android.gms.cast.framework.media.widget.ExpandedControllerActivity
import org.json.JSONObject

/** Cast settings, read by the Cast library (named in AndroidManifest.xml). */
class CastOptionsProvider : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions {
        val notification = NotificationOptions.Builder()
            .setTargetActivityClassName(CastControlsActivity::class.java.name)
            .build()
        val media = CastMediaOptions.Builder()
            .setNotificationOptions(notification)
            .setExpandedControllerActivityClassName(CastControlsActivity::class.java.name)
            .build()
        return CastOptions.Builder()
            // Google's default media receiver: plays plain video links, no app needed on the TV.
            .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
            .setCastMediaOptions(media)
            .setStopReceiverApplicationWhenEndingSession(true)
            .build()
    }

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

/** Full-screen remote control while casting (play/pause, seek, subtitles), made by the Cast library. */
class CastControlsActivity : ExpandedControllerActivity() {
    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        super.onCreateOptionsMenu(menu)
        menuInflater.inflate(R.menu.cast_controls, menu)
        CastButtonFactory.setUpMediaRouteButton(this, menu, R.id.media_route_menu_item)
        return true
    }
}

object CastHelper {
    /** The shared CastContext, or null on phones without Google Play Services. */
    fun context(c: Context): CastContext? = try {
        @Suppress("DEPRECATION")
        CastContext.getSharedInstance(c.applicationContext)
    } catch (_: Exception) {
        null
    }

    private var watching = false

    /** Stops the file server when casting ends, even if the player screen is already closed. */
    fun stopServerWhenSessionEnds(cast: CastContext) {
        if (watching) return
        watching = true
        cast.sessionManager.addSessionManagerListener(object : SessionManagerListener<CastSession> {
            override fun onSessionEnded(session: CastSession, error: Int) = CastServer.stop()
            override fun onSessionStarting(session: CastSession) = Unit
            override fun onSessionStarted(session: CastSession, sessionId: String) = Unit
            override fun onSessionStartFailed(session: CastSession, error: Int) = Unit
            override fun onSessionEnding(session: CastSession) = Unit
            override fun onSessionResuming(session: CastSession, sessionId: String) = Unit
            override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = Unit
            override fun onSessionResumeFailed(session: CastSession, error: Int) = Unit
            override fun onSessionSuspended(session: CastSession, reason: Int) = Unit
        }, CastSession::class.java)
    }

    /** Video type for the TV, from the file name. */
    fun mimeFor(name: String): String = when (name.substringAfterLast('.', "").lowercase()) {
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "3gp" -> "video/3gpp"
        "ts", "m2ts" -> "video/mp2t"
        "avi" -> "video/x-msvideo"
        else -> "video/mp4"
    }

    /**
     * One video for the TV queue. [index] is its place in the phone playlist, kept in
     * customData so we know where the TV was when casting stops.
     * Subtitles: .srt and .vtt files are sent as WebVTT; the first one is switched on.
     */
    fun queueItem(
        base: String,
        index: Int,
        uri: Uri,
        title: String,
        subtitles: List<Pair<Uri, String>>, // uri to label
    ): MediaQueueItem {
        val mime = mimeFor(title)
        val url = base + CastServer.register(uri, mime)
        val tracks = subtitles
            .filter { (_, label) -> label.substringAfterLast('.').lowercase() in setOf("srt", "vtt") }
            .mapIndexed { n, (subUri, label) ->
                MediaTrack.Builder((n + 1).toLong(), MediaTrack.TYPE_TEXT)
                    .setName(label)
                    .setSubtype(MediaTrack.SUBTYPE_SUBTITLES)
                    .setContentId(base + CastServer.register(subUri, "text/vtt", subtitle = true))
                    .setContentType("text/vtt")
                    .build()
            }
        val meta = MediaMetadata(MediaMetadata.MEDIA_TYPE_MOVIE).apply {
            putString(MediaMetadata.KEY_TITLE, title)
            putString(MediaMetadata.KEY_SUBTITLE, "wme")
        }
        val info = MediaInfo.Builder(url)
            .setStreamType(MediaInfo.STREAM_TYPE_BUFFERED)
            .setContentType(mime)
            .setMetadata(meta)
            .setMediaTracks(tracks)
            .setCustomData(JSONObject().put("i", index).put("u", uri.toString()))
            .build()
        val item = MediaQueueItem.Builder(info).setAutoplay(true)
        if (tracks.isNotEmpty()) item.setActiveTrackIds(longArrayOf(1))
        return item.build()
    }
}
