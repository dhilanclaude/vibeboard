// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.FixLog
import dev.vibeboard.collect.FixLook
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.personal.VbPersonal
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The unknown-word loop: a word that no dictionary has (a name, slang, a local term; here the made-up "zorbo") that the user fixes by hand: is it learned, when, and is it then
 * offered the next time a near-miss of it is typed? Synthetic text only. The numbers pinned here are the rule as it stands (docs/engine-decoder.md, "The unknown-word loop"):
 * a word is kept at a use, known to the decoder at its second kept use (a slip-like one needs more, see SlipEvidence), a restored one at once; a word fixed in place (re-opened,
 * changed, left by moving the cursor) counts as a kept use like a typed one; a re-opened word that was not changed counts as nothing.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [
    ShadowLocaleManagerCompat::class, ShadowInputMethodManager2::class, ShadowInputMethodService::class,
    VbShadowKeyboardSwitcher::class, VbShadowHandler::class, VbShadowFacilitator::class, ShadowBinaryDictionaryUtils::class,
])
class UnknownWordLoopTest : VbInputHarness() {
    private var t = 100_000L
    private var now = 200_000L
    private val lexicon = Lexicon.of("the" to 100000L, "and" to 90000L, "cat" to 8000L, "hat" to 5000L, "it" to 50000L, "is" to 60000L, "go" to 20000L, "to" to 90000L, "i" to 80000L,
        "see" to 20000L, "you" to 60000L, "now" to 20000L)

