// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.fixmsg

import android.content.Context
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings

/**
 * The panel of "fix this message" (docs/engine-decoder.md, "Fix this message"), above the suggestion strip like the inspector's. It has four faces: a progress line while the
 * text is checked (with Cancel), a one-line summary of the fixes after they were applied ("3 fixes: receive, the, ... Tap to review", it goes by itself after a while), a
 * short message, and the REVIEW of the applied changes: one chip per change, a tap on a chip undoes that change, "Undo all" undoes the rest, "Close" leaves them.
 * It draws what [FixMessage] gives it and holds no text of its own beyond the views.
 */
class FixMessagePanel(context: Context) : LinearLayout(context) {
    enum class Mode { WORKING, MESSAGE, SUMMARY, REVIEW }
    /** one chip of the review: the change that was applied ([typed] is what was there, [proposed] what is there now), whether it can still be undone, and its words around */
    class Row(val id: Int, val typed: String, val proposed: String, val valid: Boolean, val before: String, val after: String)

    var mode = Mode.MESSAGE
        private set
    private val fg: Int = Settings.getValues().mColors.get(ColorType.KEY_TEXT)
    private val bg: Int = Settings.getValues().mColors.get(ColorType.STRIP_BACKGROUND) or -0x1000000
    private val title = text(15f, bold = true)
    private val body = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroll: ScrollView = CappedScroll(context)
    private val buttons = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL }

    init {
        orientation = VERTICAL
        setBackgroundColor(bg)
        tag = TAG
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        title.setPadding(dp(12), dp(8), dp(12), dp(4))
        addView(title, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        scroll.addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(buttons, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
    }

    /** the list scrolls; it never takes more than its share of the screen */
    private inner class CappedScroll(c: Context) : ScrollView(c) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val cap = (resources.displayMetrics.heightPixels * 0.40f).toInt().coerceAtMost(dp(360))
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST))
        }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun text(sp: Float, bold: Boolean = false) = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp); setTextColor(fg)
        if (bold) typeface = android.graphics.Typeface.DEFAULT_BOLD
    }

    private fun button(label: String, primary: Boolean, onClick: () -> Unit) = text(14f, bold = true).apply {
        this.text = label
        gravity = Gravity.CENTER
        setPadding(dp(16), dp(10), dp(16), dp(10))
        background = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            if (primary) setColor((fg and 0x00FFFFFF) or 0x33000000) else setStroke(dp(1), (fg and 0x00FFFFFF) or 0x66000000)
        }
        val lp = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { setMargins(dp(6), dp(4), dp(6), dp(8)) }
        layoutParams = lp
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun reset(t: String, m: Mode) {
        mode = m; title.text = t; body.removeAllViews(); buttons.removeAllViews()
        scroll.visibility = View.VISIBLE; buttons.visibility = View.VISIBLE
        title.setOnClickListener(null); title.isClickable = false; setOnClickListener(null); isClickable = false
    }

    fun showWorking(onCancel: () -> Unit) {
        reset(context.getString(R.string.vb_fixmsg_working), Mode.WORKING)
        buttons.addView(button(context.getString(R.string.vb_fixmsg_cancel), false, onCancel))
    }

    fun showMessage(message: String, onClose: () -> Unit) {
        reset(message, Mode.MESSAGE)
        buttons.addView(button(context.getString(R.string.vb_fixmsg_close), false, onClose))
    }

    /** the fixes were applied: one line naming them; a tap anywhere on it opens the review */
    fun showSummary(summary: String, onOpen: () -> Unit) {
        reset(summary, Mode.SUMMARY)
        scroll.visibility = View.GONE; buttons.visibility = View.GONE
        title.setPadding(dp(12), dp(10), dp(12), dp(10))
        isClickable = true; setOnClickListener { onOpen() }
        contentDescription = summary
    }

    /** the applied changes: [onUndoOne] gets the id of the chip tapped, [onUndoAll] and [onClose] the buttons */
    fun showReview(rows: List<Row>, onUndoOne: (Int) -> Unit, onUndoAll: () -> Unit, onClose: () -> Unit) {
        reset(context.resources.getQuantityString(R.plurals.vb_fixmsg_review, rows.size, rows.size), Mode.REVIEW)
        title.setPadding(dp(12), dp(8), dp(12), dp(4))
        for (r in rows) {
            val row = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(2), dp(10), dp(2)) }
            val chip = text(15f, bold = true).apply {
                this.text = r.proposed + " ← " + r.typed
                setPadding(dp(12), dp(8), dp(12), dp(8))
                contentDescription = this.text
                background = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    if (r.valid) setColor((fg and 0x00FFFFFF) or 0x33000000) else setStroke(dp(1), (fg and 0x00FFFFFF) or 0x66000000)
                }
                if (r.valid) { isClickable = true; isFocusable = true; setOnClickListener { onUndoOne(r.id) } }
                else { alpha = 0.45f; paintFlags = paintFlags or Paint.STRIKE_THRU_TEXT_FLAG }
            }
            val ctx = text(13f).apply {
                this.text = if (r.valid) "…" + r.before.trimEnd() + " [" + r.proposed + "] " + r.after.trimStart() + "…" else context.getString(R.string.vb_fixmsg_row_changed)
                setPadding(dp(8), 0, 0, 0); alpha = 0.7f
                maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            }
            row.addView(chip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            row.addView(ctx, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            body.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        buttons.addView(button(context.getString(R.string.vb_fixmsg_close), false, onClose))
        buttons.addView(button(context.getString(R.string.vb_fixmsg_undo_all), true, onUndoAll))
    }

    companion object { const val TAG = "vb_fix_message_panel" }
}

/** Where the panel lives: the first child of the strip's frame, above the strip (the inspector's place). */
object FixPanelUi {
    private fun frameOf(strip: View): ViewGroup? = (strip.parent?.parent as? ViewGroup)

    @JvmStatic fun panelOf(strip: View): FixMessagePanel? = frameOf(strip)?.findViewWithTag<View>(FixMessagePanel.TAG) as? FixMessagePanel

    @JvmStatic fun show(strip: View): FixMessagePanel {
        panelOf(strip)?.let { return it }
        val p = FixMessagePanel(strip.context)
        (frameOf(strip) as? LinearLayout)?.addView(p, 0)
        return p
    }

    @JvmStatic fun hide(p: FixMessagePanel) { (p.parent as? ViewGroup)?.removeView(p) }

    @JvmStatic fun remove(strip: View) { panelOf(strip)?.let { hide(it) } }

    /** the height of the open panel in [root] (the input view): it is content, so the touchable region and the visible top start above it */
    @JvmStatic fun heightOf(root: View): Int = (root.findViewWithTag<View>(FixMessagePanel.TAG))?.let { if (it.isShown) it.height else 0 } ?: 0
}
