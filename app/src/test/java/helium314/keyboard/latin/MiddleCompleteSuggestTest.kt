// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.typing.VbComplete
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Middle completion ("Complete words with Space", vb_complete_space) through the real Suggest and InputLogic, with taps at the key centers and a small synthetic lexicon:
 * off, nothing differs from the stock strip and Space inserts the typed word; on, a completion that leads takes the middle slot and Space accepts it; a typed prefix that is
 * itself a likely word keeps the slot; Backspace right after undoes it like an autocorrection (and respects "Backspace reverts autocorrect").
 */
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
class MiddleCompleteSuggestTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of(
        "the" to 100000L, "there" to 20000L, "and" to 90000L, "hello" to 20000L, "world" to 20000L, "cat" to 8000L, "hat" to 5000L, "category" to 6000L,
        "tomorrow" to 9000L, "definitely" to 6000L, "because" to 40000L, "friend" to 9000L, "friends" to 3000L, "address" to 7000L,
        "beautiful" to 5000L, "worry" to 5000L, "to" to 90000L, "on" to 40000L, "i" to 80000L, "is" to 60000L,
        "not" to 2L, "noticed" to 100000L)   // "not" is a word, rare here on purpose: the completion would beat it by far if typed words could be replaced

    @BeforeTest fun setUp() {
        FakeDictionary.valid["the"] = 5000
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)
        }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null); DecoderShadow.ngramLoadRequests = 0
        DecoderShadow.installLexiconForTest(lexicon)
        VbComplete.resetForTest()
        VbCollect.data()?.clear()
        setText("")
    }

    @AfterTest fun tearDown() { DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset(); VbComplete.resetForTest() }

    private fun tapKey(ch: Char, dxP: Float = 0f, dyP: Float = 0f) {
        t += 180
        VbCollect.onTap(TestKb.tap(ch.code, t, dxP, dyP))
        key(ch.code)
    }

    private fun typeTaps(word: String) = word.forEach { tapKey(it) }

    private fun switchTo(middle: Boolean, completions: Boolean = false, revert: Boolean = false, decoder: Boolean = false) {
        latinIME.prefs().edit {
            putBoolean(VbTypingSettings.PREF_COMPLETE_SPACE, middle)
            putBoolean(VbTypingSettings.PREF_COMPLETIONS, completions)
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, decoder)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, revert)
        }
        setText("")
    }

    private val prefixes = listOf("tomo", "defin", "beca", "wor", "hel", "frie", "beau", "the", "ca")

    @Test fun theSettingIsOffByDefault() {
        assertFalse(VbTypingSettings.DEFAULT_COMPLETE_SPACE)
        assertEquals("vb_complete_space", VbTypingSettings.PREF_COMPLETE_SPACE)
    }

    @Test fun withTheSettingOffNothingChanges() {
        for (completions in listOf(false, true)) for (p in prefixes) {
            switchTo(false, completions)
            typeTaps(p)
            val s = strip
            assertEquals(p, s[1], "$p: the middle slot is the typed word with the setting off: $s")
            assertFalse(suggestedWords.willAutoCorrect, "$p: nothing to correct: $s")
            type(" ")
            assertEquals("$p ", text, "$p: Space inserts what was typed")
            setText("")
        }
    }

    @Test fun spaceAcceptsTheCompletionInTheMiddle() {
        switchTo(true)
        typeTaps("tomo")
        assertEquals(listOf("tomo", "tomorrow", "tomo"), listOf(strip[0], strip[1], strip[2]), "strip $strip")
        assertTrue(suggestedWords.willAutoCorrect)
        type(" ")
        assertEquals("tomorrow ", text)
    }

    @Test fun spaceAcceptsALongerWordFromAnyPrefixThatLeads() {
        switchTo(true)
        typeTaps("defin")
        assertEquals("definitely", strip[1], "strip $strip")
        type(" ")
        assertEquals("definitely ", text)
    }

    @Test fun aTypedPrefixThatIsAlreadyALikelyWordKeepsTheSlot() {
        switchTo(true)
        typeTaps("the")                    // "there" is a word but "the" is far likelier
        assertEquals("the", strip[1], "strip $strip")
        assertFalse(suggestedWords.willAutoCorrect)
        type(" ")
        assertEquals("the ", text)
        setText("")
        typeTaps("cat")                    // "category" does not lead "cat" by the margin
        assertEquals("cat", strip[1], "strip $strip")
        type(" ")
        assertEquals("cat ", text)
    }

    @Test fun aTypedWordIsNeverReplacedByACompletionOnSpace() {
        // "have you not": "not" is a word, "noticed" is far likelier by the scores, and Space still types "not"
        switchTo(true)
        setText("have you ")
        typeTaps("not")
        assertEquals("not", strip[1], "strip $strip")
        assertFalse(suggestedWords.willAutoCorrect)
        type(" ")
        assertEquals("have you not ", text)
    }

    @Test fun anImportedOrDictionaryWordIsNeverReplacedEither() {
        // "tomo" is no word of the main lexicon (it completes to "tomorrow" in another test) but a word of a dictionary: it stays
        FakeDictionary.valid["tomo"] = 5000
        try {
            switchTo(true)
            typeTaps("tomo")
            assertEquals("tomo", strip[1], "strip $strip")
            type(" ")
            assertEquals("tomo ", text)
        } finally { FakeDictionary.valid.remove("tomo") }
    }

    @Test fun aNonWordPrefixStillCompletes() {
        switchTo(true)
        typeTaps("noti")
        assertEquals("noticed", strip[1], "strip $strip")
        type(" ")
        assertEquals("noticed ", text)
    }

    @Test fun aFullWordIsNeverReplacedByItself() {
        switchTo(true)
        typeTaps("tomorrow")
        assertEquals("tomorrow", strip[1], "strip $strip")
        type(" ")
        assertEquals("tomorrow ", text)
    }

    @Test fun backspaceRightAfterUndoesItLikeAnAutocorrectionWhenThatIsOn() {
        switchTo(true, revert = true)
        typeTaps("tomo")
        type(" ")
        assertEquals("tomorrow ", text)
        backspace()
        assertEquals("tomo", text, "the typed prefix comes back")
        assertTrue("tomo" in strip, "strip $strip")
    }

    @Test fun backspaceKeepsTheWordWhenRevertingIsOff() {
        switchTo(true, revert = false)
        typeTaps("tomo")
        type(" ")
        assertEquals("tomorrow ", text)
        backspace()
        assertTrue(text.startsWith("tomorrow"), "the completed word stays (re-opened), as after any autocorrection with reverting off: '$text'")
    }

    @Test fun aPendingCorrectionIsLeftAlone() {
        // the decoder corrects "cst" (a slipped tap) to "cat": a completion never takes that slot
        switchTo(true, decoder = true)
        tapKey('c'); tapKey('s', dxP = -0.45f); tapKey('t')
        assertEquals("cat", strip[1], "strip $strip")
        type(" ")
        assertEquals("cat ", text)
    }
}
