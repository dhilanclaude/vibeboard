// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.Tap
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.TouchModel
import dev.vibeboard.shadow.LiveDecoder
import dev.vibeboard.shadow.ShadowTouch
import helium314.keyboard.ShadowInputMethodService
import helium314.keyboard.latin.LatinIME
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * Words whose characters did not all come from taps on the letter layer (an apostrophe typed on the symbols page, a letter chosen in a long-press popup) and marks that end a word
 * (docs section 76): the key prior knows the word, as given characters, and the state after a mark is computed ahead. Synthetic taps and a fake prior; only the bookkeeping is tested.
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyPriorsCtxGapsTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val g = TestKb.geometry
    private val sig = g.profile.signature
    private val kg = ShadowTouch.keyboardGeometry(g)
    private val touch = TouchModel.simple(kg, 0.30, tailWeight = 0.04, tailScale = 3.0)
    private val computed = ArrayList<KeyPriors.Request>()
    private val jobs = ArrayDeque<Runnable>()

    @BeforeTest fun reset() {
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        KeyPriors.resetForTest(); LiveDecoder.reset()
        latinIME.prefs().edit { putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.enabled = true
        KeyPriors.setShownForTest(g)
        KeyPriors.runner = { jobs.addLast(it) }
        KeyPriors.compute = { r -> computed.add(r); fake(r) }
    }

    @AfterTest fun after() { KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT }

    private fun fake(r: KeyPriors.Request): KeyPriors.Snapshot {
        val n = KeyPrior.CODES.size
        return KeyPriors.Snapshot(r.stateId, sig, KeyPrior(DoubleArray(n) { 1.0 / n }, 1.0, r.taps.size), touch, kg, ahead = r.ahead)
    }
    private fun runJobs() { while (jobs.isNotEmpty()) jobs.removeFirst().run() }
    private fun tap(c: Char) = TestKb.tap(c.code, 0)
    private fun codes(l: List<Tap>?) = l?.map { it.code.toChar() }?.joinToString("")

    @Test fun anApostropheHasNoTapAndTheRealTapsAreKept() {
        val d = tap('d'); val o = tap('o'); val n = tap('n'); val t = tap('t')
        val ap = Tap('\''.code, 0f, 0f, 0L, g)   // the apostrophe tapped on the symbols page: a tap, but not of a letter key
        val out = KeyPriors.givenTaps("don't", listOf(d, o, n, ap, t), g)!!
        assertEquals("dont", codes(out))
        assertSame(d, out[0]); assertSame(t, out[3])
    }

    @Test fun aPopupLetterIsAGivenCharacterAtItsKeysCenter() {
        val out = KeyPriors.givenTaps("cafÉ", listOf(tap('c'), tap('a'), tap('f'), null), null)!!
        assertEquals("cafe", codes(out))
        assertEquals(g.centreX('e'.code), out[3].x); assertEquals(g.centreY('e'.code), out[3].y)
        // an apostrophe typed from the popup of the period key has no tap at all
        assertEquals("dont", codes(KeyPriors.givenTaps("don't", listOf(tap('d'), tap('o'), tap('n'), null, tap('t')), g)))
        // a word of given characters only needs the layout shown
        assertEquals("ab", codes(KeyPriors.givenTaps("áb", listOf(null, null), g)))
        assertNull(KeyPriors.givenTaps("áb", listOf(null, null), null))
    }

    @Test fun whatCannotBePlacedGivesNoTaps() {
        assertNull(KeyPriors.givenTaps("ß", listOf(null), g), "no base letter")
        assertNull(KeyPriors.givenTaps("ab", listOf(tap('a')), g), "entries that do not match the text")
        assertNull(KeyPriors.givenTaps("'", listOf(null), g), "no letter at all")
    }

    @Test fun theRestOfAWordAfterAnApostropheGetsItsPrior() {
        val entries = listOf(tap('d'), tap('o'), tap('n'), Tap('\''.code, 0f, 0f, 0L, g))
        KeyPriors.tapsOf = { null }                          // the collector refuses the word (NON_TAP)
        KeyPriors.entriesOf = { t -> if (t.length == entries.size) entries else null }
        KeyPriors.stateChanged("don'", arrayOf("we"))
        runJobs()
        val r = computed.last()
        assertEquals("don'", r.typed); assertEquals("don", codes(r.taps))
        assertEquals(KeyPriors.currentState(), KeyPriors.latest()?.stateId, "a prior is ready for the next tap")
        // without the entries the word has no prior (as before)
        computed.clear(); KeyPriors.entriesOf = { null }
        KeyPriors.stateChanged("don'", arrayOf("we")); runJobs()
        assertTrue(computed.isEmpty())
    }

    @Test fun lettersTypedIntoAReopenedWordGetAPriorFromTheirKeyCenters() {
        KeyPriors.tapsOf = { null }; KeyPriors.entriesOf = { null }
        KeyPriors.tapsWhyOf = { dev.vibeboard.collect.TapsWhy.RESUMED }              // the collector keeps no taps of a re-opened word
        KeyPriors.stateChanged("hel", arrayOf("we")); runJobs()
        assertEquals("hel", codes(computed.lastOrNull()?.taps), "the centers of h e l: the next key has its prior (before: none after the first tap)")
        computed.clear()
        KeyPriors.tapsWhyOf = { dev.vibeboard.collect.TapsWhy.NON_TAP }              // lost positions (a reverted commit): the same
        KeyPriors.stateChanged("help", arrayOf("we")); runJobs()
        assertEquals("help", codes(computed.lastOrNull()?.taps))
        computed.clear()
        KeyPriors.tapsWhyOf = { dev.vibeboard.collect.TapsWhy.NO_TAPS }              // no taps for another reason: none, as before
        KeyPriors.stateChanged("helps", arrayOf("we")); runJobs()
        assertTrue(computed.isEmpty())
        KeyPriors.tapsWhyOf = { dev.vibeboard.collect.TapsWhy.MISMATCH }
        KeyPriors.stateChanged("helpsa", arrayOf("we")); runJobs()
        assertTrue(computed.isEmpty())
    }

    @Test fun theStateAfterAMarkIsComputedAheadLikeTheOneAfterASpace() {
        val taps = arrayListOf(tap('c'))
        KeyPriors.tapsOf = { t -> if (t.length == taps.size) ArrayList(taps) else null }
        KeyPriors.stateChanged("c", arrayOf("we")); runJobs()
        KeyPriors.touchDown(0, ','.code, 0f, 0f, 0L); runJobs()
        var r = computed.last()
        assertTrue(r.ahead); assertEquals("", r.typed)
        assertEquals(LiveDecoder.contextFrom(arrayOf("we", "c")), r.context)
        KeyPriors.touchUp(0)
        KeyPriors.touchDown(0, '.'.code, 0f, 0f, 0L); runJobs()
        r = computed.last()
        assertTrue(r.ahead); assertEquals("", r.typed)
        assertEquals(LiveDecoder.contextFrom(emptyArray()), r.context, "a sentence ends: the next word starts one")
        // a mark at a word start ends no word: nothing is computed
        KeyPriors.touchUp(0); KeyPriors.stateChanged("", arrayOf("we", "c")); runJobs()
        val n = computed.size
        KeyPriors.touchDown(0, ','.code, 0f, 0f, 0L); runJobs()
        assertEquals(n, computed.size)
        assertNotNull(KeyPriors.latest())
    }
}
