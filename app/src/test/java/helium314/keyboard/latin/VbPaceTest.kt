// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.typing.VbTypingSettings
import helium314.keyboard.ShadowBinaryDictionaryUtils
import helium314.keyboard.ShadowInputMethodManager2
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.ShadowLocaleManagerCompat
import helium314.keyboard.event.Event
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
 * The live decision must not depend on typing pace: the word that is committed at Space or a mark is the decoder's decision for the complete typed word, however soon
 * the key follows the last letter. The tests post the keys back to back and let the keyboard's handler (the delayed suggestion update) run only afterwards, as on a
 * fast typist's phone, where the update for the last letter is still pending when Space arrives.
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
class VbPaceTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of("the" to 100000L, "and" to 90000L, "cat" to 8000L, "hat" to 5000L, "it" to 50000L, "is" to 60000L, "go" to 20000L, "to" to 90000L, "i" to 80000L, "cut" to 3000L)

    @BeforeTest fun setUp() {
        FakeDictionary.valid["the"] = 5000
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, true)
        }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lexicon)
        VbCollect.data()?.clear()
        setText("")
    }

    @AfterTest fun tearDown() { DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset() }

    /** a key press with its tap, and NO run of the keyboard's handler afterwards: the delayed suggestion update stays queued */
    private fun fastTap(ch: Char, dxP: Float = 0f) {
        t += 40
        VbCollect.onTap(TestKb.tap(ch.code, t, dxP, 0f))
        latinIME.onEvent(Event.createEventForCodePointFromUnknownSource(ch.code))
    }

    private fun fastKey(cp: Char) { t += 40; latinIME.onEvent(Event.createEventForCodePointFromUnknownSource(cp.code)) }

    private fun fastSlippedCat() { fastTap('c'); fastTap('s', dxP = -0.45f); fastTap('t') }

    @Test fun spaceRightAfterTheLastLetterCommitsTheDecodersDecisionForTheFullWord() {
        fastSlippedCat(); fastKey(' ')
        handleMessages()
        assertEquals("cat ", text)
    }

    @Test fun aMarkRightAfterTheLastLetterToo() {
        fastSlippedCat(); fastKey(',')
        handleMessages()
        assertEquals("cat, ", text)
    }

    @Test fun theSameWordsAtAnyPace() {
        // a sentence typed with the handler run after every key, and the same typed with it run only at the end: the same text
        fun sentence(fast: Boolean): String {
            setText("")
            for (w in listOf("cst", "cst")) {
                for ((i, c) in w.withIndex()) {
                    if (fast) fastTap(c, if (c == 's') -0.45f else 0f) else { t += 180; VbCollect.onTap(TestKb.tap(c.code, t, if (c == 's') -0.45f else 0f, 0f)); key(c.code) }
                }
                if (fast) fastKey(' ') else key(' '.code)
            }
            handleMessages()
            return text
        }
        val slow = sentence(false)
        val fast = sentence(true)
        assertEquals("cat cat ", slow)
        assertEquals(slow, fast)
    }

    @Test fun withTheDecoderSwitchOffPaceChangesNothing() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, false) }
        setText("")
        fastSlippedCat(); fastKey(' ')
        handleMessages()
        val fast = text
        setText("")
        for ((i, c) in "cst".withIndex()) { t += 180; VbCollect.onTap(TestKb.tap(c.code, t, if (c == 's') -0.45f else 0f, 0f)); key(c.code) }
        key(' '.code)
        assertEquals(text, fast)
    }

    // ---- the update for the last letters did not complete before the commit: the decision is computed at the commit, from the complete word

    @Test fun anUpdateThatTimedOutOrWasDroppedDoesNotLeaveTheWordUncorrected() {
        fastTap('c'); fastTap('s', dxP = -0.45f)
        handleMessages()                                                   // the decision for "cs" exists: an older word's result
        fastTap('t')
        vbMessages.clear(); vbDelayedMessages.clear()                      // the update for "cst" never ran (timed out on the other thread, or dropped)
        fastKey(' ')
        handleMessages()
        assertEquals("cat ", text, "the decision for the complete word, not the stock's result and not the one for cs")
    }

    @Test fun theSameForAMark() {
        fastSlippedCat()
        vbMessages.clear(); vbDelayedMessages.clear()
        fastKey('.')
        handleMessages()
        assertTrue(text.startsWith("cat."), text)
    }

    @Test fun theRecomputeIsCountedInTheTimingLogAndOnlyWhenNeeded() {
        val before = LiveDecoder.commitRecomputes
        fastSlippedCat(); fastKey(' '); handleMessages()                   // the pending update runs at the commit: nothing to recompute
        assertEquals(before, LiveDecoder.commitRecomputes)
        setText("")
        fastSlippedCat(); vbMessages.clear(); vbDelayedMessages.clear(); fastKey(' '); handleMessages()
        assertEquals(before + 1, LiveDecoder.commitRecomputes)
    }

    @Test fun withTheDecoderSwitchOffADroppedUpdateChangesNothing() {
        latinIME.prefs().edit { putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, false) }
        setText("")
        fastSlippedCat(); vbMessages.clear(); vbDelayedMessages.clear(); fastKey(' '); handleMessages()
        assertEquals("cst ", text, "the keyboard's own rules, no recompute of the decoder")
    }

    @Test fun eraseingTheCollectedDataAlsoDropsThePersonalTouchModels() {
        fastSlippedCat(); fastKey(' '); handleMessages()
        assertTrue(DecoderShadow.touchModelCountForTest() >= 1, "the decision made a model")
        VbCollect.erase()
        assertEquals(0, DecoderShadow.touchModelCountForTest(), "a model fitted from erased taps must not keep deciding")
    }

    /** holds the collection's thread until [act] has run, so that what is queued on it meanwhile runs after it */
    private fun whileCollectionWaits(act: () -> Unit) {
        val go = java.util.concurrent.CountDownLatch(1)
        VbCollect.background { go.await(30, java.util.concurrent.TimeUnit.SECONDS) }
        try { act() } finally { go.countDown() }
        VbCollect.drainForTest()
    }

    /** [VbCollect.erase] without what it posts to the main thread (the erase of the data), which the returned function does */
    private fun eraseInTwoSteps(): () -> Unit {
        val before = vbDelayedMessages.toSet()
        VbCollect.erase()
        val posted = vbDelayedMessages.filter { it !in before }.mapNotNull { it.callback }
        assertTrue(posted.isNotEmpty())
        return { posted.forEach { it.run() }; VbCollect.drainForTest() }
    }

    @Test fun aModelThatWasAskedForBeforeTheEraseIsNotStoredAfterIt() {
        whileCollectionWaits {
            fastSlippedCat(); fastKey(' '); handleMessages()
            VbCollect.erase()
        }
        assertEquals(0, DecoderShadow.touchModelCountForTest(), "it was built after the erase, from the taps of before")
    }

    @Test fun aModelThatWasAskedForBeforeTheDataWereGoneIsDroppedWithThem() {
        val eraseData = eraseInTwoSteps()                                  // the models go at once, the data when the main thread and the collection's get to it
        whileCollectionWaits { fastSlippedCat(); fastKey(' '); handleMessages() }
        assertTrue(DecoderShadow.touchModelCountForTest() >= 1, "the decision made a model from what was still there")
        eraseData()
        assertEquals(0, DecoderShadow.touchModelCountForTest())
    }

    @Test fun aModelIsMadeAgainAfterTheErase() {
        fastSlippedCat(); fastKey(' '); handleMessages()
        eraseInTwoSteps()()
        setText("")
        fastSlippedCat(); fastKey(' '); handleMessages()
        VbCollect.drainForTest()
        assertEquals("cat ", text)
        assertTrue(DecoderShadow.touchModelCountForTest() >= 1)
    }
}
