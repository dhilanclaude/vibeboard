// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.collect.VbPosture
import dev.vibeboard.engine.decode.PostureLabel
import helium314.keyboard.keyboard.KeyDetector
import java.lang.ref.WeakReference

/**
 * "Show detected posture" (debug aid, off by default): a small badge on the keyboard with the posture the detector thinks the user types in (two
 * thumbs / right / left) and its probability, updated after every tap and swipe ([PostureLabel]). It sits in the free band below the lowest row of
 * keys (or, if there is none, above the top row), never over a key. Nothing is stored or exported; nothing is drawn where the machinery is off or no
 * field is open. Off: one volatile read per draw and per tap.
 */
object PostureBadge {
    const val PREF = "vb_show_posture"
    const val DEFAULT = false
    @Volatile @JvmField var enabled = DEFAULT
    @Volatile private var viewRef: WeakReference<View>? = null
    private val bg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(0xD0, 0x20, 0x20, 0x20) }
    private val fg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textAlign = Paint.Align.CENTER }
    private val rect = RectF()

    /** a tap or swipe moved the posterior (collector thread): redraw the badge */
    @JvmStatic fun changed() {
        if (!enabled) return
        val v = viewRef?.get() ?: return
        try { v.postInvalidate() } catch (_: Throwable) {}
    }

    /** from the keyboard view's onDraw */
    @JvmStatic fun draw(canvas: Canvas, view: View, detector: KeyDetector) {
        if (!enabled) return
        try {
            if (viewRef?.get() !== view) viewRef = WeakReference(view)
            if (!KeyViz.fieldOpen || !VbCollect.machinery()) return
            val kb = detector.keyboard ?: return
            val dm = view.resources.displayMetrics.density
            val text = PostureLabel.text(VbPosture.posterior(), VbPosture.live)
            if (text.isEmpty()) return
            val cy = detector.getTouchY(0)
            var top = Int.MAX_VALUE; var bottom = Int.MIN_VALUE
            for (k in kb.sortedKeys) { if (k.isSpacer) continue; top = minOf(top, k.y); bottom = maxOf(bottom, k.y + k.height) }
            if (top == Int.MAX_VALUE) return
            val ts = 11f * dm; fg.textSize = ts
            val h = ts + 6f * dm; val w = fg.measureText(text) + 14f * dm
            val belowTop = (bottom - cy).toFloat(); val aboveBottom = (top - cy).toFloat()
            val y0 = when {
                view.height - belowTop >= h + 2 * dm -> belowTop + 1 * dm              // the band under the last row
                aboveBottom >= h + 2 * dm -> aboveBottom - h - 1 * dm                    // else the band over the first row
                else -> return                                                          // no free band: nothing (never over a key)
            }
            val x0 = (view.width - w) / 2f
            rect.set(x0, y0, x0 + w, y0 + h)
            canvas.drawRoundRect(rect, h / 2, h / 2, bg)
            canvas.drawText(text, view.width / 2f, y0 + h / 2 + ts * 0.35f, fg)
        } catch (_: Throwable) {}
    }
}
