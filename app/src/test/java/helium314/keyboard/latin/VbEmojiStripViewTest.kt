// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import dev.vibeboard.strip.EmojiStrip
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.suggestions.SuggestedWordInfo
import helium314.keyboard.latin.suggestions.SuggestedWords
import helium314.keyboard.latin.suggestions.SuggestionStripView
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertSame

/** The emoji in the real suggestion strip view: in the right slot, with the other two unchanged; the word it displaced is the first of the panel. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class VbEmojiStripViewTest {
    private val ime = Robolectric.setupService(LatinIME::class.java)
    private val input: View
    private val strip: SuggestionStripView

    init {
        input = ime.onCreateInputView()
        ime.updateSuggestionStripView(input)
        strip = LatinIME::class.java.getDeclaredField("mSuggestionStripView").apply { isAccessible = true }.get(ime) as SuggestionStripView
    }

    private fun info(w: String) = SuggestedWordInfo(w, "", 1, SuggestedWordInfo.KIND_CORRECTION, Dictionary.DICTIONARY_HARDCODED, 0, 0)
    private fun list(style: InputStyle, vararg w: String) = SuggestedWords(w.map { info(it) }, null, null, false, false, false, style, 0)
    private val suggestions get() = (SuggestionStripView::class.java.getDeclaredField("suggestionsStrip").apply { isAccessible = true }.get(strip) as ViewGroup)
    private fun slots(): List<String> = (0 until suggestions.childCount).map { suggestions.getChildAt(it) }.filterIsInstance<TextView>().map { it.text?.toString() ?: "" }
    private val more get() = SuggestionStripView::class.java.getDeclaredField("startIndexOfMoreSuggestions").apply { isAccessible = true }.getInt(strip)

    @Test fun `the emoji takes the right slot`() {
        val typing = list(InputStyle.TYPING, "pizza", "pizza", "pizzas", "piazza", "plaza")
        strip.setSuggestions(typing, false)
        assertEquals(listOf("pizzas", "pizza", "piazza"), slots()); assertEquals(4, more)
        strip.setSuggestions(typing, false, EmojiStrip.entry("🍕"))
        assertEquals(listOf("pizzas", "pizza", "🍕"), slots()); assertEquals(3, more, "the word it displaced comes first in the panel")
        strip.setSuggestions(typing, false)
        assertEquals(listOf("pizzas", "pizza", "piazza"), slots(), "and it is gone again")
        strip.setSuggestions(list(InputStyle.PREDICTION, "the", "a", "my"), false, EmojiStrip.entry("🍕"))
        assertEquals(listOf("a", "the", "🍕"), slots())
    }

    @Test fun `with one word or none the word stays in the middle`() {
        strip.setSuggestions(list(InputStyle.TYPING, "pizza", "pizza"), false, EmojiStrip.entry("🍕"))
        assertEquals(listOf("", "pizza", "🍕"), slots())
        strip.setSuggestions(list(InputStyle.PREDICTION), false, EmojiStrip.entry("🍕"))
        assertEquals(listOf("", "", "🍕"), slots())
    }

    @Test fun `a tap picks the emoji`() {
        val e = EmojiStrip.entry("🍕")
        var picked: SuggestedWordInfo? = null
        strip.setListener(object : SuggestionStripView.Listener {
            override fun pickSuggestionManually(word: SuggestedWordInfo?) { picked = word }
            override fun onCodeInput(primaryCode: Int, x: Int, y: Int, isKeyRepeat: Boolean) {}
            override fun removeSuggestion(word: String?) {}
            override fun removeExternalSuggestions() {}
            override fun onSwipeDownOnToolbar() {}
        }, input)
        strip.setSuggestions(list(InputStyle.TYPING, "pizza", "pizza", "pizzas", "piazza"), false, e)
        val views = (0 until suggestions.childCount).map { suggestions.getChildAt(it) }.filterIsInstance<TextView>()
        views.last().performClick()
        assertSame(e, picked)
        views.first().performClick()
        assertEquals("pizzas", picked?.word)
    }
}
