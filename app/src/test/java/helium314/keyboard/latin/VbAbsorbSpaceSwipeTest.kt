// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.engine.decode.KeyboardGeometry
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.swipe.SwipeKeys
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.swipe.SwipeTyping
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowInputMethodService.Companion.composingEnd
import helium314.keyboard.ShadowInputMethodService.Companion.composingStart
import helium314.keyboard.ShadowInputMethodService.Companion.selectionEnd
import helium314.keyboard.ShadowInputMethodService.Companion.selectionStart
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.keyboard.KeyboardElement
import helium314.keyboard.latin.common.InputPointers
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
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Swipe typing correctness (bug hunt 14): a gesture is handed to the real LatinIME, InputLogic and Suggest the way PointerTracker hands it,
 * with synthetic traces along the key centers of the reference layout. What it pins: words the user removed from the strip, a selected word swiped over,
 * why a swipe comes out empty (the counters), the decoder not being able to run, and the spaces and capitals around swiped words.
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
class VbAbsorbSpaceSwipeTest : VbInputHarness() {
    private val lexicon = Lexicon.of(
        "the" to 100000L, "hello" to 20000L, "hells" to 3000L, "hellos" to 1000L, "jello" to 2000L, "hullo" to 900L, "gello" to 800L, "world" to 20000L, "hellp" to 100L, "helio" to 100L,
        "hell" to 5000L, "heo" to 100L, "helo" to 300L, "jelly" to 400L, "yellow" to 3000L, "bello" to 100L, "hero" to 4000L,
        "help" to 9000L, "to" to 90000L, "too" to 20000L, "word" to 15000L)
    private val geo = KeyboardGeometry.standard()
    private val rnd = java.util.Random(7)

    @BeforeTest fun swipeOn() {
        latinIME.prefs().edit {
            putBoolean(VbTypingSettings.PREF_SWIPE_TYPING, true)
            putBoolean(Settings.PREF_AUTO_CAP, true)
        }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lexicon)
        SwipeTyping.reset(); SwipeTyping.geometryForTest = geo; SwipeTyping.outcomesForTest.clear(); SwipeTyping.decodesForTest = 0
        SwipeTyping.countsForTest.clear(); SwipeTyping.trackCountsForTest = true
        setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        setText("")
    }

    @AfterTest fun swipeOff() {
        SwipeTyping.geometryForTest = null; SwipeTyping.reset(); SwipeTyping.trackCountsForTest = false; SwipeTyping.countsForTest.clear()
        DecoderShadow.inlineForTest = false; DecoderShadow.reset()
        FakeKeyboard.element = KeyboardElement.ALPHABET
        FakeDictionary.blocked.clear()
    }

    private fun trace(word: String, noisePx: Double = 4.0): InputPointers {
        val ks = SwipeKeys.pathKeys(word)!!
        val p = InputPointers(256)
        var t = 0
        fun add(x: Double, y: Double) {
            p.addPointer(Math.round(x + noisePx * rnd.nextGaussian()).toInt(), Math.round(y + noisePx * rnd.nextGaussian()).toInt(), 0, t)
            t += 8
        }
        for (i in 0 until ks.size - 1) {
            val a = geo.byCode['a'.code + ks[i]]!!; val b = geo.byCode['a'.code + ks[i + 1]]!!
            val steps = maxOf(2, (Math.hypot(b.cx - a.cx, b.cy - a.cy) / 12).toInt())
            for (s in 0 until steps) { val f = s.toDouble() / steps; add(a.cx + f * (b.cx - a.cx), a.cy + f * (b.cy - a.cy)) }
        }
        val e = geo.byCode['a'.code + ks.last()]!!
        add(e.cx, e.cy)
        return p
    }

    private fun swipe(word: String) = swipe(trace(word))
    private fun swipe(p: InputPointers) {
        latinIME.onStartBatchInput()
        handleMessages()
        latinIME.onEndBatchInput(p)
        handleMessages()
    }

    /** a slide of 8 px on the h key: the finger never left its key */
    private fun shortSlide(): InputPointers {
        val k = geo.byCode['h'.code]!!
        val p = InputPointers(16)
        p.addPointer(k.cx.toInt(), k.cy.toInt(), 0, 0); p.addPointer(k.cx.toInt() + 4, k.cy.toInt(), 0, 8); p.addPointer(k.cx.toInt() + 8, k.cy.toInt(), 0, 16)
        return p
    }

    private fun emptyCounts() = SwipeTyping.countsForTest.filter { it.startsWith("swipe.no_result") }

    private fun absorb(on: Boolean) = latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_ABSORB_SPACE_AFTER_PICK, on) }
    private fun doubleSpacePeriod() = latinIME.prefs().edit { putBoolean(Settings.PREF_KEY_USE_DOUBLE_SPACE_PERIOD, true) }

    @Test fun offASpaceTypedAfterASwipeIsASecondSpace() {
        absorb(false)
        swipe("hello"); type(" ")
        assertEquals("hello  ", text)
    }

    @Test fun offWithDoubleSpacePeriodItMakesThePeriodAsBefore() {
        absorb(false); doubleSpacePeriod()
        swipe("hello"); type(" ")
        assertEquals("hello. ", text)
    }

    @Test fun onTheFirstSpaceAfterASwipeIsSwallowed() {
        absorb(true)
        swipe("hello"); type(" ")
        assertEquals("hello ", text)
        type("x"); assertEquals("hello x", text)
    }

    @Test fun onWithDoubleSpacePeriodNoPeriodAndOnlyTheFirstSpaceIsSwallowed() {
        absorb(true); doubleSpacePeriod()
        swipe("hello"); type(" ")
        assertEquals("hello ", text)
        type(" ")
        assertEquals("hello  ", text)
    }

    @Test fun onASwipeAfterTheSwallowedSpaceStillHasOneSpace() {
        absorb(true)
        swipe("hello"); type(" "); swipe("world")
        assertEquals("hello world ", text)
    }

    @Test fun onEachSwipedWordsFirstTypedSpaceIsSwallowed() {
        absorb(true)
        swipe("hello"); type(" "); swipe("world"); type(" ")
        assertEquals("hello world ", text)
    }

    @Test fun onBackspaceRightAfterASwipeStillRemovesTheWord() {
        absorb(true)
        swipe("hello"); backspace()
        assertEquals("", text)
    }
}
