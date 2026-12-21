package com.wme.player

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.media.AudioManager
import android.os.SystemClock
import android.provider.Settings
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import androidx.media3.common.Player
import kotlin.math.abs

/**
 * Player gestures:
 *  - left half vertical swipe  -> brightness
 *  - right half vertical swipe -> volume
 *  - horizontal swipe          -> seek
 *  - double tap left/right     -> -10 s / +10 s (keep tapping to add more), centre -> play/pause
 *  - two-finger pinch / move   -> zoom and pan the video
 *  - press and hold            -> play at 2x until the finger is lifted
 *
 * Volume goes from 0 to 2: 0..1 is the phone volume, 1..2 is the extra boost (up to 200%).
 */
class GestureController(
    private val activity: Activity,
    private val view: View,
    private val player: () -> Player?,
    private val ui: Ui,
) {
    interface Ui {
        fun isLocked(): Boolean
        fun onSingleTap()
        fun onSkip(side: Int, totalSeconds: Int)
        fun onTogglePlay()
        fun showBrightness(level: Float)
        fun showVolume(level: Float)
        fun showSeek(target: Long, delta: Long, duration: Long)
        fun hideGestureUi()
        fun onZoom(scaleFactor: Float, dx: Float, dy: Float)
        fun onZoomEnd()
        fun getBoost(): Float
        fun setBoost(boost: Float)
        fun onHoldFastStart(): Boolean
        fun onHoldFastEnd()
    }

    private enum class Mode { NONE, BRIGHTNESS, VOLUME, SEEK, ZOOM, FAST }

    private val audio = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val maxVolume = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
    private val touchSlop = ViewConfiguration.get(activity).scaledTouchSlop

    private var mode = Mode.NONE
    private var startBrightness = 0.5f
    private var startVolume = 0f
    private var seekStart = 0L
    private var seekTarget = 0L

    // Repeated-tap skipping.
    private var skipSide = 0
    private var skipUntil = 0L
    private var skipTotal = 0
    private var tapConsumed = false

    private fun zone(e: MotionEvent): Int = when {
        e.x < view.width / 3f -> -1
        e.x > view.width * 2 / 3f -> 1
        else -> 0
    }

    private fun skip(side: Int) {
        val p = player() ?: return
        val now = SystemClock.uptimeMillis()
        if (now > skipUntil || side != skipSide) skipTotal = 0
        skipSide = side
        skipTotal += SKIP_SECONDS
        skipUntil = now + CHAIN_MS
        val dur = p.duration
        var target = p.currentPosition + side * SKIP_SECONDS * 1000L
        target = target.coerceAtLeast(0)
        if (dur > 0) target = target.coerceAtMost(dur)
        p.seekTo(target)
        ui.onSkip(side, skipTotal)
    }

    private val detector = GestureDetector(activity, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            // Keep tapping on the same side after a double tap = skip more.
            if (!ui.isLocked() && SystemClock.uptimeMillis() < skipUntil && zone(e) == skipSide && skipSide != 0) {
                skip(skipSide)
                tapConsumed = true
            }
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            if (tapConsumed) {
                tapConsumed = false
                return true
            }
            ui.onSingleTap()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            tapConsumed = false
            if (ui.isLocked()) {
                ui.onSingleTap()
                return true
            }
            val side = zone(e)
            if (side == 0) ui.onTogglePlay() else skip(side)
            return true
        }

        override fun onLongPress(e: MotionEvent) {
            if (ui.isLocked() || mode != Mode.NONE || e.pointerCount > 1) return
            if (ui.onHoldFastStart()) mode = Mode.FAST
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            if (e1 == null || ui.isLocked() || mode == Mode.ZOOM || mode == Mode.FAST || e2.pointerCount > 1) return false
            val totalX = e2.x - e1.x
            val totalY = e2.y - e1.y
            if (mode == Mode.NONE) {
                if (abs(totalX) < touchSlop && abs(totalY) < touchSlop) return false
                // Ignore swipes that start at the very top/bottom: those open system bars.
                val h = view.height
                if (e1.y < h * EDGE || e1.y > h * (1 - EDGE)) return false
                mode = when {
                    abs(totalX) > abs(totalY) -> Mode.SEEK
                    e1.x < view.width / 2f -> Mode.BRIGHTNESS
                    else -> Mode.VOLUME
                }
                startMode()
            }
            when (mode) {
                Mode.BRIGHTNESS -> {
                    val v = (startBrightness - totalY / (view.height * 0.7f)).coerceIn(0.01f, 1f)
                    val lp = activity.window.attributes
                    lp.screenBrightness = v
                    activity.window.attributes = lp
                    ui.showBrightness(v)
                }
                Mode.VOLUME -> {
                    // A full swipe (70% of the height) moves 0% -> 100%; keep going for the boost.
                    val v = (startVolume - totalY / (view.height * 0.7f)).coerceIn(0f, MAX_LEVEL)
                    val phone = if (v >= 1f) maxVolume else Math.round(v * maxVolume)
                    try {
                        audio.setStreamVolume(AudioManager.STREAM_MUSIC, phone, 0)
                    } catch (_: SecurityException) {
                    }
                    ui.setBoost((v - 1f).coerceAtLeast(0f))
                    ui.showVolume(v)
                }
                Mode.SEEK -> {
                    val p = player() ?: return true
                    val delta = (totalX / view.width * SEEK_FULL_WIDTH_MS).toLong()
                    val dur = p.duration
                    seekTarget = (seekStart + delta).coerceAtLeast(0)
                    if (dur > 0) seekTarget = seekTarget.coerceAtMost(dur)
                    ui.showSeek(seekTarget, seekTarget - seekStart, dur.coerceAtLeast(0))
                }
                Mode.NONE, Mode.ZOOM, Mode.FAST -> Unit
            }
            return true
        }
    })

    private val scaleDetector = ScaleGestureDetector(activity, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        private var lastX = 0f
        private var lastY = 0f

        override fun onScaleBegin(d: ScaleGestureDetector): Boolean {
            if (ui.isLocked()) return false
            mode = Mode.ZOOM // a pinch cancels any one-finger swipe
            lastX = d.focusX
            lastY = d.focusY
            return true
        }

        override fun onScale(d: ScaleGestureDetector): Boolean {
            ui.onZoom(d.scaleFactor, d.focusX - lastX, d.focusY - lastY)
            lastX = d.focusX
            lastY = d.focusY
            return true
        }

        override fun onScaleEnd(d: ScaleGestureDetector) = ui.onZoomEnd()
    })

    private fun startMode() {
        when (mode) {
            Mode.BRIGHTNESS -> {
                val current = activity.window.attributes.screenBrightness
                startBrightness = if (current >= 0) current else try {
                    Settings.System.getInt(activity.contentResolver, Settings.System.SCREEN_BRIGHTNESS) / 255f
                } catch (_: Exception) {
                    0.5f
                }
            }
            Mode.VOLUME -> {
                val phone = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
                startVolume = if (phone >= maxVolume) 1f + ui.getBoost() else phone.toFloat() / maxVolume
            }
            Mode.SEEK -> {
                seekStart = player()?.currentPosition ?: 0L
                seekTarget = seekStart
            }
            Mode.NONE, Mode.ZOOM, Mode.FAST -> Unit
        }
    }

    init {
        @SuppressLint("ClickableViewAccessibility")
        view.setOnTouchListener { _, ev ->
            scaleDetector.onTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN && !ui.isLocked()) {
                // Second finger down: stop brightness/volume/seek, start zoom.
                if (mode == Mode.FAST) ui.onHoldFastEnd()
                else if (mode != Mode.NONE && mode != Mode.ZOOM) ui.hideGestureUi()
                mode = Mode.ZOOM
            }
            detector.onTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                if (mode == Mode.SEEK) player()?.seekTo(seekTarget)
                if (mode == Mode.FAST) ui.onHoldFastEnd()
                else if (mode != Mode.NONE) ui.hideGestureUi()
                mode = Mode.NONE
            }
            true
        }
    }

    companion object {
        private const val SKIP_SECONDS = 10
        private const val CHAIN_MS = 700L
        private const val SEEK_FULL_WIDTH_MS = 90_000f // a full-width swipe = 90 seconds
        private const val EDGE = 0.06f
        const val MAX_LEVEL = 2f // 200% volume
    }
}
