// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.settings.oldDefaults
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import dev.vibeboard.collect.PriorWatch
import dev.vibeboard.collect.Tap
import dev.vibeboard.collect.TestKb
import dev.vibeboard.collect.Timing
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
import java.util.IdentityHashMap
import java.util.PriorityQueue
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The key prior's scheduling (docs "Key priors in time"): priors computed ahead at touch-down, kept priors, the second finger of a rollover, why a touch
 * found no prior, and the ready share at a fast tempo with a fake clock (synthetic taps and a fake prior: only the scheduling is tested).
 */
@RunWith(RobolectricTestRunner::class)
@Config(shadows = [ShadowInputMethodService::class, ShadowLooper::class])
class KeyPriorsAheadTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val g = TestKb.geometry
    private val sig = g.profile.signature
    private val kg = ShadowTouch.keyboardGeometry(g)
    private val touch = TouchModel.simple(kg, 0.30, tailWeight = 0.04, tailScale = 3.0)
    /** what each fake prior was computed for: "typed|previous words" */
    private val tag = IdentityHashMap<KeyPrior, String>()
    private val computed = ArrayList<KeyPriors.Request>()
    private val jobs = ArrayDeque<Runnable>()
    private val taps = ArrayList<Tap>()
    private var typed = ""
    private var words = arrayListOf("we")

    @BeforeTest fun reset() {
        ShadowInputMethodService.reset()
        VbCollect.data()!!.clear()
        dev.vibeboard.collect.Keep.resetForTest()   // a gate left open by an earlier test class would refuse timing entries for its first seconds (Keep.allowedLate)
        KeyPriors.resetForTest(); LiveDecoder.reset()
        latinIME.prefs().edit { oldDefaults(); putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, false) }   // written for the defaults before generation 1
        VbCollect.startField(latinIME, EditorInfo(), Settings.getValues())
        KeyPriors.enabled = true   // startField read the (absent) preference: the default, off
        KeyPriors.setShownForTest(g)
        KeyPriors.runner = { jobs.addLast(it) }
        KeyPriors.tapsOf = { t -> if (t.length == taps.size) ArrayList(taps) else null }
        KeyPriors.compute = { r -> computed.add(r); fake(r) }
    }

    @AfterTest fun after() { KeyPriors.resetForTest(); KeyPriors.enabled = KeyPriors.DEFAULT }

    private fun fake(r: KeyPriors.Request): KeyPriors.Snapshot {
        val n = KeyPrior.CODES.size
        val p = KeyPrior(DoubleArray(n) { 1.0 / n }, 1.0, r.taps.size)
        tag[p] = "${r.typed.lowercase()}|${r.context.joinToString(" ")}"
        return KeyPriors.Snapshot(r.stateId, sig, p, touch, kg, ahead = r.ahead)
    }
    private fun tagOf(s: KeyPriors.Snapshot?): String? = s?.let { tag[it.ngram] }
    private fun runJobs() { while (jobs.isNotEmpty()) jobs.removeFirst().run() }
    private fun ready() = KeyPriors.latest()?.let { it.stateId == KeyPriors.currentState() } == true
    private fun commitState() = KeyPriors.stateChanged(typed, words.toTypedArray())
    private fun down(c: Char, ptr: Int = 0, dxP: Float = 0f, t: Long = 0L): Tap {
        val tap = TestKb.tap(c.code, t, dxP)
        KeyPriors.touchDown(ptr, c.code, tap.x, tap.y, tap.downMs)
        return tap
    }
    /** the key [c] of [tap] is committed (the finger [ptr] lifted) */
    private fun up(c: Char, tap: Tap, ptr: Int = 0) {
        KeyPriors.touchUp(ptr)
        if (c == ' ') { words.add(typed); typed = ""; taps.clear() } else { typed += c; taps.add(tap) }
        commitState()
    }
    private fun wrongAhead(): Int = Timing.log?.stages?.get("key_prior_ahead_wrong")?.count?.toInt() ?: 0

    @Test fun thePriorOfTheNextStateIsComputedAtTouchDownAndPublishedWhenTheStateBegins() {
        commitState(); runJobs()
        assertTrue(ready()); assertEquals("|we", tagOf(KeyPriors.latest()))
        val t = down('c'); runJobs()
        assertTrue(computed.last().ahead); assertEquals("c", computed.last().typed)
        val n = computed.size
        up('c', t)
        assertTrue(ready(), "published the moment the state begins")
        runJobs(); assertEquals(n, computed.size, "and not computed again")
        assertEquals("c|we", tagOf(KeyPriors.latest())); assertTrue(KeyPriors.latest()!!.ahead)
    }

    @Test fun aPriorComputedForAnotherStateIsNeverUsed() {
        commitState(); runJobs()
        down('c'); runJobs()                                   // computed ahead for c at the center of c
        up('v', TestKb.tap('v'.code, 0))                       // but v is committed (the finger slid)
        assertFalse(ready(), "the prior computed ahead for c is not taken for v")
        runJobs(); assertTrue(ready()); assertEquals("v|we", tagOf(KeyPriors.latest())); assertFalse(KeyPriors.latest()!!.ahead)
        down('a'); runJobs()                                   // ahead: a at the center of a
        up('a', TestKb.tap('a'.code, 0, dxP = 0.2f))           // the same letter, another position: another state
        assertFalse(ready())
        runJobs(); assertEquals("va|we", tagOf(KeyPriors.latest())); assertFalse(KeyPriors.latest()!!.ahead)
    }

    @Test fun aPriorComputedAheadIsNotTakenAfterTheContextChanged() {
        commitState(); runJobs()
        val t = down('c'); runJobs()
        KeyPriors.invalidate(KeyPriors.WHY_MOVED); words = arrayListOf("they")
        up('c', t)                                             // the same tap after other previous words
        assertFalse(ready())
        runJobs(); assertEquals("c|they", tagOf(KeyPriors.latest()))
    }

    @Test fun aKeptPriorIsNotTakenAfterTheDecoderChanged() {
        commitState(); runJobs()
        val t = down('c'); runJobs()
        LiveDecoderEpochForTest.bump()                         // the decoder was rebuilt (touch model, lexicon, user words, personal model)
        up('c', t)
        assertFalse(ready(), "kept from before the rebuild: not taken")
        runJobs(); assertTrue(ready())
    }

    @Test fun aComputationAheadStillRunningStandsForTheJobOfItsState() {
        commitState(); runJobs()
        val t = down('c')
        var landed = false
        KeyPriors.compute = { r -> computed.add(r); if (r.ahead && !landed) { landed = true; up('c', t); assertEquals(KeyPriors.WHY_RUNNING, KeyPriors.whyNotReady()) }; fake(r) }
        runJobs()
        assertTrue(landed); assertTrue(ready()); assertEquals("c|we", tagOf(KeyPriors.latest()))
        assertEquals(1, computed.count { it.typed == "c" }, "computed once, ahead")
    }

    @Test fun aComputationAheadForAStateThatDidNotComeIsNeverPublished() {
        commitState(); runJobs()
        down('c')
        var landed = false
        KeyPriors.compute = { r ->
            computed.add(r)
            if (r.ahead && !landed) { landed = true; up('x', TestKb.tap('x'.code, 0)); assertEquals(KeyPriors.WHY_BEHIND_AHEAD, KeyPriors.whyNotReady()) }
            fake(r)
        }
        runJobs()
        assertTrue(ready()); assertEquals("x|we", tagOf(KeyPriors.latest()))
    }

    @Test fun aSecondFingerTakesThePriorOfTheStateAfterTheFirstFingersKey() {
        commitState(); runJobs()
        val t1 = down('c', ptr = 0, t = 1000); runJobs()
        val s2 = assertNotNull(KeyPriors.secondFor(sig), "the second finger goes down while the first is down")
        assertEquals("c|we", tagOf(s2)); assertEquals(KeyPriors.AHEAD_ID, s2.stateId)
        val t2 = down('a', ptr = 1, t = 1060); runJobs()        // its own key: the state after c and a, computed ahead as well
        assertEquals("ca", computed.last().typed)
        val wrong = wrongAhead()
        up('c', t1, ptr = 0)                                    // the first finger's key is committed first
        assertTrue(ready()); assertEquals("c|we", tagOf(KeyPriors.latest()))
        up('a', t2, ptr = 1)
        assertTrue(ready()); assertEquals("ca|we", tagOf(KeyPriors.latest()))
        assertEquals(wrong, wrongAhead(), "the state the second finger assumed came")
    }

    @Test fun aSecondFingersPriorForAStateThatDidNotComeIsCounted() {
        commitState(); runJobs()
        down('c', ptr = 0, t = 1000); runJobs()
        assertNotNull(KeyPriors.secondFor(sig))
        val wrong = wrongAhead()
        up('x', TestKb.tap('x'.code, 1000), ptr = 0)            // the first finger slid to x
        assertEquals(wrong + 1, wrongAhead())
    }

    @Test fun noSecondFingerPriorWithoutAComputationAhead() {
        commitState(); runJobs()
        down('c', ptr = 0, t = 1000)                            // not computed yet
        assertNull(KeyPriors.secondFor(sig))
    }

    @Test fun theFirstLetterPriorOfTheNextWordIsComputedAtTheSpace() {
        commitState(); runJobs()
        for (c in "hi") { val t = down(c); runJobs(); up(c, t) }
        val sp = down(' '); runJobs()
        up(' ', sp)
        assertTrue(ready()); assertEquals("|we hi", tagOf(KeyPriors.latest())); assertTrue(KeyPriors.latest()!!.ahead)
    }

    @Test fun aStateThatRecursAfterABackspaceTakesItsKeptPrior() {
        commitState(); runJobs()
        for (c in "ca") { val t = down(c); runJobs(); up(c, t) }
        val n = computed.size
        typed = "c"; taps.removeAt(1); commitState()            // Backspace: the state after c again
        assertTrue(ready()); assertEquals("c|we", tagOf(KeyPriors.latest())); assertEquals(n, computed.size)
    }

    @Test fun theLegacySchedulingComputesNothingAhead() {
        KeyPriors.setKnobsForTest(legacy = true)
        commitState(); runJobs()
        val n = computed.size
        val t = down('c')
        assertTrue(jobs.isEmpty()); assertNull(KeyPriors.secondFor(sig)); assertEquals(n, computed.size)
        up('c', t)
        assertFalse(ready()); runJobs(); assertTrue(ready()); assertFalse(KeyPriors.latest()!!.ahead)
    }

    @Test fun whyATouchFoundNoPrior() {
        KeyPriors.invalidate(KeyPriors.WHY_FIELD)
        assertEquals(KeyPriors.WHY_FIELD, KeyPriors.whyNotReady())
        KeyPriors.invalidate(KeyPriors.WHY_MOVED)
        assertEquals(KeyPriors.WHY_MOVED, KeyPriors.whyNotReady())
        commitState()
        assertEquals(KeyPriors.WHY_QUEUED, KeyPriors.whyNotReady())
        runJobs(); assertTrue(ready())
        KeyPriors.stateChanged(null, null)
        assertEquals(KeyPriors.WHY_NO_TAPS, KeyPriors.whyNotReady())
        // the thread still computes a state that was replaced (each state after other previous words: nothing kept for it)
        KeyPriors.compute = { r -> computed.add(r); words = arrayListOf("two"); commitState(); assertEquals(KeyPriors.WHY_SUPERSEDED, KeyPriors.whyNotReady()); fake(r) }
        words = arrayListOf("one"); commitState(); jobs.removeFirst().run()
        KeyPriors.compute = { null }
        jobs.clear(); words = arrayListOf("three"); commitState(); runJobs()
        assertTrue(KeyPriors.whyNotReady() == KeyPriors.WHY_FAILED || KeyPriors.whyNotReady() == KeyPriors.WHY_REBUILD)
    }

    @Test fun theCountersSayWhy() {
        val counts = HashMap<String, Int>()
        val w = PriorWatch { _, name -> counts.merge(name, 1, Int::plus) }
        fun tap(st: Int, why: Int = 0, second: Boolean = false, wordStart: Boolean = false, ahead: Boolean = false, model: Int = 0) =
            TestKb.tap('a'.code, 0).also { it.priorState = st; it.priorWhy = why; it.priorSecond = second; it.priorWordStart = wordStart; it.priorAhead = ahead; it.priorModel = model }
        w.onTap(tap(KeyPriors.NOT_READY, KeyPriors.WHY_QUEUED, wordStart = true, model = 1), 1)
        w.onTap(tap(KeyPriors.READY_SAME, ahead = true), 1)
        w.onTap(tap(KeyPriors.NOT_READY, second = true), 1)
        w.onTap(tap(KeyPriors.READY_CHANGED, second = true, ahead = true), 1)
        w.onTap(tap(KeyPriors.READY_SAME, wordStart = true, model = 2), 1)
        w.onTap(tap(KeyPriors.NOT_READY, KeyPriors.WHY_FIELD, wordStart = true), 1)
        w.onTap(tap(KeyPriors.NOT_IN_PLAY), 1)
        assertEquals(4, counts["prior.touches"]); assertEquals(2, counts["prior.ready"])
        assertEquals(1, counts["prior.why.queued"]); assertEquals(1, counts["prior.why.field_start"]); assertEquals(1, counts["prior.why.rollover"])
        assertEquals(2, counts["prior.rollover"]); assertEquals(1, counts["prior.rollover_ready"])
        assertEquals(3, counts["prior.wordstart"]); assertEquals(1, counts["prior.wordstart_ready"])
        assertEquals(2, counts["prior.ahead"]); assertEquals(1, counts["prior.changed"])
        assertEquals(2, counts["prior.model_first"]); assertEquals(1, counts["prior.model_first_ready"])
        val whys = counts.filterKeys { it.startsWith(PriorWatch.WHY) && it != PriorWatch.WHY + "rollover" }.values.sum()
        assertEquals(counts["prior.touches"]!! - counts["prior.ready"]!!, whys, "the reasons add up to the touches without a ready prior")
    }

    @Test fun aWordStartAnnouncedWhileAnotherPageWasShownIsAskedWhenTheLettersComeBack() {
        KeyPriors.setShownForTest(null)                        // the symbols page: no letters geometry to ask for
        typed = ""; words = arrayListOf("we")
        KeyPriors.noteCause(KeyPriors.CAUSE_PUNCT); commitState(); runJobs()
        assertFalse(ready()); assertEquals(KeyPriors.WHY_NO_TAPS, KeyPriors.whyNotReady())
        KeyPriors.geometryShown(g); runJobs()                  // the letters are back: the prior is asked now, before the first tap
        assertTrue(ready()); assertEquals("|we", tagOf(KeyPriors.latest()))
        val n = computed.size
        KeyPriors.geometryShown(g); runJobs()
        assertEquals(n, computed.size, "a state that has its prior is not asked again")
    }

    @Test fun theCauseOfAWordStartTravelsWithTheTouch() {
        val tap = TestKb.tap('a'.code, 0)
        KeyPriors.unpackInfo(64 or (KeyPriors.CAUSE_PICK shl 10) or (2 shl 8) or KeyPriors.WHY_QUEUED, tap)
        assertTrue(tap.priorWordStart); assertEquals(KeyPriors.CAUSE_PICK, tap.priorCause); assertEquals(2, tap.priorModel); assertEquals(KeyPriors.WHY_QUEUED, tap.priorWhy)
        assertEquals("pick", KeyPriors.causeName(tap.priorCause)); assertEquals("other", KeyPriors.causeName(15))
        val r = TestKb.tap('a'.code, 0); KeyPriors.unpackInfo((1 shl 14) or (2 shl 8) or (KeyPriors.CAUSE_MOVED shl 10), r)
        assertTrue(r.priorResumed); assertFalse(r.priorWordStart); assertEquals(2, r.priorModel)
    }

    // ---- the ready share at a fast tempo, with a fake clock

    private class Ev(val t: Long, val seq: Int, val act: () -> Unit)

    /** first-finger touches, of those ready, second-finger touches, of those ready */
    private data class Share(val touches: Int, val ready: Int, val second: Int, val secondReady: Int) {
        val share get() = ready.toDouble() / touches
    }

    /**
     * Two thumbs typing [text]: each key belongs to the thumb of its half of the keyboard; the next touch goes down [crossMs] (other thumb) or [sameMs]
     * (same thumb) after the previous one, +-[jitter], each press lasts [pressMs] +-15 ms; a key is committed when its finger is lifted (in the order
     * the keys went down). Every job of the prior's thread takes [jobMs] of the fake clock, during which the touches keep coming.
     */
    private fun simulate(legacy: Boolean, jobMs: Long, text: String, crossMs: Long = 110, sameMs: Long = 185, pressMs: Long = 57, jitter: Double = 0.45): Share {
        KeyPriors.resetForTest(); KeyPriors.enabled = true; KeyPriors.setShownForTest(g)
        KeyPriors.tapsOf = { s -> if (s.length == taps.size) ArrayList(taps) else null }
        taps.clear(); typed = ""; words = arrayListOf("we"); computed.clear(); jobs.clear()
        var now = 0L
        KeyPriors.clock = { now * 1_000_000L }
        KeyPriors.setKnobsForTest(legacy)
        val events = PriorityQueue<Ev>(compareBy<Ev>({ it.t }, { it.seq }))
        var seq = 0
        var busy = false
        fun work() { while (!busy && jobs.isNotEmpty()) { busy = true; try { jobs.removeFirst().run() } finally { busy = false } } }
        fun drain(until: Long) {
            while (true) {
                val e = events.peek() ?: break
                if (e.t > until) break
                events.poll(); now = maxOf(now, e.t); e.act()
                work()
            }
        }
        KeyPriors.runner = { jobs.addLast(it) }
        KeyPriors.compute = { r -> val end = now + jobMs; drain(end); now = end; fake(r) }
        var touches = 0; var ready = 0; var second = 0; var secondReady = 0
        val rnd = java.util.Random(7)
        fun jit(ms: Long) = (ms * (1 + jitter * (rnd.nextDouble() * 2 - 1))).toLong()
        val downAt = LongArray(text.length); val upAt = LongArray(text.length)
        var t = 100L
        for (i in text.indices) {
            downAt[i] = t; upAt[i] = t + maxOf(25L, jit(pressMs).coerceIn(pressMs - 22, pressMs + 18))
            val side = { c: Char -> if (c == ' ') 2 else if (TestKb.cx(c.code) < TestKb.WIDTH / 2f) 0 else 1 }
            if (i + 1 < text.length) t += maxOf(35L, jit(if (side(text[i]) == side(text[i + 1]) && side(text[i]) != 2) sameMs else crossMs))
        }
        val committed = BooleanArray(text.length)
        val ptrOf = IntArray(text.length)
        val downPtrs = HashSet<Int>()
        val tapOf = arrayOfNulls<Tap>(text.length)
        events.add(Ev(0, seq++) { commitState() })
        for (i in text.indices) {
            val c = text[i]
            events.add(Ev(downAt[i], seq++) {
                val p = (0..9).first { it !in downPtrs }; ptrOf[i] = p
                if (downPtrs.isEmpty()) { touches++; if (ready()) ready++ } else { second++; if (KeyPriors.secondFor(sig) != null) secondReady++ }
                if (downPtrs.isEmpty()) KeyPriors.firstFinger()
                downPtrs.add(p)
                val tap = TestKb.tap(c.code, downAt[i]); tapOf[i] = tap
                KeyPriors.touchDown(p, c.code, tap.x, tap.y, tap.downMs)
            })
            events.add(Ev(upAt[i], seq++) {
                for (j in 0..i) if (!committed[j]) { committed[j] = true; downPtrs.remove(ptrOf[j]); up(text[j], tapOf[j]!!, ptrOf[j]) }
            })
        }
        drain(Long.MAX_VALUE)
        return Share(touches, ready, second, secondReady)
    }

    @Test fun theReadyShareAtAFastTempoBeforeAndAfter() {
        val text = "the quick brown fox jumps over the lazy dog and we were going to see you there tomorrow if that works for you all ".repeat(3)
        for (jobMs in longArrayOf(6, 20, 40)) {
            val before = simulate(legacy = true, jobMs = jobMs, text = text)
            val after = simulate(legacy = false, jobMs = jobMs, text = text)
            println("KEYREADY-SIM job ${jobMs} ms: before ${before.ready}/${before.touches} = ${"%.3f".format(before.share)} (second fingers ${before.secondReady}/${before.second}); " +
                "after ${after.ready}/${after.touches} = ${"%.3f".format(after.share)} (second fingers ${after.secondReady}/${after.second})")
            assertEquals(before.touches + before.second, after.touches + after.second)
            assertEquals(0, before.secondReady, "before: no prior for a second finger")
            assertTrue(after.share >= before.share, "never worse")
            if (jobMs >= 20) assertTrue(after.share > before.share + 0.05, "computing at touch-down gains where the job is slow")
            if (jobMs <= 20) assertTrue(after.share > 0.95, "at a phone's typical job time nearly every first finger has its prior")
            assertTrue(after.second == 0 || after.secondReady * 2 >= after.second, "most second fingers have the prior of the state after the first key")
        }
    }
}

/** a decoder epoch for the tests: [bump] makes the next kept prior's epoch differ from the earlier ones */
internal object LiveDecoderEpochForTest {
    fun bump() = LiveDecoder.setEpochForTest(Any())
}
