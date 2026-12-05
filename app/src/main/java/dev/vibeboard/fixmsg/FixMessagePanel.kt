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
import dev.vibeboard.engine.fixmsg.Proposal
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings

/**
 * The panel of "fix this message" (docs/engine-decoder.md, "Fix this message"), above the suggestion strip like the inspector's: a title, the changes as chips in message order
 * (tap a chip to turn that change off, tap again to turn it on; the words around it are shown beside it), and the buttons Apply all and Cancel. After Apply: how many words
 * were fixed and Undo all, for a few seconds. It draws what [FixMessage] gives it and holds no text of its own beyond the views.
 */
class FixMessagePanel(context: Context) : LinearLayout(context) {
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

    private fun reset(t: String) { title.text = t; body.removeAllViews(); buttons.removeAllViews() }

    fun showWorking(onCancel: () -> Unit) {
        reset(context.getString(R.string.vb_fixmsg_working))
        buttons.addView(button(context.getString(R.string.vb_fixmsg_cancel), false, onCancel))
    }

    fun showMessage(message: String, onClose: () -> Unit) {
        reset(message)
        buttons.addView(button(context.getString(R.string.vb_fixmsg_close), false, onClose))
    }

    fun showApplied(n: Int, onUndo: () -> Unit, onClose: () -> Unit) {
        reset(context.resources.getQuantityString(R.plurals.vb_fixmsg_fixed, n, n))
        buttons.addView(button(context.getString(R.string.vb_fixmsg_close), false, onClose))
        buttons.addView(button(context.getString(R.string.vb_fixmsg_undo_all), true, onUndo))
    }

    /** [rejected] is the state of the chips (true = turned off); [onToggle] flips one of them in the owner of the state */
    fun showPreview(list: List<Proposal>, rejected: BooleanArray, onToggle: (Int) -> Unit, onApply: () -> Unit, onCancel: () -> Unit) {
        reset("")
        val applyBtn = button("", true, onApply)
        fun count() = rejected.count { !it }
        fun refreshTitle() {
            title.text = context.resources.getQuantityString(R.plurals.vb_fixmsg_changes, list.size, list.size)
            applyBtn.text = context.getString(R.string.vb_fixmsg_apply_all, count())
            applyBtn.isEnabled = count() > 0
            applyBtn.alpha = if (count() > 0) 1f else 0.4f
        }
        for ((i, p) in list.withIndex()) {
            val row = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(2), dp(10), dp(2)) }
            val chip = text(15f, bold = true).apply {
                this.text = p.typed + " → " + p.proposed
                setPadding(dp(12), dp(8), dp(12), dp(8))
                isClickable = true; isFocusable = true
                contentDescription = this.text
            }
            val ctx = text(13f).apply {
                this.text = "…" + p.before.trimEnd() + " [" + p.typed + "] " + p.after.trimStart() + "…"
                setPadding(dp(8), 0, 0, 0); alpha = 0.7f
                maxLines = 2; ellipsize = android.text.TextUtils.TruncateAt.END
            }
            fun style() {
                val off = rejected[i]
                chip.alpha = if (off) 0.45f else 1f
                chip.paintFlags = if (off) chip.paintFlags or Paint.STRIKE_THRU_TEXT_FLAG else chip.paintFlags and Paint.STRIKE_THRU_TEXT_FLAG.inv()
                chip.background = GradientDrawable().apply {
                    cornerRadius = dp(16).toFloat()
                    if (off) setStroke(dp(1), (fg and 0x00FFFFFF) or 0x66000000) else setColor((fg and 0x00FFFFFF) or 0x33000000)
                }
            }
            style()
            chip.setOnClickListener { onToggle(i); style(); refreshTitle() }
            row.addView(chip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            row.addView(ctx, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            body.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        buttons.addView(button(context.getString(R.string.vb_fixmsg_cancel), false, onCancel))
        buttons.addView(applyBtn)
        refreshTitle()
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
