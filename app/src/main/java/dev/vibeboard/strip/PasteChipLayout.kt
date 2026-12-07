// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView

/**
 * The widths inside the paste chip of the suggestion strip, as pure functions (unit tested without a device). The chip is the clipboard icon with the clip's text,
 * and (while the clip is kept) the close button. When the room is short the close button is never cut: the text gives way first, then the icon, down to the close
 * button alone.
 */
object PasteChipFit {
    /**
     * The width the text part (icon and text) gets: what is left of [total] after the close button of [close] px; [iconPart] px is the least that still shows the
     * icon (its start padding, the icon and its end padding). Less room than that gives the text part no width at all, so that no half icon is drawn.
     */
    fun textWidth(total: Int, close: Int, iconPart: Int): Int {
        val room = total - close
        return if (room < iconPart) 0 else room
    }

    /** the close button's width: its own, never more than the chip's whole width */
    fun closeWidth(total: Int, close: Int): Int = minOf(close, maxOf(total, 0))
}

/**
 * The paste chip's layout: a horizontal row of the text part (first child, the icon is its start drawable) and the close button (last child, may be gone). The close
 * button is measured first and always gets its width; the text part takes what is left ([PasteChipFit]), and none of it when not even the icon fits.
 */
class PasteChipLayout @JvmOverloads constructor(context: Context, attrs: AttributeSet? = null) : LinearLayout(context, attrs) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        if (childCount < 2 || MeasureSpec.getMode(widthMeasureSpec) != MeasureSpec.EXACTLY) return
        val text = getChildAt(0) as? TextView ?: return
        val close = getChildAt(childCount - 1)
        if (close.visibility == View.GONE) return
        val total = measuredWidth - paddingLeft - paddingRight
        val closeW = PasteChipFit.closeWidth(total, close.measuredWidth)
        val icon = text.compoundDrawablesRelative[0]?.bounds?.width() ?: 0
        val iconPart = text.paddingStart + icon + text.paddingEnd + (if (icon > 0) text.compoundDrawablePadding else 0)
        val exact = { w: Int -> MeasureSpec.makeMeasureSpec(w, MeasureSpec.EXACTLY) }
        val childH = { c: View -> getChildMeasureSpec(heightMeasureSpec, paddingTop + paddingBottom, c.layoutParams.height) }
        // views between the text part and the close button (the clip's image) get what is left after the close button and the icon part, so they never push the close button out;
        // a second measuring pass with their clamped widths keeps the row's own total (which its layout reads, in a right to left row) right
        var left = maxOf(total - closeW - iconPart, 0)
        var middleW = 0
        val clamped = ArrayList<Pair<View, Int>>()
        for (i in 1 until childCount - 1) {
            val c = getChildAt(i)
            if (c.visibility == View.GONE) continue
            val lp = c.layoutParams as? MarginLayoutParams
            val margins = (lp?.leftMargin ?: 0) + (lp?.rightMargin ?: 0)
            val w = minOf(c.measuredWidth, maxOf(left - margins, 0))
            if (w != c.measuredWidth) clamped.add(c to w)
            left -= w + margins
            middleW += w + margins
        }
        if (clamped.isNotEmpty()) {
            val old = clamped.map { it.first.layoutParams.width }
            clamped.forEach { it.first.layoutParams.width = it.second }
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            clamped.forEachIndexed { i, p -> p.first.layoutParams.width = old[i] }
        }
        val textW = PasteChipFit.textWidth(total, closeW + middleW, iconPart)
        if (closeW != close.measuredWidth) close.measure(exact(closeW), childH(close))
        if (textW != text.measuredWidth) text.measure(exact(textW), childH(text))
    }
}
