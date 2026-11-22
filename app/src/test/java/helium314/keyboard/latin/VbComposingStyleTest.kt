// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.graphics.Color
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.UnderlineSpan
import androidx.core.content.edit
import dev.vibeboard.typing.ComposingStyle
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.FakeDictionary.word
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The composing text carries an invisible composing style (vb_hide_composing_underline), so editors add no underline of their own. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class,
    ShadowInputMethodManager2::class,
    ShadowInputMethodService::class,
    VbShadowKeyboardSwitcher::class,
    VbShadowHandler::class,
    VbShadowFacilitator::class,
    ShadowBinaryDictionaryUtils::class,
])
class VbComposingStyleTest : VbInputHarness() {
    private val composing get() = ShadowInputMethodService.composingTexts
    private val committed get() = ShadowInputMethodService.committedTexts

    private fun invisibleComposingSpans(text: CharSequence): List<BackgroundColorSpan> {
        val spanned = text as? Spanned ?: return emptyList()
        return spanned.getSpans(0, spanned.length, BackgroundColorSpan::class.java).filter {
            it.backgroundColor == Color.TRANSPARENT && spanned.getSpanFlags(it) and Spanned.SPAN_COMPOSING != 0
                && spanned.getSpanStart(it) == 0 && spanned.getSpanEnd(it) == spanned.length
        }
    }

    private fun hideOn() = latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_HIDE_COMPOSING_UNDERLINE, true) }

    private fun indicatorSpans(): List<CharSequence> = composing.filter { c ->
        c is Spanned && c.getSpans(0, c.length, android.text.style.SuggestionSpan::class.java).any { it.flags and android.text.style.SuggestionSpan.FLAG_AUTO_CORRECTION != 0 }
    }

    @Test fun `both settings are off by default, composing text is plain`() {
        assertFalse(VbTypingSettings.DEFAULT_HIDE_COMPOSING_UNDERLINE)
        assertFalse(VbTypingSettings.DEFAULT_AUTOCORRECT_INDICATOR)
        typeAt("hel")
        assertEquals("hel", text)
        assertTrue(composing.isNotEmpty())
        composing.forEach { assertFalse(it is Spanned, "'$it' has spans") }
    }

    @Test fun `with hiding on, every composing text carries one invisible composing span`() {
        hideOn()
        typeAt("hel")
        assertEquals("hel", text)
        assertTrue(composing.size >= 3)
        composing.forEach { assertEquals(1, invisibleComposingSpans(it).size, "'$it'") }
        assertEquals("hel", composing.last().toString())
    }

    @Test fun `committed text keeps no composing span`() {
        hideOn()
        FakeDictionary.typing["helo"] = listOf(word("hello", 10000), word("hell", 9000))
        typeAt("helo ")
        type("world, ")
        assertTrue(committed.isNotEmpty() || composing.isNotEmpty())
        committed.forEach { assertFalse(ComposingStyle.hasComposingStyle(it), "committed '$it'") }
        assertEquals("helo world,  ", text)
    }

    @Test fun `a resumed word is never rewritten to restyle it`() {
        hideOn()
        typeAt("helo ")
        val before = composing.size
        backspace()
        assertEquals("helo", text)
        assertEquals("helo", composer.typedWord)
        assertEquals(before, composing.size, "no text was written for the resumed word")
    }

    @Test fun `a word resumed from memory is not rewritten either`() {
        hideOn()
        latinIME.prefs().edit { putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false) }
        FakeDictionary.typing["monady"] = listOf(word("Monday", 700000), word("Money", 500000))
        typeAt("monady ")
        val before = composing.size
        backspace()
        assertTrue(composer.isResumedFromMemory)
        assertEquals("monday", text)
        assertEquals(before, composing.size)
    }

    @Test fun `the autocorrection indicator is off by default and shown when switched on`() {
        FakeDictionary.typing["monady"] = listOf(word("Monday", 700000), word("Money", 500000))
        typeAt("monady")
        assertTrue(suggestedWords.willAutoCorrect)
        assertEquals(0, indicatorSpans().size) // nothing flickers while typing
        composing.forEach { assertFalse(it is Spanned, "'$it'") }
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_AUTOCORRECT_INDICATOR, true) }
        setText("")
        typeAt("monady")
        assertTrue(indicatorSpans().isNotEmpty())
    }

    @Test fun `the indicator and the hiding style work together, the indicator is kept`() {
        hideOn()
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_AUTOCORRECT_INDICATOR, true) }
        FakeDictionary.typing["monady"] = listOf(word("Monday", 700000), word("Money", 500000))
        typeAt("monady")
        assertTrue(indicatorSpans().isNotEmpty())
        assertTrue(composing.all { ComposingStyle.hasComposingStyle(it) })
    }

    @Test fun `a composing style that is there already, like the autocorrection indicator, is kept`() {
        val indicator = SpannableString("hello")
        indicator.setSpan(UnderlineSpan(), 0, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE or Spanned.SPAN_COMPOSING)
        assertSame(indicator, ComposingStyle.style(indicator))
        val plain = ComposingStyle.style("hello")
        assertTrue(ComposingStyle.hasComposingStyle(plain))
        assertEquals("hello", plain.toString())
        assertEquals("", ComposingStyle.style("").toString())
        val suggestionOnly = SpannableString("hello")
        suggestionOnly.setSpan(UnderlineSpan(), 0, 5, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        assertEquals(1, invisibleComposingSpans(ComposingStyle.style(suggestionOnly)).size) // a span that is no composing style does not count
    }
}
