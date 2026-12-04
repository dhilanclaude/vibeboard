// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.shadow.SpaceRepair
import dev.vibeboard.shadow.StrayJoin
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
import kotlin.test.assertTrue

/**
 * Stray spaces (vb_repair_stray_spaces, dev.vibeboard.shadow.StrayJoin) through the real Suggest and InputLogic, with either corrector acting, synthetic
 * touch coordinates and a small fake lexicon: a tap on the space bar between two halves of a word, legitimate pairs, the restore, and Backspace over a
 * stray Space resuming the word as one (decided by the decoder when it acts). Decodes run at once.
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
class VbStrayJoinTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of(
        "the" to 100000L, "and" to 90000L, "hello" to 20000L, "world" to 20000L, "cat" to 8000L, "hat" to 5000L, "from" to 30000L, "form" to 6000L,
        "that" to 40000L, "it" to 50000L, "is" to 60000L, "go" to 20000L, "to" to 90000L, "on" to 40000L, "said" to 20000L, "i" to 80000L,
        "see" to 300000L, "you" to 900000L, "later" to 9000L, "good" to 30000L, "night" to 9000L, "nice" to 9000L, "work" to 20000L, "a" to 100000L,
        "keyboard" to 3000L, "important" to 6000L, "thing" to 20000L, "every" to 20000L, "day" to 30000L, "everyday" to 2000L, "way" to 40000L, "away" to 20000L, "dinner" to 20000L, "net" to 30000L, "when" to 60000L, "then" to 40000L)

    @BeforeTest fun setUp() {
        FakeDictionary.valid["the"] = 5000
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)   // the Vibeboard default
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, false)
            putBoolean(StrayJoin.PREF, true)
        }
        SpaceRepair.resetForTest(); SpaceRepair.runner = { it.run() }
        StrayJoin.resetForTest(); StrayJoin.runner = { it.run() }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lexicon)
        VbCollect.data()?.clear()
        setText("")
    }

    @AfterTest fun tearDown() { DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset(); SpaceRepair.resetForTest(); StrayJoin.resetForTest() }

    private fun tapKey(ch: Char, dxP: Float = 0f, dyP: Float = 0f, registered: Char = ch) {
        t += 180
        VbCollect.onTap(TestKb.tap(Character.toLowerCase(registered).code, t, dxP, dyP))
        key(registered.code)
    }
    private fun typeTaps(word: String) = word.forEach { tapKey(it) }
    /** a tap that registers as Space, [dyP] key widths above the bar's center */
    private fun space(dyP: Float = 0f) { t += 180; VbCollect.onTap(TestKb.tap(' '.code, t, 0f, dyP)); key(' '.code) }
    /** [a], a brush of the bar's upper part, [b], then an ordinary Space */
    private fun split(a: String, b: String) { typeTaps(a); space(-0.3f); typeTaps(b); space() }
    private fun counter(name: String) = VbCollect.data()!!.stats.counterTotal(name)
    private fun scorecard(metric: String) = (0..1023).sumOf { counter("sc.$it.$metric") }
    private fun switch(pref: String, on: Boolean) { latinIME.prefs().edit { putBoolean(pref, on) }; setText("") }

    @Test fun aWordCutByAStraySpaceIsJoinedWithTheKeyboardsOwnCorrectorActing() {
        split("hel", "lo")
        assertEquals("hello ", text)
        assertEquals(1L, counter(StrayJoin.C_JOINED))
        assertEquals(1L, scorecard("corr.strayspace"))
        assertEquals(0L, counter(StrayJoin.C_NOT_READY))
    }

    /** The first token's decode is taken over for the letters that follow it (the answer is the same: it is still joined, and the pairs below stay apart). */
    @Test fun theFirstTokensDecodeIsReusedForTheLettersThatFollowIt() {
        LiveDecoder.firstHits = 0; LiveDecoder.firstMisses = 0
        split("keyb", "oard")
        assertEquals("keyboard ", text)
        assertEquals(1L, counter(StrayJoin.C_JOINED))
        assertTrue(LiveDecoder.firstHits > 0, "the memo was used: reused ${LiveDecoder.firstHits}, computed ${LiveDecoder.firstMisses}")
    }

    @Test fun aWordCutByAStraySpaceIsJoinedWithTheDecoderActing() {
        switch(VbTypingSettings.PREF_DECODER_CORRECTS, true)
        split("keyb", "oard")
        assertEquals("keyboard ", text)
        assertEquals(1L, counter(StrayJoin.C_JOINED))
    }

    @Test fun aCapitalAtTheStartStays() {
        tapKey('H', registered = 'H'); typeTaps("el"); space(-0.3f); typeTaps("lo"); space()
        assertEquals("Hello ", text)
    }

    @Test fun withTheSettingOffNothingIsJoined() {
        switch(StrayJoin.PREF, false)
        split("hel", "lo")
        assertEquals("hel lo ", text)
        assertEquals(0L, counter(StrayJoin.C_JOINED))
    }

    @Test fun realPairsStayApart() {
        for ((a, b) in listOf("every" to "day", "a" to "way", "good" to "night", "see" to "you", "the" to "cat")) { typeTaps(a); space(); typeTaps(b); space() }
        assertEquals("every day a way good night see you the cat ", text)
        assertEquals(0L, counter(StrayJoin.C_JOINED))
    }

    @Test fun theStripRestoresTheTwoTokensAndTheyAreNotJoinedAgain() {
        split("hel", "lo")
        assertEquals("hello ", text)
        backspace()                                          // removes the Space and re-opens "hello"
        val shown = strip.take(suggestedWords.wordCountToShow)
        assertTrue("hel lo" in shown, "strip shows $shown (${strip})")
        pick("hel lo")
        assertTrue(text.startsWith("hel lo"), text)
        assertEquals(1L, counter(StrayJoin.C_RESTORED))
        setText(text.trimEnd() + " ")
        split("hel", "lo")
        assertTrue(text.endsWith("hel lo "), text)
        assertEquals(1L, counter(StrayJoin.C_JOINED), "blocked for the session")
    }

    /** the user notices the stray Space and backspaces over it: the word is resumed and decided as ONE word by the decoder, all its taps known */
    @Test fun backspaceOverAStraySpaceResumesTheWordForTheDecoder() {
        switch(VbTypingSettings.PREF_DECODER_CORRECTS, true)
        typeTaps("hel"); space(-0.3f)
        backspace()
        // the last letter slips onto i (its right edge, towards o): only a decoder that sees every tap of "helli" reads "hello"
        tapKey('l'); tapKey('o', dxP = 0.45f, registered = 'i'); space()
        assertEquals("hello ", text)
        assertEquals(0L, counter(StrayJoin.C_JOINED))
    }

    @Test fun backspaceOverAStraySpaceWithTheKeyboardsOwnCorrector() {
        typeTaps("hel"); space(-0.3f)
        backspace()
        typeTaps("lo"); space()
        assertEquals("hello ", text)
    }

    /** the tap meant for n lands on the bar just below its top edge, in n's column */
    private fun nOnTheBar() { t += 180; VbCollect.onTap(TestKb.tap('n'.code, t, 0f, (TestKb.cy(' '.code) - TestKb.cy('n'.code)) / TestKb.P * 0.55f, pressed = ' '.code)); key(' '.code) }

    @Test fun aLetterTapOnTheBarIsJoinedAsThatLetterWithTheKeyboardsOwnCorrector() {
        typeTaps("thi"); nOnTheBar(); typeTaps("g"); space()
        assertEquals("thing ", text)
        assertEquals(1L, counter(StrayJoin.C_JOINED_BY + "letter"))
    }

    @Test fun aLetterTapOnTheBarIsJoinedAsThatLetterWithTheDecoderActing() {
        switch(VbTypingSettings.PREF_DECODER_CORRECTS, true)
        typeTaps("thi"); nOnTheBar(); typeTaps("g"); space()
        assertEquals("thing ", text)
    }

    /** the fragment was corrected at the stray Space ("he'll"); Backspace re-opens the correction; the letters continue what was typed */
    /** a lexicon in which a fragment typed "hwl" (a slip onto w) is corrected at its Space (to "hell" or "he'll") */
    private fun withHeLl() { DecoderShadow.installLexiconForTest(Lexicon.of(*(lexicon.words.indices.map { lexicon.words[it] to lexicon.counts[it] } + ("he'll" to 400000L) + ("hell" to 400000L)).toTypedArray())); setText("") }

    /** the owner's rule (p3-dashrevert2): after Backspace over the Space of a corrected word, typing goes on from the word as corrected, never from the typed string */
    @Test fun backspaceAfterACorrectedFragmentContinuesTheCorrectedWord() {
        switch(VbTypingSettings.PREF_DECODER_CORRECTS, true); withHeLl()
        tapKey('h'); tapKey('e', dxP = 0.45f, registered = 'w'); tapKey('l'); space(-0.3f)
        val corrected = text.trim()
        assertTrue(corrected != "hwl", "the fragment is corrected first (the case this test is about): $corrected")
        backspace()
        typeTaps("lo")
        assertEquals(corrected + "lo", text, "the letters follow the correction")
    }

    @Test fun withTheSettingOffACorrectedWordContinuesAsItStands() {
        switch(VbTypingSettings.PREF_DECODER_CORRECTS, true); switch(StrayJoin.PREF, false); withHeLl()
        tapKey('h'); tapKey('e', dxP = 0.45f, registered = 'w'); tapKey('l'); space(-0.3f)
        val corrected = text.trim()
        backspace()
        typeTaps("lo"); space()
        assertTrue(text.startsWith(corrected), "the correction stands and the letters follow it: $text")
    }

    /** the keyboard's own corrector changes the second piece ("ner" -> "net"): the join of the two pieces still decides */
    @Test fun theKeyboardsOwnCorrectionOfTheSecondPieceDoesNotStopTheJoin() {
        FakeDictionary.valid["net"] = 5000
        typeTaps("di"); nOnTheBar(); typeTaps("ner"); space()
        assertEquals("dinner ", text, "joined: ${counter(StrayJoin.C_JOINED)}, checked: ${counter(StrayJoin.C_CHECKED)}, not ready: ${counter(StrayJoin.C_NOT_READY)}")
    }

    /** "whe", the tap for n on the bar, then the user's own Space: the word gets its n and one Space, before the double-space period */
    @Test fun aLastLetterOnTheBarAndASecondSpace() {
        typeTaps("whe"); nOnTheBar(); space()
        assertEquals("when ", text)
        assertEquals(1L, counter(StrayJoin.C_END_JOINED))
        typeTaps("it"); space()
        assertEquals("when it ", text)
    }

    @Test fun aLastLetterOnTheBarAndASecondSpaceWithTheDecoderActing() {
        switch(VbTypingSettings.PREF_DECODER_CORRECTS, true)
        typeTaps("whe"); nOnTheBar(); space()
        assertEquals("when ", text)
    }

    /** a sentence end typed with two Spaces on the bar stays what it was (the double-space period, or two Spaces), never "then" */
    @Test fun twoSpacesAfterARealWordAreLeftToTheDoubleSpacePeriod() {
        typeTaps("the"); space(); space()
        assertTrue(!text.startsWith("then"), text)
        assertEquals(0L, counter(StrayJoin.C_END_JOINED))
    }

    @Test fun theStripRestoresTheTokenOfAWordMadeAtASecondSpace() {
        typeTaps("whe"); nOnTheBar(); space()
        assertEquals("when ", text)
        backspace()
        val shown = strip.take(suggestedWords.wordCountToShow)
        assertTrue("whe" in shown, "strip shows $shown")
        pick("whe")
        assertTrue(text.startsWith("whe") && !text.startsWith("when"), text)
        assertEquals(1L, counter(StrayJoin.C_END_RESTORED))
    }

    @Test fun theDoubleSpacePeriodStillActs() {
        switch(Settings.PREF_KEY_USE_DOUBLE_SPACE_PERIOD, true)
        typeTaps("the"); space(); space()
        assertTrue(text.startsWith("the."), text)
        assertEquals(0L, counter(StrayJoin.C_END_JOINED))
    }

    /** the result of the background decode is not there at the second Space: decoded at the Space itself */
    @Test fun aFastSecondSpaceIsDecodedAtOnce() {
        StrayJoin.runner = { }                       // the background never runs
        typeTaps("whe"); nOnTheBar(); space()
        assertEquals("when ", text)
        assertEquals(1L, counter(StrayJoin.C_END_INLINE))
    }

    private fun leadTotal(prefix: String) = VbCollect.data()!!.stats.counters.entries.filter { it.key.name.startsWith(prefix) }.sumOf { it.value }

    /** schema 36: every decoded pair leaves one lead bucket, by what decided it; a join is "joined", a real pair "margin" */
    @Test fun everyDecodedPairLeavesOneLeadCounter() {
        split("hel", "lo")
        assertEquals(1L, leadTotal("strayspace.lead.mid.joined."))
        split("see", "you")
        assertEquals(2L, leadTotal("strayspace.lead.mid.margin.") + leadTotal("strayspace.lead.mid.noreading."))   // (hello, see) and (see, you)
        assertEquals(counter(StrayJoin.C_CHECKED) + leadTotal("strayspace.lead.mid.noreading."), leadTotal("strayspace.lead.mid."))
    }

    @Test fun aWordEndJoinLeavesAnEndLeadCounter() {
        typeTaps("whe"); nOnTheBar(); space()
        assertEquals("when ", text)
        assertEquals(1L, leadTotal("strayspace.lead.end.joined."))
    }

    @Test fun leadBucketsAreOrdered() {
        assertEquals(listOf("none", "m20", "m10", "m5", "m2", "m0", "p2", "p5", "p10", "p10up"),
            listOf(Double.NEGATIVE_INFINITY, -30.0, -12.0, -6.0, -3.0, -0.5, 1.0, 4.0, 7.0, 20.0).map { StrayJoin.leadBucket(it) })
    }
}
