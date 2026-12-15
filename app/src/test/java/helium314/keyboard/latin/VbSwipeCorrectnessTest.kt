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
import helium314.keyboard.latin.utils.JniUtils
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
class VbSwipeCorrectnessTest : VbInputHarness() {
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
        SwipeTyping.countsForTest.clear(); SwipeTyping.trackCountsForTest = true; SwipeTyping.waitMsForTest = 0L
        dev.vibeboard.swipe.TailHold.clear()
        setInputType(android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE)
        setText("")
    }

    @AfterTest fun swipeOff() {
        JniUtils.sHaveGestureLib = false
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

    // ---- words the user removed from the strip

    @Test fun removedWordsDoNotEmptyTheSwipeWhenOthersFit() {
        swipe("hello")
        val had = strip
        assertEquals(3, had.size, "control: the strip of the swipe is full: $had")
        setText("")
        for (w in had) FakeDictionary.blocked.add(w.lowercase())
        swipe("hello")
        assertTrue(text.isNotBlank(), "all three words the swipe had were removed: the next best word comes, not nothing (strip=$strip)")
        assertTrue(strip.none { it.lowercase() in FakeDictionary.blocked }, "$strip")
        assertEquals(emptyList(), emptyCounts(), "a swipe with a word to commit is not an empty one")
    }

    @Test fun oneRemovedWordLeavesNoHoleInTheStrip() {
        swipe("hello")
        val had = strip
        setText("")
        FakeDictionary.blocked.add(had[0].lowercase())
        swipe("hello")
        assertEquals(had[1] + " ", text, "the second word comes first")
        assertEquals(3, strip.size, "the strip is filled up from the next candidate: $strip")
        assertFalse(had[0] in strip, "$strip")
    }

    @Test fun everyWordRemovedIsAnEmptySwipeCountedAsBlocked() {
        for (w in lexicon.words) FakeDictionary.blocked.add(w.lowercase())
        swipe("hello")
        assertEquals("", text)
        assertEquals(listOf(SwipeTyping.C_NO_RESULT, SwipeTyping.C_NO_RESULT_BLOCKED), emptyCounts())
    }

    // ---- a selected word swiped over

    @Test fun aSelectedWordIsNotTheSwipeResultAgain() {
        setText("hello")
        val oldS = selectionStart; val oldE = selectionEnd
        selectionStart = 0; selectionEnd = 5
        latinIME.onUpdateSelection(oldS, oldE, 0, 5, composingStart, composingEnd)
        handleMessages()
        swipe("hello")
        assertEquals("helo ", text, "swiping over the selected word gives the next word, as the gesture library does")
        assertEquals(listOf("helo", "hello", "help"), strip)
    }

    @Test fun withoutASelectionTheBestWordStays() {
        setText("hello ")
        swipe("hello")
        assertEquals("hello hello ", text)
    }

    // ---- why a swipe comes out empty

    @Test fun aSlideThatNeverLeftItsKeyIsEmptyAndCountsAsATrace() {
        setText("the ")
        swipe(shortSlide())
        assertEquals("the ", text)
        assertEquals(listOf(SwipeTyping.C_NO_RESULT, SwipeTyping.C_NO_RESULT_TRACE), emptyCounts())
    }

    @Test fun anEmptySwipeDoesNotLeaveTheEarlierSwipesWordsInTheStrip() {
        swipe("hello")
        assertEquals(listOf("hello", "helo", "help"), strip, "control")
        swipe(shortSlide())
        assertEquals("hello ", text)
        assertFalse("helo" in strip || "help" in strip, "the words offered for the swipe before are no longer replaceable: $strip")
    }

    @Test fun aTraceWithNoSuchWordIsEmptyAndCountsAsWords() {
        DecoderShadow.installLexiconForTest(Lexicon.of("a" to 100L, "i" to 100L))   // no word of two keys to find
        swipe("hello")
        assertEquals("", text)
        assertEquals(listOf(SwipeTyping.C_NO_RESULT, SwipeTyping.C_NO_RESULT_WORDS), emptyCounts())
    }

    @Test fun aSwipeWithAWordCountsNoEmptyReason() {
        swipe("hello")
        assertEquals("hello ", text)
        assertEquals(emptyList(), emptyCounts())
        assertEquals(listOf(SwipeTyping.C_MADE), SwipeTyping.countsForTest.filter { it == SwipeTyping.C_MADE })
    }

    // ---- the decoder cannot run: the keyboard's own gesture library answers

    @Test fun theDecoderRunsOnlyWithALexiconAndALayoutOfLetters() {
        val kb = FakeKeyboard.keyboard()
        assertTrue(SwipeTyping.canDecode(kb), "control: geometry and lexicon")
        SwipeTyping.geometryForTest = null
        assertFalse(SwipeTyping.canDecode(kb), "the test keyboard has no letters, like a layout of another alphabet")
        SwipeTyping.geometryForTest = geo
        DecoderShadow.reset()
        assertFalse(SwipeTyping.canDecode(kb), "no lexicon yet")
    }

    @Test fun anEarlierEmptySwipeDoesNotHoldBackASwipeTheGestureLibraryAnswers() {
        JniUtils.sHaveGestureLib = true // a phone with the gesture library
        swipe(shortSlide())
        assertTrue(SwipeTyping.noResult(), "control: the empty swipe")
        SwipeTyping.geometryForTest = null
        swipe("hello")
        assertFalse(SwipeTyping.noResult(), "the swipe went to the gesture library: its words are committed")
        assertTrue(SwipeTyping.countsForTest.contains(SwipeTyping.C_STOCK))
        assertEquals(1, emptyCounts().filter { it == SwipeTyping.C_NO_RESULT }.size, "only the first swipe counted as empty")
    }

    // ---- swipe crash 2026-12-15: no gesture library, the decoder not ready: the native gesture policy is not there and must never be asked

    @Test fun withoutAGestureLibraryASwipeBeforeTheLexiconIsBuiltNeverAsksTheNativeGesturePolicy() {
        assertFalse(JniUtils.sHaveGestureLib, "control: a normal build has no gesture library")
        DecoderShadow.reset() // the lexicon is built on a background thread after start and after a dictionary reload
        swipe("hello")
        assertEquals(0, FakeDictionary.glideAsks, "asking the gesture policy of a build without the library dereferenced null and killed the keyboard")
        assertEquals("", text)
        assertTrue(SwipeTyping.noResult())
        assertTrue(SwipeTyping.countsForTest.contains(SwipeTyping.C_NO_RESULT_NOT_READY))
        assertFalse(SwipeTyping.countsForTest.contains(SwipeTyping.C_STOCK))
    }

    @Test fun withoutAGestureLibraryALayoutWithoutLettersNeverAsksTheNativeGesturePolicy() {
        SwipeTyping.geometryForTest = null
        swipe("hello")
        assertEquals(0, FakeDictionary.glideAsks)
        assertEquals("", text)
    }

    @Test fun onceTheLexiconIsBuiltTheSameSwipeTypesItsWord() {
        DecoderShadow.reset()
        swipe("hello")
        assertEquals("", text, "control: not ready")
        DecoderShadow.installLexiconForTest(lexicon)
        swipe("hello")
        assertEquals("hello ", text)
        assertEquals(0, FakeDictionary.glideAsks)
    }

    @Test fun withTheGestureLibraryTheNotReadyDecoderStillHandsTheSwipeToIt() {
        JniUtils.sHaveGestureLib = true
        DecoderShadow.reset()
        swipe("hello")
        assertTrue(FakeDictionary.glideAsks > 0)
        assertTrue(SwipeTyping.countsForTest.contains(SwipeTyping.C_STOCK))
    }

    // ---- the swipe waits for the lexicon (follow-up 2026-12-15): the first word after a process start is not lost

    private fun installLexiconAfter(ms: Long) = Thread { Thread.sleep(ms); DecoderShadow.installLexiconForTest(lexicon) }.also { it.start() }

    @Test fun aSwipeThatEndsBeforeTheLexiconIsBuiltWaitsForItAndTypesItsWord() {
        DecoderShadow.reset()
        SwipeTyping.waitMsForTest = 3000
        val builder = installLexiconAfter(300)
        swipe("hello")
        builder.join()
        assertEquals("hello ", text)
        assertEquals(0, FakeDictionary.glideAsks)
        assertEquals(1, SwipeTyping.countsForTest.count { it == SwipeTyping.C_WAITED })
        assertFalse(SwipeTyping.countsForTest.contains(SwipeTyping.C_WAIT_TIMEOUT))
        assertFalse(SwipeTyping.countsForTest.contains(SwipeTyping.C_NO_RESULT_NOT_READY))
    }

    @Test fun theWaitIsBoundedAndThenTheSwipeTypesNothingAsBefore() {
        DecoderShadow.reset()
        SwipeTyping.waitMsForTest = 200
        val t0 = System.nanoTime()
        swipe("hello")
        val ms = (System.nanoTime() - t0) / 1_000_000
        assertEquals("", text)
        assertTrue(ms in 190..2500, "waited $ms ms")
        assertTrue(SwipeTyping.countsForTest.contains(SwipeTyping.C_WAITED))
        assertTrue(SwipeTyping.countsForTest.contains(SwipeTyping.C_WAIT_TIMEOUT))
        assertTrue(SwipeTyping.countsForTest.contains(SwipeTyping.C_NO_RESULT_NOT_READY))
        // a lexicon that does not come must not stall every swipe: the next one does not wait
        val t1 = System.nanoTime()
        swipe("world")
        assertTrue((System.nanoTime() - t1) / 1_000_000 < 150)
        assertEquals(1, SwipeTyping.countsForTest.count { it == SwipeTyping.C_WAITED })
    }

    @Test fun noWaitOnALayoutWithoutLetters() {
        DecoderShadow.reset()
        SwipeTyping.waitMsForTest = 3000
        SwipeTyping.geometryForTest = null
        val t0 = System.nanoTime()
        swipe("hello")
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 500, "waiting would not help")
        assertFalse(SwipeTyping.countsForTest.contains(SwipeTyping.C_WAITED))
    }

    @Test fun noWaitWithTheGestureLibrary() {
        JniUtils.sHaveGestureLib = true
        DecoderShadow.reset()
        SwipeTyping.waitMsForTest = 3000
        val t0 = System.nanoTime()
        swipe("hello")
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 500)
        assertFalse(SwipeTyping.countsForTest.contains(SwipeTyping.C_WAITED))
    }

    @Test fun aWaitingSwipeStartsTheBuildWhenNoneWasTried() {
        DecoderShadow.reset()
        DecoderShadow.setAppForTest(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        DecoderShadow.buildForTest = { _ -> Thread.sleep(200); DecoderShadow.installLexiconForTest(lexicon) }
        try {
            SwipeTyping.waitMsForTest = 3000
            swipe("hello")
            assertEquals("hello ", text)
            assertEquals(1, SwipeTyping.countsForTest.count { it == SwipeTyping.C_WAITED })
        } finally { DecoderShadow.buildForTest = null; DecoderShadow.setAppForTest(null) }
    }

    @Test fun aBuildThatLeftNoLexiconEndsTheWaitAtOnce() {
        DecoderShadow.reset()
        DecoderShadow.setAppForTest(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        DecoderShadow.buildForTest = { _ -> } // a build that finds no dictionary leaves nothing
        try {
            SwipeTyping.waitMsForTest = 3000
            val t0 = System.nanoTime()
            swipe("hello")
            assertTrue((System.nanoTime() - t0) / 1_000_000 < 1500, "no build is coming: no wait")
            assertEquals("", text)
        } finally { DecoderShadow.buildForTest = null; DecoderShadow.setAppForTest(null) }
    }

    @Test fun keysAndSwipesThatComeDuringTheWaitFollowTheSwipeInOrder() {
        DecoderShadow.reset()
        SwipeTyping.waitMsForTest = 3000
        val builder = installLexiconAfter(200)
        val l = latinIME.mKeyboardActionListener
        latinIME.onStartBatchInput(); handleMessages()
        latinIME.onEndBatchInput(trace("hello")) // the first swipe ends; its result is computed after the wait and comes back as a message
        builder.join()
        assertTrue(dev.vibeboard.swipe.TailHold.active, "the swipe's result is awaited")
        l.onTextInput("x") // a key before the result is in
        l.onStartBatchInput(); l.onEndBatchInput(trace("world")) // and a second swipe
        assertEquals("", text, "nothing ran before the first swipe's word")
        assertEquals(3, dev.vibeboard.swipe.TailHold.pending())
        handleMessages() // the result: the word, then the held input in order
        assertFalse(dev.vibeboard.swipe.TailHold.active)
        assertEquals(0, dev.vibeboard.swipe.TailHold.pending())
        assertTrue(text.startsWith("hello x"), "text: [$text]")
        assertTrue(text.indexOf("x") < text.indexOf("world"), "text: [$text]")
        assertEquals(1, SwipeTyping.countsForTest.count { it == SwipeTyping.C_WAITED })
        assertTrue(SwipeTyping.countsForTest.count { it == SwipeTyping.C_WAIT_HELD } >= 3)
    }

    // ---- spaces and capitals around swiped words

    @Test fun sentenceStartIsCapitalized() {
        setText("Hello. ")
        FakeKeyboard.element = KeyboardElement.ALPHABET_AUTOMATIC_SHIFTED
        swipe("world")
        assertEquals("Hello. World ", text)
    }

    @Test fun aWordSwipedRightAfterAMarkGetsASpaceAndACapital() {
        setText("Hello.")
        FakeKeyboard.element = KeyboardElement.ALPHABET_AUTOMATIC_SHIFTED
        swipe("world")
        assertEquals("Hello. World ", text)
    }

    @Test fun swipesAfterATypedWordHaveOneSpaceBetween() {
        type("the")
        swipe("world")
        assertEquals("the world ", text)
        swipe("hello")
        assertEquals("the world hello ", text)
    }

    @Test fun aWordSwipedAfterAComma() {
        setText("hello,")
        swipe("world")
        assertEquals("hello, world ", text)
    }

    @Test fun aWordSwipedAfterADigit() {
        setText("5")
        swipe("world")
        assertEquals("5 world ", text)
    }

    @Test fun aWordSwipedOnANewLineOrAfterABracket() {
        setText("hello\n")
        swipe("world")
        assertEquals("hello\nworld ", text)
        setText("(")
        swipe("world")
        assertEquals("(world ", text)
    }

    @Test fun shiftAndCapsLockSetTheCaseOfASwipedWord() {
        FakeKeyboard.element = KeyboardElement.ALPHABET_MANUAL_SHIFTED
        swipe("world")
        assertEquals("World ", text)
        setText("")
        FakeKeyboard.element = KeyboardElement.ALPHABET_SHIFT_LOCKED
        swipe("world")
        assertEquals("WORLD ", text)
    }

    @Test fun aCommaAfterASwipeGoesAgainstTheWord() {
        swipe("hello")
        type(",")
        assertEquals("hello, ", text)
    }

    @Test fun aSwipeUndoneAndSwipedAgainLeavesOneSpace() {
        setText("the ")
        swipe("hello")
        backspace()
        assertEquals("the ", text)
        swipe("world")
        assertEquals("the world ", text)
    }
}
