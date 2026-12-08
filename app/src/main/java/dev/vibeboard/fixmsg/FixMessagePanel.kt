// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.fixmsg

import android.content.Context
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import androidx.core.view.AccessibilityDelegateCompat
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import android.widget.ScrollView
import android.widget.TextView
import helium314.keyboard.latin.R
import helium314.keyboard.latin.common.ColorType
import helium314.keyboard.latin.settings.Settings

/**
 * The panel of "fix this message" (docs/engine-decoder.md, "Fix this message"), above the suggestion strip like the inspector's. It has four faces. Three of them are STATUS rows
 * that all have the SAME FIXED HEIGHT ([statusHeightPx]) so that the keyboard does not change height, and the app behind it does not jump, when one replaces another while a word
 * flashes: the progress line while the text is checked (with Cancel), the one-line summary after the fixes were applied ("3 fixes: receive, the, ... Tap to review", it goes by itself
 * after a while), and a short message ("No changes found", with the note about a model it is not tuned for on a second line, cut off if it does not fit). The fourth is the REVIEW of the
 * applied changes, which the user opens: one chip per change, a tap on a chip undoes that change, "Undo all" undoes the rest. It draws what [FixMessage] gives it and holds no text of its own.
 */
class FixMessagePanel(context: Context) : LinearLayout(context) {
    enum class Mode { WORKING, MESSAGE, SUMMARY, REVIEW }
    /** one chip of the review: the change that was applied ([typed] is what was there, [proposed] what is there now), whether it can still be undone, and its words around */
    class Row(val id: Int, val typed: String, val proposed: String, val valid: Boolean, val before: String, val after: String)

    var mode = Mode.MESSAGE
        private set
    private val fg: Int = try { Settings.getValues().mColors.get(ColorType.KEY_TEXT) } catch (_: Throwable) { -0x1 }
    private val bg: Int = (try { Settings.getValues().mColors.get(ColorType.STRIP_BACKGROUND) } catch (_: Throwable) { 0x202020 }) or -0x1000000

