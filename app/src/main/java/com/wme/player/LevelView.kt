package com.wme.player

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import androidx.core.content.ContextCompat

/**
 * Thin vertical bar that shows a level (brightness / volume).
 * With [max] = 2 the part above 1 (the volume boost) is drawn in orange.
 */
class LevelView @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : View(context, attrs) {

    var max = 1f
        set(value) {
            field = value
            invalidate()
        }

    var level = 0f
        set(value) {
            field = value.coerceIn(0f, max)
            invalidate()
        }

    private val boostFill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, R.color.wme_boost) }

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x40FFFFFF }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = ContextCompat.getColor(context, R.color.wme_blue) }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        val r = w / 2f
        canvas.drawRoundRect(0f, 0f, w, h, r, r, track)
        val normal = level.coerceAtMost(1f) / max
        if (normal > 0f) canvas.drawRoundRect(0f, h * (1 - normal), w, h, r, r, fill)
        if (level > 1f) canvas.drawRoundRect(0f, h * (1 - level / max), w, h * (1 - 1f / max) + r, r, r, boostFill)
    }
}
