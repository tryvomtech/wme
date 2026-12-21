package com.wme.player

import android.app.PendingIntent
import android.app.PictureInPictureParams
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.drawable.Icon
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.KeyEvent
import android.view.View
import android.widget.SeekBar
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.OptIn
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaQueueData
import com.google.android.gms.cast.framework.CastButtonFactory
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.wme.player.databinding.ActivityPlayerBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(UnstableApi::class)
class PlayerActivity : AppCompatActivity(), GestureController.Ui {

    companion object {
        private const val EXTRA_URIS = "uris"
        private const val EXTRA_TITLES = "titles"
        private const val EXTRA_PATHS = "paths"
        private const val EXTRA_INDEX = "index"
        private const val ACTION_PIP_TOGGLE = "com.wme.player.PIP_TOGGLE"
        private const val HIDE_DELAY_MS = 3500L
        private const val SKIP_MS = 10_000L
        private const val MIN_ZOOM = 0.5f
        private const val MAX_ZOOM = 4f
        private const val HOLD_SPEED = 2f
        private const val MAX_CAST_QUEUE = 100 // videos sent to the TV at once
        private const val MAX_BOOST_MB = 1000f // +10 dB at 200%, which sounds about twice as loud
        private const val BOOST_STEP = 0.1f // one volume-button press above 100% = +10%

        private val SPEEDS = floatArrayOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f)

        private val RESIZE_MODES = intArrayOf(
            AspectRatioFrameLayout.RESIZE_MODE_FIT,
            AspectRatioFrameLayout.RESIZE_MODE_ZOOM,
            AspectRatioFrameLayout.RESIZE_MODE_FILL,
        )
        private val RESIZE_NAMES = arrayOf("Fit", "Crop", "Stretch")

        // -1 = follow the video shape, then fixed modes.
        private val ORIENTATIONS = intArrayOf(
            -1,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT,
            ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR,
        )
        private val ORIENTATION_NAMES = arrayOf("Auto", "Landscape", "Portrait", "Rotate")
        private val ORIENTATION_SUBS = arrayOf(
            "Follow the video shape", "Always landscape", "Always portrait", "Turn with the phone",
        )

