// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.typing.UrlWord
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
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * "Recognize web addresses while typing" (vb_url_mode) through the whole input path: the pieces of a web address typed in an ordinary field are not autocorrected by the keyboard's
 * own corrector or by the word decoder, and are not learned as words, while the setting is on; with it off everything is as before (a "www." address was corrected piece by piece,
 * and its pieces learned). Ordinary writing with periods and digits is never touched. The part of an address typed before the cue ("wrold" of "wrold.com") is an ordinary word
 * until the cue comes: it is still corrected. Synthetic words.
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
class UrlModeInputTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of("the" to 100000L, "and" to 90000L, "cat" to 8000L, "hat" to 5000L, "world" to 20000L, "hello" to 20000L, "to" to 90000L, "is" to 60000L, "see" to 5000L)

    @BeforeTest fun setup() {
        FakeDictionary.valid["the"] = 5000
        FakeDictionary.typing["wrold"] = listOf(word("world", 20000000))
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)
        }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lexicon)
        VbCollect.data()?.clear()
        setText("")
    }

    @AfterTest fun after() { DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset(); UrlWord.trust = UrlWord.DEFAULT; UrlWord.reset() }

    private fun tapKey(ch: Char, dxP: Float = 0f) { t += 180; VbCollect.onTap(TestKb.tap(ch.lowercaseChar().code, t, dxP, 0f)); key(ch.code) }
    /** letters are taps (the letter at [slipAt] lands on the neighbor), other characters plain keys */
    private fun tapText(s: String, slipAt: Int = -1) { for ((i, c) in s.withIndex()) if (c.isLetter()) tapKey(c, if (i == slipAt) -0.45f else 0f) else key(c.code) }

    private fun mode(on: Boolean, decoder: Boolean) {
        UrlWord.trust = on
        latinIME.prefs().edit { putBoolean(UrlWord.PREF, on); putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, decoder) }
        UrlWord.reset(); setText(""); VbShadowFacilitator.learnedWords.clear()
    }

    private fun typed(s: String): String { setText(""); UrlWord.reset(); VbShadowFacilitator.learnedWords.clear(); type(s); return text }
    private fun count(name: String): Long = VbCollect.data()!!.stats.counterTotal(name)

    @Test fun theKeyboardsOwnAutocorrectionLeavesTheAddressAloneOnlyWhileTheSettingIsOn() {
        mode(on = false, decoder = false)
        assertEquals("see https://wrold.org/wrold ", typed("see https://wrold.org/wrold "), "a scheme keeps the whole address one word: never corrected")
        assertEquals("see www.world.com/world ", typed("see www.wrold.com/wrold "), "off: a www. address was corrected piece by piece")
        assertEquals("see world.com/world ", typed("see wrold.com/wrold "))
        mode(on = true, decoder = false)
        assertEquals("see https://wrold.org/wrold ", typed("see https://wrold.org/wrold "))
        assertEquals("see www.wrold.com/wrold ", typed("see www.wrold.com/wrold "), "on: left alone")
        assertTrue(typed("see wrold.com/wrold ").endsWith(".com/wrold "), "on: what follows the domain ending is left alone (the first label came before the cue)")
        assertEquals("mail sam@wrold.org world ", typed("mail sam@wrold.org wrold "), "the word after the address is an ordinary word again")
    }

    @Test fun ordinaryWritingWithPeriodsAndDigitsIsCorrectedAsBefore() {
        val cases = listOf("wrold ", "e.g. wrold ", "3.14 wrold ", "U.S. wrold ", "and/or wrold ", "wait...wrold ", "at 10.30 wrold ", "end.Next wrold ", "github.c wrold ")
        mode(on = false, decoder = false)
        val off = cases.map { typed(it) }
        assertEquals("world ", off[0]); assertEquals("e.g. world ", off[1]); assertEquals("3.14 world ", off[2])
        mode(on = true, decoder = false)
        assertEquals(off, cases.map { typed(it) }, "the setting changes nothing for ordinary writing")
    }

    @Test fun theWordDecoderLeavesTheAddressAloneOnlyWhileTheSettingIsOn() {
        for ((on, prefix, expect) in listOf(Triple(false, "https://", "https://cat "), Triple(true, "https://", "https://cst "), Triple(false, "www.exa.org/", "www.exa.org/cat "),
            Triple(true, "www.exa.org/", "www.exa.org/cst "), Triple(true, "", "cat "), Triple(false, "", "cat "))) {
            mode(on, decoder = true)
            type(prefix); tapText("cst", 1); type(" ")
            assertEquals(expect, text, "setting $on, after \"$prefix\": the a slipped onto the s")
        }
    }

    @Test fun thePiecesOfAnAddressAreLearnedAsWordsOnlyWhileTheSettingIsOff() {
        mode(on = false, decoder = false)
        typed("see https://github.com/torvalds/linux ")
        assertTrue(VbShadowFacilitator.learnedWords.contains("https"), "off: the scheme was learned as a word")
        typed("see www.example.org/page ")
        assertTrue(VbShadowFacilitator.learnedWords.containsAll(listOf("www", "example")), "off: the pieces were learned: ${VbShadowFacilitator.learnedWords}")
        mode(on = true, decoder = false)
        typed("see https://github.com/torvalds/linux ")
        assertEquals(listOf("see"), VbShadowFacilitator.learnedWords, "on: only the ordinary word")
        typed("see www.example.org/page ")
        assertEquals(listOf("see"), VbShadowFacilitator.learnedWords, "on: no scheme, no piece")
        typed("hello and the cat ")
        assertTrue(VbShadowFacilitator.learnedWords.containsAll(listOf("hello", "cat")), "ordinary words are learned as before: ${VbShadowFacilitator.learnedWords}")
    }

    @Test fun theCountersSeparateWhatActedFromWhatWouldHave() {
        mode(on = true, decoder = true)
        val a0 = count("url.suppressed.autocorrect"); val d0 = count("url.suppressed.decoder"); val l0 = count("url.skipped_learn")
        type("see www.wrold.com/wrold ")
        assertTrue(count("url.suppressed.autocorrect") > a0, "the autocorrection left out is counted"); assertTrue(count("url.skipped_learn") > l0)
        type("www.exa.org/"); tapText("cst", 1); type(" ")
        assertTrue(count("url.suppressed.decoder") > d0, "the decoder's replacement left out is counted")
        mode(on = false, decoder = true)
        val a1 = count("url.would_suppress.autocorrect"); val w1 = count("url.would_skip_learn"); val a2 = count("url.suppressed.autocorrect")
        type("see www.wrold.com/wrold ")
        assertTrue(count("url.would_suppress.autocorrect") > a1, "off: the shadow counts what it would have left alone"); assertTrue(count("url.would_skip_learn") > w1)
        assertEquals(a2, count("url.suppressed.autocorrect"), "off: nothing acted")
        assertFalse(count("url.entries") == 0L)
    }
}
