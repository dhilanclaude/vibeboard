// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import androidx.core.content.edit
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.KeyPriors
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The key prior's job with the real live decoder, next to the live decision and its commit-time recompute (VbPaceTest's setting: keys back to back, the delayed
 * suggestion update dropped). The prior's decode of the composing word is what the decision at the commit takes; a state that has moved on never gets a snapshot;
 * an erase drops the snapshot together with the touch models.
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
class VbKeyPriorPaceTest : VbInputHarness() {
    private var t = 100_000L
    private val lexicon = Lexicon.of("the" to 100000L, "and" to 90000L, "cat" to 8000L, "hat" to 5000L, "it" to 50000L, "is" to 60000L, "go" to 20000L, "to" to 90000L, "i" to 80000L, "cut" to 3000L)

    @BeforeTest fun setUp() {
        FakeDictionary.valid["the"] = 5000
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_SHOW_NUMBER_ROW, true)
            putBoolean(Settings.PREF_BACKSPACE_REVERTS_AUTOCORRECT, false)
            putBoolean(VbTypingSettings.PREF_DECODER_CORRECTS, true)
            putString(KeyPriors.MODE_PREF, "protected")
        }
        DecoderShadow.reset(); DecoderShadow.inlineForTest = true; LiveDecoder.reset(); DecoderShadow.setAppForTest(null)
        DecoderShadow.installLexiconForTest(lexicon)
        VbCollect.data()?.clear()
        KeyPriors.resetForTest()
        KeyPriors.runner = { it.run() }      // the job runs at once, on this thread
        setText("")
    }

    @AfterTest fun tearDown() { KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT; DecoderShadow.inlineForTest = false; DecoderShadow.reset(); LiveDecoder.reset() }

    private fun fastTap(ch: Char, dxP: Float = 0f) {
        t += 40
        VbCollect.onTap(TestKb.tap(ch.code, t, dxP, 0f))
        latinIME.onEvent(Event.createEventForCodePointFromUnknownSource(ch.code))
    }

    private fun fastKey(cp: Char) { t += 40; latinIME.onEvent(Event.createEventForCodePointFromUnknownSource(cp.code)) }

    @Test fun theRecomputeAtTheCommitTakesThePriorsDecodeOfTheWord() {
        assertTrue(KeyPriors.enabled && KeyPriors.wanted())
        fastTap('c'); fastTap('s', dxP = -0.45f); fastTap('t')
        val snap = assertNotNull(KeyPriors.latest(), "the prior of the state after the last letter")
        assertEquals(KeyPriors.currentState(), snap.stateId)
        assertEquals(3, snap.prior.touches)
        val hits = LiveDecoder.cacheHits; val recomputes = LiveDecoder.commitRecomputes
        vbMessages.clear(); vbDelayedMessages.clear()                      // the suggestion update for "cst" never ran
        fastKey(' ')
        handleMessages()
        assertEquals("cat ", text)
        assertEquals(recomputes + 1, LiveDecoder.commitRecomputes, "the commit computed the decision again")
        assertTrue(LiveDecoder.cacheHits > hits, "and took the prior job's decode of exactly this word instead of decoding twice")
        // the snapshot of the committed word is never current again; one for the new state (a word start, no letters) may be: the reset paths ask for it at once
        assertTrue(KeyPriors.latest()!!.let { it.stateId < KeyPriors.currentState() || it.prior.touches == 0 }, "the snapshot of the committed word is never current again")
    }

    @Test fun aStateThatMovedOnDuringTheComputationGetsNoSnapshot() {
        val live = KeyPriors.compute
        var first = -2L
        KeyPriors.compute = { r -> val s = live(r); if (first == -2L) { first = r.stateId; KeyPriors.invalidate() }; s }   // a commit (or any event) lands while the first prior is being computed
        fastTap('c'); fastTap('a')
        // the state that moved on is never given the snapshot (the request that follows the move may take the same prior again, for its own state id)
        assertTrue(KeyPriors.latest().let { it == null || it.stateId != first }, "the moved-on state got a snapshot")
    }

    @Test fun anEraseDropsTheSnapshotWithTheTouchModels() {
        fastTap('c'); fastTap('a')
        assertNotNull(KeyPriors.latest())
        val before = KeyPriors.currentState()
        VbCollect.erase()
        assertNull(KeyPriors.latest())
        assertTrue(KeyPriors.currentState() > before)
        assertEquals(0, DecoderShadow.touchModelCountForTest())
    }
}