    // the status face: one row of a fixed height, the text (two lines at most) and the buttons at its end
    private val statusRow = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
    private val statusText = text(14f, bold = true).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(12), 0, dp(8), 0)
        // TalkBack: "Checking the message", "No changes found" and the summary are spoken when they appear (no sight needed to learn that the fixes were applied)
        accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE }
    private val statusButtons = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }

    // the review face
    private val reviewBox = LinearLayout(context).apply { orientation = VERTICAL }
    private val reviewTitle = text(15f, bold = true).apply { setPadding(dp(12), dp(8), dp(12), dp(4)) }
    private val body = LinearLayout(context).apply { orientation = VERTICAL }
    private val scroll: ScrollView = CappedScroll(context)
    private val reviewButtons = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.END or Gravity.CENTER_VERTICAL }

    /** the height of every status row, in pixels */
    fun statusHeightPx() = dp(STATUS_HEIGHT_DP)

    init {
        orientation = VERTICAL
        setBackgroundColor(bg)
        tag = TAG
        layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
        statusRow.addView(statusText, LayoutParams(0, LayoutParams.MATCH_PARENT, 1f))
        statusRow.addView(statusButtons, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.MATCH_PARENT))
        addView(statusRow, LayoutParams(LayoutParams.MATCH_PARENT, statusHeightPx()))
        scroll.addView(body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        reviewBox.addView(reviewTitle, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        reviewBox.addView(scroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        reviewBox.addView(reviewButtons, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        addView(reviewBox, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        reviewBox.visibility = View.GONE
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

    /** a TextView that acts as a button: TalkBack says "button" (a plain TextView with a click listener is read as text) */
    private fun asButton(v: View) = ViewCompat.setAccessibilityDelegate(v, object : AccessibilityDelegateCompat() {
        override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfoCompat) {
            super.onInitializeAccessibilityNodeInfo(host, info)
            info.className = Button::class.java.name
        }
    })

    private fun button(label: String, primary: Boolean, compact: Boolean = false, onClick: () -> Unit) = text(14f, bold = true).apply {
        this.text = label
        gravity = Gravity.CENTER
        minimumHeight = dp(MIN_TARGET_DP); minimumWidth = dp(MIN_TARGET_DP) // a touch target of at least 48 dp (the compact buttons were about 32 dp high); the status row is 56 dp with the margins
        asButton(this)
        setPadding(dp(16), if (compact) dp(6) else dp(10), dp(16), if (compact) dp(6) else dp(10))
        background = GradientDrawable().apply {
            cornerRadius = dp(18).toFloat()
            if (primary) setColor((fg and 0x00FFFFFF) or 0x33000000) else setStroke(dp(1), (fg and 0x00FFFFFF) or 0x66000000)
        }
        layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { setMargins(dp(6), dp(4), dp(6), if (compact) dp(4) else dp(8)) }
        isClickable = true; isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun status(t: String, m: Mode) {
        mode = m
        statusRow.visibility = View.VISIBLE; reviewBox.visibility = View.GONE
        statusText.text = t
        statusButtons.removeAllViews()
        statusRow.setOnClickListener(null); statusRow.isClickable = false
        contentDescription = null
    }

    fun showWorking(onCancel: () -> Unit) {
        status(context.getString(R.string.vb_fixmsg_working), Mode.WORKING)
        statusButtons.addView(button(context.getString(R.string.vb_fixmsg_cancel), false, compact = true, onClick = onCancel))
    }

    fun showMessage(message: String, onClose: () -> Unit) {
        status(message, Mode.MESSAGE)
        statusButtons.addView(button(context.getString(R.string.vb_fixmsg_close), false, compact = true, onClick = onClose))
    }

    /** the fixes were applied: the same row; a tap anywhere on it opens the review */
    fun showSummary(summary: String, onOpen: () -> Unit) {
        status(summary, Mode.SUMMARY)
        statusRow.isClickable = true; statusRow.setOnClickListener { onOpen() }
        contentDescription = summary
    }

    /** the applied changes: [onUndoOne] gets the id of the chip tapped, [onUndoAll] and [onClose] the buttons */
    fun showReview(rows: List<Row>, onUndoOne: (Int) -> Unit, onUndoAll: () -> Unit, onClose: () -> Unit) {
        mode = Mode.REVIEW
        statusRow.visibility = View.GONE; reviewBox.visibility = View.VISIBLE
        reviewTitle.text = context.resources.getQuantityString(R.plurals.vb_fixmsg_review, rows.size, rows.size)
        body.removeAllViews(); reviewButtons.removeAllViews()
        for (r in rows) {
            val row = LinearLayout(context).apply { orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(dp(10), dp(2), dp(10), dp(2)) }
            val chip = text(15f, bold = true).apply {
                this.text = r.proposed + " ← " + r.typed
                setPadding(dp(12), dp(8), dp(12), dp(8))
                minimumHeight = dp(MIN_TARGET_DP)
                gravity = Gravity.CENTER_VERTICAL
                // spoken as words, not as an arrow
                contentDescription = context.getString(if (r.valid) R.string.vb_fixmsg_chip_desc else R.string.vb_fixmsg_chip_desc_changed, r.proposed, r.typed)
                if (r.valid) asButton(this)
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
                maxLines = 2; ellipsize = TextUtils.TruncateAt.END
            }
            row.addView(chip, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
            row.addView(ctx, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            body.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        reviewButtons.addView(button(context.getString(R.string.vb_fixmsg_close), false, onClick = onClose))
        reviewButtons.addView(button(context.getString(R.string.vb_fixmsg_undo_all), true, onClick = onUndoAll))
    }

    companion object {
        const val TAG = "vb_fix_message_panel"
        /** the height of the working, summary and message rows (two lines of 14 sp and a button fit) */
        const val STATUS_HEIGHT_DP = 56
        /** the smallest touch target of a button or chip of the panel */
        const val MIN_TARGET_DP = 48
    }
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
