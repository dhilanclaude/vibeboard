// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.IsoWeek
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
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Completions while typing (vb_completions) through the real Suggest and InputLogic: with taps at the key centers and a small synthetic lexicon.
 * Off, the strip is what it was; on, only indexes 2 and 3 may differ, so the center and the commit are the same.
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
class VbCompleteSuggestTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of(
        "the" to 100000L, "and" to 90000L, "hello" to 20000L, "world" to 20000L, "cat" to 8000L, "hat" to 5000L, "category" to 6000L,
        "tomorrow" to 9000L, "definitely" to 6000L, "because" to 40000L, "friend" to 9000L, "friends" to 3000L, "address" to 7000L,
        "beautiful" to 5000L, "worry" to 5000L, "to" to 90000L, "on" to 40000L, "i" to 80000L, "is" to 60000L)
    private val week get() = IsoWeek.of((System.currentTimeMillis() + java.util.TimeZone.getDefault().getOffset(System.currentTimeMillis())) / 86_400_000L)
    private val prefixes = listOf("tomo", "defin", "beca", "wor", "hel", "frie", "beau")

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

    private fun switchTo(on: Boolean, decoder: Boolean = false) {
        latinIME.prefs().edit {
            putBoolean(VbTypingSettings.PREF_COMPLETIONS, on)
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, decoder)
        }
        setText("")
    }

    /** the strip after typing [prefix] by taps, then what Space committed */
    private fun run(prefix: String, on: Boolean): Pair<List<String>, String> {
        switchTo(on)
        typeTaps(prefix)
        val s = strip
        type(" ")
        return Pair(s, text)
    }

    @Test fun withTheSwitchOffTheStripIsTheStockOne() {
        for (p in prefixes) {
            switchTo(false)
            typeTaps(p)
            assertTrue(suggestedWords.suggestedWordInfoList.none { it.kind == helium314.keyboard.latin.suggestions.SuggestedWordInfo.KIND_COMPLETION }, "$p: $strip")
            type(" ")
            assertEquals(0L, VbCollect.data()?.stats?.counter(week, "complete.shown") ?: 0L, "nothing counted with the switch off")
        }
    }

    @Test fun onlyIndexesTwoAndThreeDifferAndACompletionAppears() {
        var appeared = 0
        for (p in prefixes) {
            val (off, textOff) = run(p, false)
            setText("")
            val (on, textOn) = run(p, true)
            assertEquals(off.take(2), on.take(2), "$p: indexes 0 and 1 are as without: $off vs $on")
            assertEquals(off.drop(4), on.drop(4), "$p: nothing beyond index 3 changes")
            assertEquals(textOff, textOn, "$p: what Space commits is the same")
            if (on.drop(2).take(2).any { it.length > p.length && it.startsWith(p) }) appeared++
            setText("")
        }
        assertTrue(appeared >= prefixes.size - 1, "completions appeared for $appeared of ${prefixes.size} prefixes")
    }

    @Test fun theStripOfALongWordOffersTheWord() {
        switchTo(true)
        typeTaps("tomo")
        assertTrue("tomorrow" in strip.drop(2).take(2), "strip $strip")
        assertEquals("tomo", strip[1])
        assertTrue(!suggestedWords.willAutoCorrect || strip[1] != "tomorrow")
    }

    @Test fun aPendingCorrectionKeepsTheTypedStringAtIndex2() {
        switchTo(false, decoder = true)
        tapKey('c'); tapKey('s', dxP = -0.45f); tapKey('t')
        val before = strip
        assertTrue(suggestedWords.willAutoCorrect)
        setText("")
        switchTo(true, decoder = true)
        tapKey('c'); tapKey('s', dxP = -0.45f); tapKey('t')
        val after = strip
        assertTrue(suggestedWords.willAutoCorrect)
        assertEquals(before.take(3), after.take(3), "typed, correction, typed string: $before vs $after")
        assertEquals("cst", after[2])
        type(" ")
        assertEquals("cat ", text)
    }

    @Test fun pickingACompletionCommitsItAndCountsIt() {
        switchTo(true)
        typeTaps("tomo")
        assertTrue("tomorrow" in strip.drop(2).take(2), "strip $strip")
        pick("tomorrow")
        assertEquals("tomorrow ", text)
        VbCollect.keyboardHidden()
        val d = assertNotNull(VbCollect.data())
        assertTrue(d.stats.counter(week, "complete.shown") >= 1L)
        assertEquals(1L, d.stats.counter(week, "complete.taken"))
        assertEquals(4L, d.stats.counter(week, "complete.saved_letters"))
        assertEquals(1L, d.stats.counter(week, "complete.taken_long"))
    }
}
