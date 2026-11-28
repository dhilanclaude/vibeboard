// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import helium314.keyboard.keyboard.Keyboard

/**
 * Debug overlay drawn over the main keyboard view (switch vb_debug_overlay): the hit cell of every key, the tap points of
 * the current word and one line of text, [scoreLine], which the decoder fills with the candidate scores.
 */
object VbOverlay {
    /** One line of candidate scores for the composing word; set by whoever computes them (any thread). */
    @Volatile @JvmField var scoreLine: String? = null

    private val cellPaint by lazy { Paint().apply { style = Paint.Style.STROKE; strokeWidth = 1f; color = Color.argb(110, 255, 0, 255) } }
    private val spacePaint by lazy { Paint().apply { style = Paint.Style.FILL; color = Color.argb(90, 0, 200, 255) } }
    private val tapPaint by lazy { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL; color = Color.argb(220, 255, 40, 0) } }
    private val newestPaint by lazy { Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = 3f; color = Color.argb(255, 255, 255, 0) } }
    private val textPaint by lazy { Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 28f; color = Color.WHITE; setShadowLayer(4f, 0f, 0f, Color.BLACK) } }

    @JvmStatic fun draw(canvas: Canvas, keyboard: Keyboard?, paddingLeft: Int, paddingTop: Int) {
        if (keyboard == null || !VbCollect.overlayEnabled()) return
        try {
            canvas.save()
            canvas.translate(paddingLeft.toFloat(), paddingTop.toFloat())
            // the personal hit regions if they are in use: the cells moved to where the typist's thumbs land
            val hit = dev.vibeboard.engine.HitEngine.keyHitFor(keyboard)
            if (hit != null) {
                for (i in 0 until hit.size) canvas.drawRect(hit.left(i).toFloat(), hit.top(i).toFloat(), hit.right(i).toFloat(), hit.bottom(i).toFloat(), cellPaint)
                // the space bar's moved top edge, column by column (the bar's stock edge is the line the cells above end on)
                for (c in 0 until hit.spaceColumns) canvas.drawRect(hit.spaceLeft(c).toFloat(), hit.spaceTop(c).toFloat(), hit.spaceRight(c).toFloat(),
                    (hit.spaceTop(c) + hit.spaceShift(c)).toFloat(), spacePaint)
            } else for (k in keyboard.sortedKeys) {
                val r = k.hitBox
                canvas.drawRect(r.left.toFloat(), r.top.toFloat(), r.right.toFloat(), r.bottom.toFloat(), cellPaint)
            }
            val pts = VbCollect.recentTapPoints()
            for (i in 0 until pts.size / 2) canvas.drawCircle(pts[2 * i], pts[2 * i + 1], 7f, tapPaint)
            if (pts.size >= 2) canvas.drawCircle(pts[pts.size - 2], pts[pts.size - 1], 14f, newestPaint)
            scoreLine?.let { canvas.drawText(it, 8f, 30f, textPaint) }
            // which overlay this is (the key-target overlay labels itself on the first line)
            val name = "Debug overlay: hit cells, taps"
            canvas.drawText(name, keyboard.mOccupiedWidth - textPaint.measureText(name) - 8f, 62f, textPaint)
            // the posture detector's posterior and which centers decide (docs/engine-decoder.md, "Posture")
            canvas.drawText(VbPosture.overlayLine(), 8f, 94f, textPaint)
            canvas.restore()
        } catch (_: Throwable) {}
    }
}
