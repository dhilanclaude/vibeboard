// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.keyboard.emoji

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.keyboard.KeyboardSwitcher
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.R
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The panel of the emoji search inside the keyboard, in the real input view: in the strip's place while the search is open, the strip back after it. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyboardEmojiSearchPanelTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val ks = KeyboardSwitcher.getInstance()
    private val root: View = latinIME.onCreateInputView().also { latinIME.updateSuggestionStripView(it) }

    init { ks.reloadMainKeyboard() }

    @BeforeTest fun reset() { KeyboardEmojiSearch.resetForTest(); RecentEmojis.clear() }
    @AfterTest fun close() { KeyboardEmojiSearch.end(); KeyboardEmojiSearch.resetForTest() }

    private val strip: View get() = root.findViewById(R.id.strip_container)
    private fun panel(): KeyboardEmojiSearchPanel? = root.findViewWithTag(KeyboardEmojiSearchPanel.TAG)

    private fun <T : View> find(v: View, c: Class<T>): List<T> {
        val out = ArrayList<T>()
        fun walk(x: View) { if (c.isInstance(x)) out.add(c.cast(x)!!); if (x is ViewGroup) for (i in 0 until x.childCount) walk(x.getChildAt(i)) }
        walk(v); return out
    }

    @Test fun `the panel takes the strip's place while the search is open`() {
        RecentEmojis.add("🎉"); RecentEmojis.add("😀")
        assertEquals(View.VISIBLE, strip.visibility, "the strip before")
        KeyboardEmojiSearch.start(latinIME)
        val p = assertNotNull(panel(), "the panel is in the input view")
        val frame = p.parent as ViewGroup
        assertEquals(frame.indexOfChild(strip) - 1, frame.indexOfChild(p), "right above the (hidden) strip, where the strip was")
        assertEquals(View.GONE, strip.visibility, "the strip is hidden")
        assertEquals(View.VISIBLE, ks.mainKeyboardView!!.visibility, "the letters are shown")
        // the empty search shows the recent emoji as keys of the row
        val row = find(p, EmojiPageKeyboardView::class.java).single()
        assertEquals(listOf("😀", "🎉"), row.keyboard!!.sortedKeys.map { it.label }.take(2))
        // the query, as typed
        latinIME.onTextInput("cat")
        assertTrue(find(p, TextView::class.java).any { it.text.toString() == "cat" }, "the query is shown")
    }

    @Test fun `the caret is at the start of the empty field, before the hint, and at the end of what is typed`() {
        KeyboardEmojiSearch.start(latinIME)
        val q = assertNotNull(panel()).queryView
        fun layout() { q.measure(View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(80, View.MeasureSpec.EXACTLY)); q.layout(0, 0, 600, 80) }
        layout()
        assertTrue(q.hint.isNotEmpty(), "the hint is shown")
        assertEquals(q.compoundPaddingLeft.toFloat(), assertNotNull(q.caretX()), "empty: at the start, not after the hint")
        latinIME.onTextInput("c"); layout()
        val one = assertNotNull(q.caretX())
        latinIME.onTextInput("at"); layout()
        val three = assertNotNull(q.caretX())
        assertTrue(one > q.compoundPaddingLeft && three > one, "it follows the text: $one, $three")
        assertTrue(three < q.compoundPaddingLeft + q.paint.measureText(q.hint.toString()), "right after \"cat\", not after the hint")
    }

    @Test fun `picking an emoji keeps the panel`() {
        KeyboardEmojiSearch.start(latinIME)
        latinIME.onTextInput("cat")
        KeyboardEmojiSearch.pick("🐱")
        assertNotNull(panel(), "the panel stays")
        assertEquals(View.GONE, strip.visibility)
    }

    @Test fun `closing the search puts the strip back and removes the panel`() {
        KeyboardEmojiSearch.start(latinIME)
        assertNotNull(panel())
        KeyboardEmojiSearch.back()
        assertNull(panel(), "no panel")
        assertEquals(View.GONE, ks.mainKeyboardView!!.visibility, "back to the emoji palette: the letters are hidden (the view is not attached in the test, so isShown cannot tell)")
        KeyboardEmojiSearch.start(latinIME)
        assertNotNull(panel())
        latinIME.onWindowHidden()
        assertNull(panel(), "hidden: no panel")
        assertEquals(View.VISIBLE, strip.visibility, "the strip back for the next time the keyboard shows")
    }

    @Test fun `a new input view (a rotation) gets the panel again while the search is open`() {
        KeyboardEmojiSearch.start(latinIME)
        val newRoot = latinIME.onCreateInputView().also { latinIME.updateSuggestionStripView(it) }
        ks.reloadMainKeyboard()
        assertNotNull(newRoot.findViewWithTag<View>(KeyboardEmojiSearchPanel.TAG))
        assertEquals(View.GONE, newRoot.findViewById<View>(R.id.strip_container).visibility)
    }
}
