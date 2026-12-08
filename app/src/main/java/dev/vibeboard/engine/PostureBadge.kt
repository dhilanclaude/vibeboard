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
 * thumbs / right / left) and its probability, updated after every tap and swipe ([PostureLabel]). It sits at the left end of the space bar (a free spot: the bar's own label is centered), never over another key. Nothing is stored
 * or exported; nothing is drawn where the machinery is off or no
 * field is open. Off: one volatile read per draw and per tap.
 */
object PostureBadge {
    const val PREF = "vb_show_posture"
    const val DEFAULT = false
    @Volatile @JvmField var enabled = DEFAULT
    @Volatile private var viewRef: WeakReference<View>? = null
    // (made on first draw: nothing here may touch the Android classes, the posture code calls changed() in JVM unit tests too)
    private val bg by lazy { Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(0xF0, 0xFF, 0xD5, 0x4F) } }
    private val fg by lazy { Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK; textAlign = Paint.Align.CENTER } }
    private val rect by lazy { RectF() }
    private var logged = false
    private var nlog = 0
    private var last = ""

    /** a tap or swipe moved the posterior (collector thread): redraw the badge */
    @JvmStatic fun changed() {
        if (!enabled) return
        val v = viewRef?.get() ?: return
        try { v.postInvalidate() } catch (_: Throwable) {}
    }

    /** from the keyboard view's onDraw */
    @JvmStatic fun draw(canvas: Canvas, view: View, detector: KeyDetector) {
        if (!enabled) { if (last != "off") { last = "off"; dev.vibeboard.engine.DiagLog.d("VbBadge", "off") }; return }
        try {
            if (viewRef?.get() !== view) viewRef = WeakReference(view)
            if (!KeyViz.fieldOpen || !VbCollect.machinery()) { val s = "not drawn: field open ${KeyViz.fieldOpen} machinery ${VbCollect.machinery()}"; if (s != last) { last = s; dev.vibeboard.engine.DiagLog.d("VbBadge", s) }; return }
            if (!logged) { logged = true; dev.vibeboard.engine.DiagLog.d("VbBadge", "drawing") }
            val kb = detector.keyboard ?: run { dev.vibeboard.engine.DiagLog.d("VbBadge", "no keyboard"); return }
            val dm = view.resources.displayMetrics.density
            val text = PostureLabel.text(VbPosture.posterior(), VbPosture.live)
            if (text.isEmpty()) { dev.vibeboard.engine.DiagLog.d("VbBadge", "empty text"); return }
            val cy = detector.getTouchY(0); val cx = detector.getTouchX(0)
            var bar: helium314.keyboard.keyboard.Key? = null
            for (k in kb.sortedKeys) if (!k.isSpacer && dev.vibeboard.collect.VbTouch.mapKey(k.code) == 32 && (bar == null || k.width > bar.width)) bar = k
            if (bar == null) { dev.vibeboard.engine.DiagLog.d("VbBadge", "no space bar"); return }
            // the left end of the space bar (the bar's own label, if any, is centered; the badge is shrunk to at most half the bar)
            var ts = 11f * dm; fg.textSize = ts
            val maxW = bar.width * 0.5f - 8f * dm
            var w = fg.measureText(text) + 12f * dm
            if (w > maxW) { ts *= maxW / w; fg.textSize = ts; w = maxW }
            val h = ts + 6f * dm
            val x0 = (bar.x - cx) + 4f * dm
            val y0 = (bar.y - cy) + (bar.height - h) / 2f
            rect.set(x0, y0, x0 + w, y0 + h)
            if (last != "ok") { last = "ok"; dev.vibeboard.engine.DiagLog.d("VbBadge", "badge $text at $rect view ${view.width}x${view.height} clip ${canvas.clipBounds} bar ${bar.x},${bar.y} ${bar.width}x${bar.height} cx $cx cy $cy") }
            canvas.drawRoundRect(rect, h / 2, h / 2, bg)
            canvas.drawText(text, x0 + w / 2f, y0 + h / 2 + ts * 0.35f, fg)
        } catch (t: Throwable) { dev.vibeboard.engine.DiagLog.d("VbBadge", "draw failed: $t") }
    }
}