    @BeforeTest fun setUp() {
        FakeDictionary.valid["the"] = 5000
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, true)
            putBoolean(VbTypingSettings.PREF_COMPLETIONS, true)
        }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lexicon)
        VbPersonal.lockedForTest = false; VbPersonal.inlineForTest = true; VbPersonal.init(latinIME)
        VbCollect.data()?.clear()
        setText("")
    }

    @AfterTest fun tearDown() {
        VbPersonal.lockedForTest = null; VbPersonal.inlineForTest = false; VbPersonal.resetForTest()
        DecoderShadow.inlineForTest = false; DecoderShadow.nowForTest = null; DecoderShadow.reset(); LiveDecoder.reset()
    }

    private fun tapKey(ch: Char, dxP: Float = 0f, dyP: Float = 0f) { t += 180; VbCollect.onTap(TestKb.tap(ch.code, t, dxP, dyP)); key(ch.code) }
    private fun taps(w: String) = w.forEach { tapKey(it) }
    private fun uses(w: String) = VbPersonal.model.entryOf(w)?.get(0) ?: 0
    private fun known(w: String) = VbPersonal.model.userF(w) >= 0

    /** the decoder reads the user words again at the next idle moment (here: the clock moves past the refresh time) */
    private fun idle() { DecoderShadow.nowForTest = { now }; now += 70_000; DecoderShadow.idleCheckForTest(now); now += 4000 }

    /** "zorbo" typed with the o tapped on the l key's upper left: the slip the loop is for */
    private fun slipTyped() { taps("see zorb"); tapKey('l', dyP = -0.5f) }

    private fun typeOnce() { taps("see zorbo now "); setText("") }

    /** types the typo, then re-opens it with the cursor, deletes its last letter, types the right one, and leaves by moving the cursor to the end */
    private fun fixInPlace() {
        taps("see zorbl now ")
        setCursorPosition("see zorbl".length)
        backspace(); taps("o")
        assertEquals("see zorbo now ", text)
        setCursorPosition(text.length)
        setText("")
    }

    @Test fun aWordTypedOnceIsKeptButNotKnownAndNotOffered() {
        typeOnce()
        assertEquals(1, uses("zorbo"))
        assertTrue(!known("zorbo"), "one use is not enough: a single unnoticed typo gets no weight")
        idle()
        slipTyped(); val s = strip; taps(" ")
        assertEquals("see zorbl ", text, "a slip on a word kept once is left alone; strip $s")
        assertTrue("zorbo" !in s, "and not offered: $s")
    }

    @Test fun aWordTypedTwiceIsKnownCorrectedToAndOfferedAsCompletion() {
        typeOnce(); typeOnce()
        assertEquals(2, uses("zorbo"))
        assertTrue(known("zorbo"))
        idle()
        slipTyped(); val s = strip; taps(" ")
        assertEquals("see zorbo ", text, "the slip is corrected to the learned word; strip $s")
        setText("")
        taps("see zorb")
        val comp = strip
        assertTrue("zorbo" in comp.take(3), "the learned word is a top-3 completion of its beginning: $comp")
    }

    @Test fun aWordFixedByRetypingIsKeptOnceAndTheDeletedTypoIsNot() {
        taps("see zorbl "); repeat(6) { backspace() }; taps("zorbo now "); setText("")
        assertEquals(1, uses("zorbo"))
        assertEquals(0, uses("zorbl"), "deleted right after it was typed: never kept")
    }

    @Test fun aWordFixedInPlaceIsKept() {
        fixInPlace()
        assertEquals(1, uses("zorbo"), "re-opened, changed, left by the cursor: one kept use (it was never seen before this branch)")
        assertTrue(!known("zorbo"))
    }

    @Test fun twoFixesInPlaceMakeItKnownAndASlipIsCorrectedToIt() {
        fixInPlace(); fixInPlace()
        assertEquals(2, uses("zorbo"))
        assertTrue(known("zorbo"))
        idle()
        slipTyped(); val s = strip; taps(" ")
        assertEquals("see zorbo ", text, "strip $s entry ${VbPersonal.model.entryOf("zorbo")?.toList()} zorbl ${VbPersonal.model.entryOf("zorbl")?.toList()} f=${VbPersonal.model.userF("zorbo")}")
    }

    @Test fun aReopenedWordThatWasNotChangedIsNotKeptAgain() {
        taps("see zorbo now "); setText("")
        taps("see zorbo now ")
        setCursorPosition("see zorbo".length)        // re-opens the word
        setCursorPosition(text.length)                // and leaves it as it was
        setText("")
        assertEquals(2, uses("zorbo"), "typed twice, re-opened once: two uses, not three")
    }

    @Test fun aTypoFixedInPlaceToAnotherTypoIsStillOnlyOneUse() {
        taps("see zorbl now ")
        setCursorPosition("see zorbl".length)
        backspace(); taps("p")
        setCursorPosition(text.length); setText("")
        assertEquals(1, uses("zorbp"))
        assertTrue(!known("zorbp"), "the two-use rule still protects against learning a typo")
    }

    @Test fun nothingIsLearnedFromAnEditInAPasswordField() {
        setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD)
        taps("see zorbl now ")
        setCursorPosition("see zorbl".length)
        backspace(); taps("o")
        setCursorPosition(text.length); setText("")
        assertEquals(0, uses("zorbo"))
    }

    @Test fun theCountersSeparateTheGapFromABrokenLoop() {
        fun fix(how: Int, rank: Int, dict: Int) = FixLog(how, rank, null, 0, 0, dict, 5, 0, 0, 0, -1, -1, 0)
        assertEquals(listOf("unknownword.fix_target", "unknownword.fix_target_unseen"), FixLook.unknownWordCounters(fix(FixLook.RETYPED, -1, 0)))
        assertEquals(listOf("unknownword.fix_target", "unknownword.fix_target_known_missed"), FixLook.unknownWordCounters(fix(FixLook.CHANGED, -1, 2)))
        assertEquals(listOf("unknownword.fix_target", "unknownword.fix_target_generated"), FixLook.unknownWordCounters(fix(FixLook.PICKED, 3, 2)))
        assertTrue(FixLook.unknownWordCounters(fix(FixLook.RETYPED, -1, 1)).isEmpty(), "a main dictionary word is not an unknown word")
        assertTrue(FixLook.unknownWordCounters(fix(FixLook.RESTORED, -1, 0)).isEmpty(), "a restored word is the learn-on-restore path")
    }
}