        fun start(context: Context, allVideos: List<VideoItem>, startIndex: Int) {
            // Skip empty (0 byte) files so auto-play does not stop on them,
            // but keep the one the user tapped.
            val tapped = allVideos.getOrNull(startIndex)
            val videos = allVideos.filterIndexed { i, v -> v.size > 0 || i == startIndex }
            val index = videos.indexOf(tapped).coerceAtLeast(0)
            context.startActivity(
                Intent(context, PlayerActivity::class.java)
                    .putStringArrayListExtra(EXTRA_URIS, ArrayList(videos.map { it.uri.toString() }))
                    .putStringArrayListExtra(EXTRA_TITLES, ArrayList(videos.map { it.name }))
                    .putStringArrayListExtra(EXTRA_PATHS, ArrayList(videos.map { it.path ?: "" }))
                    .putExtra(EXTRA_INDEX, index)
            )
        }
    }

    private class PlayItem(
        val uri: Uri,
        val title: String,
        val path: String?,
        val extraSubs: MutableList<MediaItem.SubtitleConfiguration> = mutableListOf(),
    ) {
        val key get() = uri.toString()
    }

    private lateinit var b: ActivityPlayerBinding
    private lateinit var resume: ResumeStore
    private var player: ExoPlayer? = null
    private val items = mutableListOf<PlayItem>()
    private var currentKey: String? = null
    private val handler = Handler(Looper.getMainLooper())

    private var locked = false
    private var userSeeking = false
    private var resizeIndex = 0
    private var orientationIndex = 0
    private var pendingSubtitleId: String? = null
    private var playAfterPicker = false
    private var zoom = 1f
    private var panX = 0f
    private var panY = 0f
    private var resumeCardWaiting = false // "Ask me" card is waiting for a choice
    private var folderJob: Job? = null

    // Volume boost above 100% (0..1 = +0%..+100%). Resets when the player closes.
    private var boost = 0f
    private var enhancer: LoudnessEnhancer? = null
    private var holdFast = false
    private var speedBeforeHold = 1f

    // Casting
    private var castContext: CastContext? = null
    private var castItemIndex = -1 // phone playlist index the TV is playing
    private var castPosition = 0L
    private var returningFromCast = false
    private val castProgress = RemoteMediaClient.ProgressListener { progress, _ ->
        val client = castContext?.sessionManager?.currentCastSession?.remoteMediaClient ?: return@ProgressListener
        // Match by address: the phone may now show a different folder than the TV queue.
        val u = client.mediaInfo?.customData?.optString("u").orEmpty()
        if (u.isNotEmpty()) castItemIndex = items.indexOfFirst { it.uri.toString() == u }
        if (progress > 0) castPosition = progress
        b.castSub.text = items.getOrNull(castItemIndex)?.title ?: ""
    }
    private val castListener = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(session: CastSession, sessionId: String) = startCasting(session)
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = showCastCover(session)
        override fun onSessionStartFailed(session: CastSession, error: Int) = toast("Could not connect to the TV")
        override fun onSessionEnded(session: CastSession, error: Int) = castEnded()
        override fun onSessionStarting(session: CastSession) = Unit
        override fun onSessionEnding(session: CastSession) = Unit
        override fun onSessionResuming(session: CastSession, sessionId: String) = Unit
        override fun onSessionResumeFailed(session: CastSession, error: Int) = Unit
        override fun onSessionSuspended(session: CastSession, reason: Int) = Unit
    }

    private val hideControls = Runnable { setControlsVisible(false) }
    private val hideGesture = Runnable {
        b.gestureInfo.visibility = View.GONE
        b.brightnessBox.visibility = View.GONE
        b.volumeBox.visibility = View.GONE
    }
    private val hideUnlock = Runnable { b.unlockBox.visibility = View.GONE }
    private val hideResume = Runnable { hideResumeCard() }
    private val progressTicker = object : Runnable {
        override fun run() {
            updateProgress()
            handler.postDelayed(this, 500)
        }
    }

    private val pickSubtitle =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
            uri?.let { addSubtitle(it) }
            // The picker covered us, so onStop paused playback. Continue if it was playing.
            if (playAfterPicker) player?.play()
            playAfterPicker = false
        }

    private val pipReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val p = player ?: return
            if (p.isPlaying) p.pause() else p.play()
        }
    }

    // ---------------------------------------------------------------- lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        // The player is always dark, even in light mode: a bright frame around a video hurts the eyes.
        delegate.localNightMode = AppCompatDelegate.MODE_NIGHT_YES
        super.onCreate(savedInstanceState)
        b = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(b.root)
        resume = ResumeStore(this)

        goFullScreen()
        setupControls()
        GestureController(this, b.touchLayer, { player }, this)
        SubtitleHelper.apply(this, b.playerView.subtitleView)

        ContextCompat.registerReceiver(
            this, pipReceiver, IntentFilter(ACTION_PIP_TOGGLE), ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (locked) {
                    toast("Screen is locked. Tap the lock icon to unlock.")
                    showUnlockBriefly()
                } else {
                    finish()
                }
            }
        })

        openIntent(intent)
        setupCast()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // A new video was opened while this screen (or the mini window) was alive.
        saveCurrent()
        releasePlayer()
        setIntent(intent)
        openIntent(intent)
    }

    override fun onStart() {
        super.onStart()
        handler.post(progressTicker)
    }

    override fun onPause() {
        super.onPause()
        // Save early: the video list's onResume runs before our onStop.
        saveCurrent()
    }

    override fun onStop() {
        super.onStop()
        // Called when the app goes to background or the mini window is closed.
        saveCurrent()
        player?.pause()
        handler.removeCallbacks(progressTicker)
    }

    override fun onDestroy() {
        castContext?.sessionManager?.removeSessionManagerListener(castListener, CastSession::class.java)
        castContext?.sessionManager?.currentCastSession?.remoteMediaClient?.removeProgressListener(castProgress)
        saveCurrent()
        releasePlayer()
        unregisterReceiver(pipReceiver)
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) goFullScreen()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        layoutTapZones()
    }

    // ---------------------------------------------------------------- player setup

    private fun openIntent(intent: Intent) {
        folderJob?.cancel()
        items.clear()
        var start = 0
        val fromOtherApp = intent.action == Intent.ACTION_VIEW && intent.data != null
        if (fromOtherApp) {
            val uri = intent.data!!
            items += PlayItem(uri, queryDisplayName(this, uri) ?: "Video", uri.takeIf { it.scheme == "file" }?.path)
        } else {
            val uris = intent.getStringArrayListExtra(EXTRA_URIS).orEmpty()
            val titles = intent.getStringArrayListExtra(EXTRA_TITLES).orEmpty()
            val paths = intent.getStringArrayListExtra(EXTRA_PATHS).orEmpty()
            uris.forEachIndexed { i, u ->
                items += PlayItem(Uri.parse(u), titles.getOrNull(i) ?: "Video", paths.getOrNull(i)?.ifEmpty { null })
            }
            start = intent.getIntExtra(EXTRA_INDEX, 0).coerceIn(0, (items.size - 1).coerceAtLeast(0))
        }
        if (items.isEmpty()) {
            finish()
            return
        }

        // EXTENSION_RENDERER_MODE_ON: use the phone's own decoders first,
        // and FFmpeg only for audio the phone cannot play (AC3, E-AC3, DTS...).
        val renderers = DefaultRenderersFactory(this)
            .setEnableDecoderFallback(true)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
        val p = ExoPlayer.Builder(this, renderers)
            .setSeekBackIncrementMs(SKIP_MS)
            .setSeekForwardIncrementMs(SKIP_MS)
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
                    .build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true) // pause when headphones are removed
            .build()
        player = p
        b.playerView.player = p
        p.setMediaItems(items.map { buildMediaItem(it) }, start, 0L)
        p.addListener(listener)
        p.prepare()

        currentKey = items[start].key
        updateTitle()
        handleResume()
        showControls()
        if (fromOtherApp) addFolderAround(items[0])
    }

    /**
     * A video opened from another app comes alone. Find the other videos in its
     * folder and add them before and after it, so "next" and auto-play work.
     */
    private fun addFolderAround(item: PlayItem) {
        folderJob = lifecycleScope.launch {
            val found = withContext(Dispatchers.IO) {
                runCatching { MediaRepository.findFolderOf(this@PlayerActivity, item.uri, item.path) }.getOrNull()
            } ?: return@launch
            val p = player ?: return@launch
            if (items.size != 1 || items[0] !== item) return@launch
            val (all, foundIndex) = found
            val folder = all.filterIndexed { i, v -> v.size > 0 || i == foundIndex }
            val index = folder.indexOf(all[foundIndex])
            val before = folder.subList(0, index).map { it.toPlayItem() }
            val after = folder.subList(index + 1, folder.size).map { it.toPlayItem() }
            items.addAll(after)
            p.addMediaItems(after.map { buildMediaItem(it) })
            items.addAll(0, before)
            p.addMediaItems(0, before.map { buildMediaItem(it) })
            updateTitle()
        }
    }

    private fun VideoItem.toPlayItem() = PlayItem(uri, name, path)

    private fun buildMediaItem(item: PlayItem): MediaItem =
        MediaItem.Builder()
            .setUri(item.uri)
            .setMediaId(item.key)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(item.title).build())
            .setSubtitleConfigurations(SubtitleHelper.findSidecar(item.path) + item.extraSubs)
            .build()

    private fun releasePlayer() {
        if (holdFast) onHoldFastEnd()
        enhancer?.release()
        enhancer = null
        player?.let {
            it.removeListener(listener)
            it.release()
        }
        player = null
        b.playerView.player = null
    }

    private val listener = object : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            enhancer?.release()
            enhancer = null
            applyBoost() // the boost effect is tied to the audio session
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            b.btnPlayPause.setImageResource(if (playWhenReady) R.drawable.ic_pause else R.drawable.ic_play)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            b.playerView.keepScreenOn = isPlaying
            if (isPlaying) {
                scheduleHide()
                if (resumeCardWaiting) hideResumeCard() // user pressed play instead of choosing
            } else {
                handler.removeCallbacks(hideControls)
            }
            updatePipParams()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val newKey = mediaItem?.mediaId ?: return
            if (newKey == currentKey) return // same video (for example after adding a subtitle)
            if (returningFromCast) {
                // Back from the TV: stay paused at the TV position, no resume card.
                returningFromCast = false
                currentKey = newKey
                updateTitle()
                return
            }
            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO) {
                currentKey?.let { resume.clear(it) } // previous one was watched to the end
            }
            currentKey = newKey
            updateTitle()
            // Auto-play: never stop between videos to ask "Continue watching?".
            handleResume(autoNext = reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO)
        }

        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED) {
                currentKey?.let { resume.clear(it) }
                currentKey = null
                finish()
            }
        }

        override fun onTracksChanged(tracks: Tracks) {
            val id = pendingSubtitleId ?: return
            val p = player ?: return
            for (g in tracks.groups) {
                if (g.type != C.TRACK_TYPE_TEXT) continue
                for (i in 0 until g.length) {
                    if (g.getTrackFormat(i).id?.contains(id) == true) {
                        TrackDialog.select(p, C.TRACK_TYPE_TEXT, g, i)
                        pendingSubtitleId = null
                        return
                    }
                }
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            applyOrientation()
            updatePipParams()
        }

        override fun onPlayerError(error: PlaybackException) {
            MaterialAlertDialogBuilder(this@PlayerActivity)
                .setTitle("Cannot play this video")
                .setMessage("${error.errorCodeName}\n\n${error.cause?.message ?: error.message ?: ""}")
                .setPositiveButton("Close") { _, _ -> finish() }
                .apply {
                    if (player?.hasNextMediaItem() == true) {
                        setNegativeButton("Next video") { _, _ ->
                            player?.run { seekToNextMediaItem(); prepare(); play() }
                        }
                    }
                }
                .show()
        }
    }

    private fun updateTitle() {
        val p = player ?: return
        val index = p.currentMediaItemIndex
        b.title.text = items.getOrNull(index)?.title ?: ""
        b.subtitleLine.text = if (items.size > 1) "Video ${index + 1} of ${items.size}" else "wme"
        b.btnNext.alpha = if (p.hasNextMediaItem()) 1f else 0.35f
        b.btnPrev.alpha = 1f
    }

    // ---------------------------------------------------------------- resume

    private fun handleResume(autoNext: Boolean = false) {
        val p = player ?: return
        val key = currentKey ?: return
        hideResumeCard()
        val pos = resume.position(key)
        if (pos <= 0) {
            p.play()
            return
        }
        val mode = AppSettings.resumeMode(this)
        when (if (autoNext && mode == AppSettings.RESUME_ASK) AppSettings.RESUME_AUTO else mode) {
            AppSettings.RESUME_NEVER -> p.play()
            AppSettings.RESUME_AUTO -> {
                p.seekTo(pos)
                p.play()
                showResumeCard(pos, auto = true)
            }
            else -> {
                p.pause()
                showResumeCard(pos, auto = false)
            }
        }
    }

    private fun showResumeCard(pos: Long, auto: Boolean) {
        resumeCardWaiting = !auto
        b.resumeTitle.text = if (auto) "Resumed from ${formatTime(pos)}" else "Continue watching?"
        b.resumeSub.text = if (auto) "Want to watch from the start?" else "You stopped at ${formatTime(pos)}"
        b.btnResume.visibility = if (auto) View.GONE else View.VISIBLE
        b.btnResume.setOnClickListener {
            hideResumeCard()
            player?.run { seekTo(pos); play() }
        }
        b.btnStartOver.setOnClickListener {
            hideResumeCard()
            player?.run { seekTo(0); play() }
        }
        b.centerBar.visibility = View.INVISIBLE // the card takes the centre
        b.resumeCard.visibility = View.VISIBLE
        b.resumeCard.alpha = 0f
        b.resumeCard.translationY = 40f
        b.resumeCard.animate().alpha(1f).translationY(0f).setDuration(250).start()
        handler.removeCallbacks(hideResume)
        if (auto) handler.postDelayed(hideResume, 6000)
    }

    private fun hideResumeCard() {
        resumeCardWaiting = false
        handler.removeCallbacks(hideResume)
        b.resumeCard.visibility = View.GONE
        b.centerBar.visibility = View.VISIBLE
    }

    private fun saveCurrent() {
        val p = player ?: return
        val key = currentKey ?: return
        if (resumeCardWaiting) return // still at 0 while waiting; keep the old position
        resume.save(key, p.currentPosition, p.duration)
    }

    // ---------------------------------------------------------------- controls

    private fun setupControls() {
        b.btnBack.setOnClickListener { finish() }
        b.btnPlayPause.setOnClickListener {
            val p = player ?: return@setOnClickListener
            when {
                p.playbackState == Player.STATE_ENDED -> { p.seekTo(0); p.play() }
                p.isPlaying -> p.pause()
                else -> p.play()
            }
            scheduleHide()
        }
        b.btnRewind.setOnClickListener { player?.seekBack(); scheduleHide() }
        b.btnForward.setOnClickListener { player?.seekForward(); scheduleHide() }
        b.btnPrev.setOnClickListener {
            val p = player ?: return@setOnClickListener
            saveCurrent()
            if (p.hasPreviousMediaItem()) p.seekToPreviousMediaItem() else p.seekTo(0)
        }
        b.btnNext.setOnClickListener {
            val p = player ?: return@setOnClickListener
            if (p.hasNextMediaItem()) {
                saveCurrent()
                p.seekToNextMediaItem()
            }
        }
        b.chipSpeed.setOnClickListener { showSpeedSheet() }
        b.volumeLevel.max = GestureController.MAX_LEVEL
        b.chipAudio.setOnClickListener { player?.let { TrackDialog.showAudio(this, it) } }
        b.chipSubs.setOnClickListener {
            player?.let {
                TrackDialog.showSubtitles(
                    this, it,
                    onLoadFile = {
                        playAfterPicker = player?.isPlaying == true
                        pickSubtitle.launch(arrayOf("*/*"))
                    },
                    onStyle = { SubtitleHelper.showStyleDialog(this, b.playerView.subtitleView) },
                )
            }
        }
        b.chipLock.setOnClickListener { setLocked(true) }
        b.btnUnlock.setOnClickListener { setLocked(false) }
        b.chipRotate.setOnClickListener { showRotationSheet() }
        b.chipResize.setOnClickListener {
            if (zoom != 1f) {
                // First tap after a pinch: just undo the zoom.
                resetZoom()
                showInfo("Zoom reset", null)
                hideGestureUi()
                scheduleHide()
                return@setOnClickListener
            }
            resizeIndex = (resizeIndex + 1) % RESIZE_MODES.size
            b.playerView.resizeMode = RESIZE_MODES[resizeIndex]
            b.chipResize.text = RESIZE_NAMES[resizeIndex]
            showInfo(RESIZE_NAMES[resizeIndex], null)
            hideGestureUi()
            scheduleHide()
        }
        b.chipPip.setOnClickListener { enterPip() }

        b.seekBar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) b.position.text = formatTime(progress.toLong())
            }

            override fun onStartTrackingTouch(sb: SeekBar) {
                userSeeking = true
                handler.removeCallbacks(hideControls)
            }

            override fun onStopTrackingTouch(sb: SeekBar) {
                userSeeking = false
                player?.seekTo(sb.progress.toLong())
                scheduleHide()
            }
        })

        // Keep buttons away from the camera notch.
        ViewCompat.setOnApplyWindowInsetsListener(b.controls) { v, insets ->
            val i = insets.getInsets(WindowInsetsCompat.Type.displayCutout())
            v.setPadding(i.left, i.top, i.right, i.bottom)
            insets
        }
        b.root.post { layoutTapZones() }
    }

    /** Double-tap feedback panels take 35% of the width on each side. */
    private fun layoutTapZones() {
        b.root.post {
            val w = (b.root.width * 0.35f).toInt()
            b.tapLeft.layoutParams = b.tapLeft.layoutParams.apply { width = w }
            b.tapRight.layoutParams = b.tapRight.layoutParams.apply { width = w }
        }
    }

    private fun updateProgress() {
        val p = player ?: return
        if (userSeeking) return
        val dur = p.duration.takeIf { it != C.TIME_UNSET && it > 0 } ?: 0L
        b.seekBar.max = dur.toInt()
        b.seekBar.progress = p.currentPosition.toInt()
        b.seekBar.secondaryProgress = p.bufferedPosition.toInt()
        b.position.text = formatTime(p.currentPosition)
        b.duration.text = formatTime(dur)
    }

    private fun showSpeedSheet() {
        val p = player ?: return
        val current = p.playbackParameters.speed
        OptionSheet.show(
            this, "Playback speed",
            SPEEDS.map { OptionSheet.Option(speedLabel(it) + if (it == 1f) "  (Normal)" else "", selected = it == current) },
        ) { w ->
            p.setPlaybackSpeed(SPEEDS[w])
            b.chipSpeed.text = speedLabel(SPEEDS[w])
        }
    }

    private fun showRotationSheet() {
        OptionSheet.show(
            this, "Screen rotation",
            ORIENTATION_NAMES.mapIndexed { i, n ->
                OptionSheet.Option(n, ORIENTATION_SUBS[i], selected = i == orientationIndex)
            },
        ) { w ->
            orientationIndex = w
            b.chipRotate.text = ORIENTATION_NAMES[w]
            applyOrientation()
        }
    }

    private fun speedLabel(s: Float): String {
        if (s == s.toInt().toFloat()) return "${s.toInt()}x"
        return String.format(Locale.US, "%.2f", s).trimEnd('0') + "x"
    }

    private fun addSubtitle(uri: Uri) {
        val p = player ?: return
        val name = queryDisplayName(this, uri) ?: "subtitle.srt"
        val id = "ext${System.currentTimeMillis()}"
        val config = MediaItem.SubtitleConfiguration.Builder(uri)
            .setMimeType(SubtitleHelper.mimeFor(name))
            .setLabel(name)
            .setId(id)
            .setSelectionFlags(C.SELECTION_FLAG_DEFAULT)
            .build()
        val index = p.currentMediaItemIndex
        val item = items.getOrNull(index) ?: return
        val position = p.currentPosition
        val playing = p.playWhenReady
        item.extraSubs += config
        pendingSubtitleId = id
        p.replaceMediaItem(index, buildMediaItem(item))
        p.seekTo(index, position)
        p.playWhenReady = playing
        toast("Subtitle loaded: $name")
    }

    // ---------------------------------------------------------------- show / hide

    private fun setControlsVisible(visible: Boolean) {
        if (visible) {
            b.controls.animate().cancel()
            b.controls.alpha = 1f
            b.controls.visibility = View.VISIBLE
            scheduleHide()
        } else if (b.controls.visibility == View.VISIBLE) {
            b.controls.animate().alpha(0f).setDuration(200).withEndAction {
                b.controls.visibility = View.GONE
                b.controls.alpha = 1f
            }.start()
        }
    }

    private fun showControls() = setControlsVisible(true)

    private fun scheduleHide() {
        handler.removeCallbacks(hideControls)
        if (player?.isPlaying == true) handler.postDelayed(hideControls, HIDE_DELAY_MS)
    }

    private fun setLocked(lock: Boolean) {
        locked = lock
        if (lock) {
            b.controls.visibility = View.GONE
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LOCKED
            showUnlockBriefly()
        } else {
            handler.removeCallbacks(hideUnlock)
            b.unlockBox.visibility = View.GONE
            applyOrientation()
            showControls()
        }
    }

    private fun showUnlockBriefly() {
        b.unlockBox.visibility = View.VISIBLE
        handler.removeCallbacks(hideUnlock)
        handler.postDelayed(hideUnlock, 2500)
    }

    private fun applyOrientation() {
        if (locked) return
        val mode = ORIENTATIONS[orientationIndex]
        requestedOrientation = if (mode == -1) {
            val v = player?.videoSize
            if (v != null && v.width > 0 && v.height > 0 && v.height > v.width) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        } else mode
    }

    private fun goFullScreen() {
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowInsetsControllerCompat(window, window.decorView).apply {
            hide(WindowInsetsCompat.Type.systemBars())
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        }
    }

    private fun showInfo(main: String, sub: String?) {
        handler.removeCallbacks(hideGesture)
        b.infoMain.text = main
        b.infoSub.text = sub ?: ""
        b.infoSub.visibility = if (sub == null) View.GONE else View.VISIBLE
        b.gestureInfo.visibility = View.VISIBLE
    }

    // ---------------------------------------------------------------- GestureController.Ui

    override fun isLocked() = locked

    override fun onSingleTap() {
        if (locked) {
            showUnlockBriefly()
            return
        }
        setControlsVisible(b.controls.visibility != View.VISIBLE)
    }

    override fun onSkip(side: Int, totalSeconds: Int) {
        val panel = if (side < 0) b.tapLeft else b.tapRight
        val text = if (side < 0) b.tapLeftText else b.tapRightText
        text.text = "$totalSeconds seconds"
        panel.animate().cancel()
        panel.alpha = 1f
        panel.visibility = View.VISIBLE
        panel.animate().alpha(0f).setStartDelay(450).setDuration(300).withEndAction {
            panel.visibility = View.INVISIBLE
        }.start()
    }

    override fun onTogglePlay() {
        val p = player ?: return
        if (p.isPlaying) p.pause() else p.play()
        showInfo(if (p.playWhenReady) "Play" else "Pause", null)
        hideGestureUi()
    }

    override fun showBrightness(level: Float) {
        handler.removeCallbacks(hideGesture)
        b.brightnessLevel.level = level
        b.brightnessText.text = "${(level * 100).roundToInt()}%"
        b.brightnessBox.visibility = View.VISIBLE
    }

    override fun showVolume(level: Float) {
        handler.removeCallbacks(hideGesture)
        b.volumeLevel.level = level
        b.volumeText.text = "${(level * 100).roundToInt()}%"
        b.volumeText.setTextColor(getColor(if (level > 1f) R.color.wme_boost else android.R.color.white))
        b.volumeBox.visibility = View.VISIBLE
    }

    override fun getBoost() = boost

    override fun setBoost(boost: Float) {
        val v = boost.coerceIn(0f, GestureController.MAX_LEVEL - 1f)
        if (v == this.boost) return
        this.boost = v
        applyBoost()
    }

    /** Applies [boost] with LoudnessEnhancer on the player's audio session. */
    private fun applyBoost() {
        val p = player ?: return
        try {
            if (boost <= 0f) {
                enhancer?.enabled = false
                return
            }
            val e = enhancer ?: LoudnessEnhancer(p.audioSessionId).also { enhancer = it }
            e.setTargetGain((boost * MAX_BOOST_MB).roundToInt())
            e.enabled = true
        } catch (_: Exception) {
            // Some phones do not support the effect; the volume then stays at 100%.
            enhancer = null
        }
    }

    // Phone volume buttons: above 100% they change the boost instead.
    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (keyCode != KeyEvent.KEYCODE_VOLUME_UP && keyCode != KeyEvent.KEYCODE_VOLUME_DOWN) {
            return super.onKeyDown(keyCode, event)
        }
        val audio = getSystemService(AUDIO_SERVICE) as AudioManager
        val atMax = audio.getStreamVolume(AudioManager.STREAM_MUSIC) >= audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val up = keyCode == KeyEvent.KEYCODE_VOLUME_UP
        if ((up && atMax) || (!up && boost > 0f)) {
            setBoost(boost + if (up) BOOST_STEP else -BOOST_STEP)
            if (boost < 0.01f) setBoost(0f)
            showVolume(1f + boost)
            hideGestureUi()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onHoldFastStart(): Boolean {
        val p = player ?: return false
        if (!p.isPlaying) return false
        holdFast = true
        speedBeforeHold = p.playbackParameters.speed
        p.setPlaybackSpeed(HOLD_SPEED)
        b.fastBadge.visibility = View.VISIBLE
        b.touchLayer.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
        return true
    }

    override fun onHoldFastEnd() {
        if (!holdFast) return
        holdFast = false
        player?.setPlaybackSpeed(speedBeforeHold)
        b.fastBadge.visibility = View.GONE
    }

    override fun showSeek(target: Long, delta: Long, duration: Long) {
        val sign = if (delta >= 0) "+" else "-"
        showInfo("$sign${formatTime(abs(delta))}", "${formatTime(target)} / ${formatTime(duration)}")
    }

    override fun hideGestureUi() {
        handler.removeCallbacks(hideGesture)
        handler.postDelayed(hideGesture, 700)
    }

    override fun onZoom(scaleFactor: Float, dx: Float, dy: Float) {
        zoom = (zoom * scaleFactor).coerceIn(MIN_ZOOM, MAX_ZOOM)
        panX += dx
        panY += dy
        applyZoom()
        showInfo("Zoom ${(zoom * 100).roundToInt()}%", "Tap Fit to reset")
    }

    override fun onZoomEnd() {
        if (abs(zoom - 1f) < 0.05f) resetZoom() // snap back to normal
        hideGestureUi()
    }

    private fun resetZoom() {
        zoom = 1f
        panX = 0f
        panY = 0f
        applyZoom()
    }

    private fun applyZoom() {
        val v = b.playerView.videoSurfaceView ?: return
        // Do not let the picture slide away from the screen.
        val maxX = abs(zoom - 1f) * v.width / 2f
        val maxY = abs(zoom - 1f) * v.height / 2f
        panX = panX.coerceIn(-maxX, maxX)
        panY = panY.coerceIn(-maxY, maxY)
        v.scaleX = zoom
        v.scaleY = zoom
        v.translationX = panX
        v.translationY = panY
    }

    // ---------------------------------------------------------------- picture in picture (mini window)

    private fun pipSupported() = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    private fun pipParams(): PictureInPictureParams {
        val v = player?.videoSize
        var ratio = if (v != null && v.width > 0 && v.height > 0) Rational(v.width, v.height) else Rational(16, 9)
        // Android only allows ratios between 1:2.39 and 2.39:1.
        if (ratio.toFloat() > 2.39f) ratio = Rational(239, 100)
        if (ratio.toFloat() < 1 / 2.39f) ratio = Rational(100, 239)

        val playing = player?.isPlaying == true
        val action = RemoteAction(
            Icon.createWithResource(this, if (playing) R.drawable.ic_pause else R.drawable.ic_play),
            if (playing) "Pause" else "Play",
            if (playing) "Pause" else "Play",
            PendingIntent.getBroadcast(
                this, 0, Intent(ACTION_PIP_TOGGLE).setPackage(packageName),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )
        val builder = PictureInPictureParams.Builder()
            .setAspectRatio(ratio)
            .setActions(listOf(action))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(playing && !locked)
            builder.setSeamlessResizeEnabled(false)
        }
        return builder.build()
    }

    private fun updatePipParams() {
        if (!pipSupported() || player == null) return
        try {
            setPictureInPictureParams(pipParams())
        } catch (_: Exception) {
        }
    }

    private fun enterPip() {
        if (!pipSupported()) {
            toast("Mini window is not available on this phone")
            return
        }
        try {
            enterPictureInPictureMode(pipParams())
        } catch (_: Exception) {
            toast("Mini window (picture in picture) is turned off for wme in phone settings")
        }
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        // Android 12+ enters PiP by itself (setAutoEnterEnabled).
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && player?.isPlaying == true && !locked) enterPip()
    }

    override fun onPictureInPictureModeChanged(isInPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPip, newConfig)
        if (isInPip) {
            b.controls.visibility = View.GONE
            b.resumeCard.visibility = View.GONE
            hideGesture.run()
        }
        b.touchLayer.isEnabled = !isInPip
    }

    // ---------------------------------------------------------------- casting

    private fun setupCast() {
        val cast = CastHelper.context(this)
        castContext = cast
        if (cast == null) {
            b.btnCast.visibility = View.GONE // no Google Play Services
            return
        }
        CastButtonFactory.setUpMediaRouteButton(applicationContext, b.btnCast)
        cast.sessionManager.addSessionManagerListener(castListener, CastSession::class.java)
        b.btnStopCast.setOnClickListener { cast.sessionManager.endCurrentSession(true) }
        b.btnCastControls.setOnClickListener { startActivity(Intent(this, CastControlsActivity::class.java)) }
        // Opened again while the TV is still playing.
        cast.sessionManager.currentCastSession?.takeIf { it.isConnected }?.let { showCastCover(it) }
    }

    /** Sends the current video and the rest of the folder to the TV. */
    private fun startCasting(session: CastSession) {
        val p = player ?: return
        val client = session.remoteMediaClient ?: return
        val cast = castContext ?: return
        val base = CastServer.start(this)
        if (base == null) {
            toast("Connect the phone to Wi-Fi to cast")
            cast.sessionManager.endCurrentSession(true)
            return
        }
        CastHelper.stopServerWhenSessionEnds(cast)
        if (holdFast) onHoldFastEnd()
        saveCurrent()
        val start = p.currentMediaItemIndex.coerceIn(0, items.size - 1)
        val startPos = p.currentPosition.coerceAtLeast(0)
        p.pause()
        castItemIndex = start
        castPosition = startPos

        val end = minOf(items.size, start + MAX_CAST_QUEUE)
        val queue = (start until end).map { i ->
            val item = items[i]
            val subs = (SubtitleHelper.findSidecar(item.path) + item.extraSubs).map { it.uri to (it.label ?: "subtitle.srt") }
            CastHelper.queueItem(base, i, item.uri, item.title, subs)
        }
        val request = MediaLoadRequestData.Builder()
            .setQueueData(MediaQueueData.Builder().setItems(queue).setStartIndex(0).build())
            .setCurrentTime(startPos)
            .setAutoplay(true)
            .build()
        client.load(request).setResultCallback { r ->
            if (!r.status.isSuccess) toast("The TV could not play this video")
        }
        showCastCover(session)
        startActivity(Intent(this, CastControlsActivity::class.java))
    }

    private fun showCastCover(session: CastSession) {
        player?.pause()
        setControlsVisible(false)
        hideResumeCard()
        b.castTitle.text = "Playing on ${session.castDevice?.friendlyName ?: "TV"}"
        b.castSub.text = items.getOrNull(castItemIndex)?.title ?: ""
        b.castCover.visibility = View.VISIBLE
        session.remoteMediaClient?.let {
            it.removeProgressListener(castProgress)
            it.addProgressListener(castProgress, 1000)
        }
    }

    /** Casting stopped: continue on the phone from where the TV was (paused). */
    private fun castEnded() {
        b.castCover.visibility = View.GONE
        val p = player ?: return
        val i = castItemIndex
        if (i in items.indices) {
            if (i != p.currentMediaItemIndex) returningFromCast = true
            p.seekTo(i, castPosition)
            p.pause()
        }
        castItemIndex = -1
        showControls()
        toast("Casting stopped. Tap play to watch on the phone.")
    }

    private fun toast(text: String) = Toast.makeText(this, text, Toast.LENGTH_SHORT).show()
}
