// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin.spellcheck

import android.view.textservice.SuggestionsInfo
import android.view.textservice.TextInfo
import androidx.core.content.edit
import dev.vibeboard.typing.VbSpellcheck
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/** vb_spellcheck_underline: off by default; off, the spell checker service answers "no typo" for every word on both the word and the sentence path. */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowLocaleManagerCompat::class, ShadowInputMethodManager2::class])
class VbSpellcheckUnderlineTest {
    private val service = Robolectric.setupService(AndroidSpellCheckerService::class.java)
    private val prefs get() = service.prefs()
    private val session get() = service.createSession() as AndroidSpellCheckerSession

    private fun setUnderline(on: Boolean) = prefs.edit { putBoolean(VbTypingSettings.PREF_SPELLCHECK_UNDERLINE, on) }

    private fun noTypo(info: SuggestionsInfo) =
        info.suggestionsAttributes and SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY != 0 &&
            info.suggestionsAttributes and SuggestionsInfo.RESULT_ATTR_LOOKS_LIKE_TYPO == 0 && info.suggestionsCount == 0

    @Test fun `off by default`() {
        prefs.edit { clear() }
        assertFalse(VbSpellcheck.underlineEnabled(prefs))
        assertFalse(VbTypingSettings.DEFAULT_SPELLCHECK_UNDERLINE)
        assertTrue(noTypo(session.onGetSuggestions(TextInfo("wrongg"), 5)))
    }

    @Test fun `off - word level answers no typo`() {
        setUnderline(false)
        for (w in listOf("wrongg", "hello", "xqzv", "it's", "a")) assertTrue(noTypo(session.onGetSuggestions(TextInfo(w), 5)), w)
    }

    @Test fun `off - sentence level answers no typo for every word`() {
        setUnderline(false)
        val result = session.onGetSentenceSuggestionsMultiple(arrayOf(TextInfo("wrongg wrods in a sentense", 7, 3), TextInfo("it's fine")), 5)!!
        assertEquals(2, result.size)
        var words = 0
        for (ssi in result) for (i in 0 until ssi!!.suggestionsCount) {
            assertTrue(noTypo(ssi.getSuggestionsInfoAt(i)), "info $i")
            words++
        }
        assertTrue(words >= 6, "words answered: $words")
    }

    @Test fun `on - the lookup runs again, answers differ from the no typo shortcut`() {
        setUnderline(true)
        assertTrue(VbSpellcheck.underlineEnabled(prefs))
        // no dictionary in the unit test: the service answers "not in dictionary" (flags 0), never the no-typo answer
        assertNotEquals(SuggestionsInfo.RESULT_ATTR_IN_THE_DICTIONARY, session.onGetSuggestions(TextInfo("wrongg"), 5).suggestionsAttributes)
    }

    @Test fun `a change of the preference takes effect on the same session without a restart`() {
        val s = session
        setUnderline(false)
        assertTrue(noTypo(s.onGetSuggestions(TextInfo("wrongg"), 5)))
        setUnderline(true)
        assertFalse(noTypo(s.onGetSuggestions(TextInfo("wrongg"), 5)))
        setUnderline(false)
        assertTrue(noTypo(s.onGetSuggestions(TextInfo("wrongg"), 5)))
    }
}
