// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.fixmsg

import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.test.core.app.ApplicationProvider
import dev.vibeboard.strip.PasteStrip
import helium314.keyboard.latin.R
import helium314.keyboard.latin.databinding.ClipboardSuggestionBinding
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Bug hunt 13 (accessibility): the keyboard's own views that Vibeboard added must be usable with TalkBack. Each test names what a TalkBack user met before the fix.
 */
@RunWith(RobolectricTestRunner::class)
class A11yKeyboardBughunt13Test {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun all(v: View): List<View> = listOf(v) + ((v as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { all(g.getChildAt(it)) } } ?: emptyList())
    private fun texts(v: View) = all(v).filterIsInstance<TextView>()
    private fun className(v: View): CharSequence? {
        val info = AccessibilityNodeInfoCompat.obtain()
        ViewCompat.onInitializeAccessibilityNodeInfo(v, info)
        return info.className
    }
    private fun measure(p: View) = p.measure(View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))

    @Test fun fixMessageStatusIsSpokenWhenItAppears() {
        // before: "Checking the message", "No changes found" and the summary were silent (no live region, no announcement)
        val p = FixMessagePanel(context)
        p.showWorking { }
        val status = texts(p).first { it.text.toString() == context.getString(R.string.vb_fixmsg_working) }
        assertEquals(View.ACCESSIBILITY_LIVE_REGION_POLITE, status.accessibilityLiveRegion)
    }

    @Test fun fixMessageButtonsAreButtonsAndAtLeast48dp() {
        // before: plain TextViews (read as text, not as buttons), the compact ones about 32 dp high
        val p = FixMessagePanel(context)
        val dp = context.resources.displayMetrics.density
        p.showWorking { }
        measure(p)
        val cancel = texts(p).first { it.text.toString() == context.getString(R.string.vb_fixmsg_cancel) }
        assertEquals(Button, className(cancel))
        assertTrue(cancel.measuredHeight >= (48 * dp).toInt(), "Cancel is ${cancel.measuredHeight} px high")
        p.showReview(listOf(FixMessagePanel.Row(0, "teh", "the", true, "see", "cat")), { }, { }, { })
        measure(p)
        for (label in listOf(R.string.vb_fixmsg_close, R.string.vb_fixmsg_undo_all)) {
            val b = texts(p).first { it.text.toString() == context.getString(label) }
            assertEquals(Button, className(b))
            assertTrue(b.measuredHeight >= (48 * dp).toInt(), "${b.text} is ${b.measuredHeight} px high")
        }
    }

    @Test fun reviewChipsAreSpokenAsWordsNotAsAnArrow() {
        // before: the description was "the ← teh" (the arrow is read as a symbol or not at all, and nothing says that a tap undoes the change)
        val p = FixMessagePanel(context)
        p.showReview(listOf(FixMessagePanel.Row(0, "teh", "the", true, "see", "cat"), FixMessagePanel.Row(1, "recieve", "receive", false, "will", "it")), { }, { }, { })
        val chips = texts(p).filter { it.text.contains("←") }
        assertEquals(2, chips.size)
        for (c in chips) assertFalse(c.contentDescription.contains("←"), "description ${c.contentDescription}")
        val valid = chips[0]
        assertTrue(valid.contentDescription.contains("Undo"), "${valid.contentDescription}")
        assertTrue(valid.contentDescription.contains("the") && valid.contentDescription.contains("teh"))
        assertEquals(Button, className(valid))
        // a change that can no longer be undone says so
        assertTrue(chips[1].contentDescription.contains("no longer"), "${chips[1].contentDescription}")
    }

    @Test fun pasteChipCloseButtonSaysDismissAndSensitiveClipsAreNotReadAsDots() {
        // before: the close button was announced as "Clipboard suggestion" (what it is not: it dismisses the chip) and a sensitive clip would read as "bullet bullet bullet bullet"
        val b = ClipboardSuggestionBinding.inflate(LayoutInflater.from(context), null, false)
        assertEquals(context.getString(R.string.vb_paste_chip_dismiss), b.clipboardSuggestionClose.contentDescription)
        assertNotNull(b.clipboardSuggestionClose.contentDescription)
        assertEquals("Paste: hello there", PasteStrip.spoken(context, "hello there", false))
        val hidden = PasteStrip.spoken(context, PasteStrip.preview("secret", true), true)
        assertFalse(hidden.contains(PasteStrip.SENSITIVE_PREVIEW), hidden)
        assertFalse(hidden.contains("secret"))
        assertTrue(hidden.startsWith("Paste"))
    }

    private companion object { const val Button = "android.widget.Button" }
}
