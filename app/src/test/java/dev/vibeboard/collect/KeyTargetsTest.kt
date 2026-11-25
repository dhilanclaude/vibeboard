// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.KeyPriors
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The key-target shadow's side of the collector: which words and labels it gets, with which composing state, and how they are counted. Synthetic taps only. */
class KeyTargetsTest {
    private class Fake : KeyTargetHook {
        val jobs = ArrayList<KeyTargetJob>()
        var captures = 0
        override fun capture(typed: String): Any? { captures++; return "ctx:$typed" }
        override fun evaluate(job: KeyTargetJob) { jobs.add(job) }
    }

    private fun rig(): Pair<Rig, Fake> { val r = Rig(); val f = Fake(); r.c.keyTargets = f; return r to f }
    private fun codes(s: String) = IntArray(s.length) { s[it].code }
    private fun off(r: Rig, tier: String, zone: String, what: String) = r.counter("keyshadow.off.$tier.$zone.$what")

    @Test fun everyLabelledTapIsJudgedWithTheTapsBeforeIt() {
        val (r, f) = rig()
        r.word("hrllo", "hello"); r.c.flush()
        assertEquals(1, f.jobs.size)
        val j = f.jobs[0]
        assertEquals(Tier.AUTO, j.tier)
        assertContentEquals(intArrayOf(0, 1, 2, 3, 4), j.states)
        assertEquals("hello", j.labels.map { it.target.toChar() }.joinToString(""))
        // the context-aware key would have been e for the slipped tap: a wrong only
        KeyTargetTally.count(j, codes("hello"), KeyTargetTally.MODE_OFF)
        assertEquals(1L, r.counter("keyshadow.off.words"))
        assertEquals(5L, off(r, "auto", "edge", "taps"))     // the test geometry has no cell sizes: every tap counts as edge
        assertEquals(1L, off(r, "auto", "edge", "a_wrong_only"))
        assertEquals(0L, off(r, "auto", "edge", "b_wrong_only"))
        assertEquals(1L, off(r, "auto", "edge", "differ"))
    }

    @Test fun aKeyTheOtherRuleWouldHaveGotWrongCountsAsBWrongOnly() {
        val (r, f) = rig()
        r.word("hello"); r.c.flush()
        val j = f.jobs.single()
        assertEquals(Tier.PLAIN, j.tier)
        KeyTargetTally.count(j, codes("jello"), KeyTargetTally.MODE_OFF)
        assertEquals(1L, off(r, "plain", "edge", "b_wrong_only"))
        assertEquals(0L, off(r, "plain", "edge", "a_wrong_only"))
        KeyTargetTally.count(j, intArrayOf(Tap.NO_CODE, 'e'.code, 'l'.code, 'l'.code, 'o'.code), KeyTargetTally.MODE_OFF)   // an unknown key is left out
        assertEquals(9L, off(r, "plain", "edge", "taps"))
    }

    @Test fun theCaptureIsTakenAtTheCommitAndTravelsWithAnUndoneAutocorrection() {
        val (r, f) = rig()
        r.type("hrllo"); r.commitWord("hello", auto = true, typed = "hrllo")
        assertEquals(1, f.captures)
        r.c.lastCommitReverted()                       // backspace: the typed word is back
        r.commitWord("hrllo", typed = "hrllo")         // and kept as typed: gold labels from the original taps
        r.c.flush()
        val j = f.jobs.single()
        assertEquals(Tier.GOLD, j.tier)
        assertEquals("ctx:hrllo", j.captured)
        assertContentEquals(intArrayOf(0, 1, 2, 3, 4), j.states)
        assertEquals("hrllo", j.labels.map { it.target.toChar() }.joinToString(""))
    }

    @Test fun aMidWordFixIsJudgedOnlyWhenTheTapsBeforeItAreStillTheStateItWasTypedIn() {
        val (r, f) = rig()
        r.type("hr"); r.backspace(); r.type("ello"); r.commitWord("hello"); r.c.flush()
        val gold = f.jobs.single { it.tier == Tier.GOLD }
        assertContentEquals(intArrayOf(1), gold.states)
        assertEquals('r'.code, gold.labels[0].tap.code); assertEquals('e'.code, gold.labels[0].target)
        // two letters taken back and typed again: the second deleted tap (r) was typed after an h that is gone, so its state is not known
        val (r2, f2) = rig()
        r2.type("ahr"); r2.backspace(); r2.backspace(); r2.type("je"); r2.commitWord("aje"); r2.c.flush()
        val g2 = f2.jobs.single { it.tier == Tier.GOLD }
        assertContentEquals(intArrayOf(1, -1), g2.states)
    }

    @Test fun nothingInAFieldThatIsNotCollectedOrInIncognito() {
        for (cls in FieldClass.values().filter { !it.collected }) {
            val (r, f) = rig()
            r.c.startField(cls)
            r.word("hrllo", "hello"); r.c.flush()
            assertTrue(f.jobs.isEmpty() && f.captures == 0, "$cls")
        }
        val (r, f) = rig()
        r.c.setSuspended(true)
        r.word("hrllo", "hello"); r.c.flush()
        assertTrue(f.jobs.isEmpty() && f.captures == 0)
    }

    @Test fun aWordWithAKeyThatIsNotATapIsNotJudged() {
        val (r, f) = rig()
        r.type("he"); r.c.letterTyped('l'.code); r.c.eventDone(); r.type("lo")   // a letter that came from no tap (popup, paste)
        r.commitWord("hello"); r.c.flush()
        assertTrue(f.jobs.isEmpty())
    }

    @Test fun countsOfAWordInFlightAreDroppedByAnErase() {
        val (r, f) = rig()
        r.word("hello"); r.c.flush()
        val j = f.jobs.single()
        r.c.reset()                                    // "Erase collected data" while the shadow computes
        KeyTargetTally.count(j, codes("jello"), KeyTargetTally.MODE_OFF)
        assertTrue(r.store.counters.keys.none { it.name.startsWith("keyshadow.") })
    }

    @Test fun withTheSwitchOnThePlainKeyIsWhatTheTouchRemembered() {
        val (r, f) = rig()
        r.type("hello"); r.commitWord("hello"); r.c.flush()
        val j = f.jobs.single()
        val e = j.labels[1].tap
        e.priorState = KeyPriors.READY_CHANGED; e.staticCode = 'r'.code      // the prior turned a static r into the e the word has
        j.labels[2].tap.priorState = KeyPriors.READY_SAME
        assertContentEquals(codes("hrllo"), KeyTargetTally.staticCodes(j))
        KeyTargetTally.count(j, KeyTargetTally.staticCodes(j), KeyTargetTally.MODE_ON)
        assertEquals(1L, r.counter("keyshadow.on.plain.edge.b_wrong_only"))
        assertEquals(1L, r.counter("keyshadow.on.plain.edge.differ"))
        assertEquals(1L, r.counter("keyshadow.on.words"))
    }

    @Test fun theCoreOfThePrintedCellIsItsOwnZone() {
        val g = KeyGeometry(TestKb.profile, mapOf('e'.code to floatArrayOf(250f, 70f, 100f, 140f), 'r'.code to floatArrayOf(350f, 70f, 100f, 140f)))
        val core = Tap('e'.code, 260f, 80f, 1L, g)                 // within a quarter cell of the center
        val edge = Tap('e'.code, 290f, 80f, 2L, g)                 // 40 px of a 100 px cell: outside the core
        assertEquals(false, KeyTargetTally.edge(core)); assertEquals(true, KeyTargetTally.edge(edge))
        edge.stockCode = 'r'.code                                  // the zone is the printed key's, not the assigned one
        assertEquals(true, KeyTargetTally.edge(edge))
        val counts = HashMap<String, Long>()
        val job = KeyTargetJob(listOf(core, edge), listOf(TapLabel(core, 'e'.code, PosClass.FIRST, 2, false), TapLabel(edge, 'e'.code, PosClass.LAST, 2, false)),
            intArrayOf(0, 1), Tier.PLAIN, null) { n, v -> counts[n] = (counts[n] ?: 0L) + v }
        KeyTargetTally.count(job, intArrayOf('e'.code, 'r'.code), KeyTargetTally.MODE_OFF)
        assertEquals(1L, counts["keyshadow.off.plain.core.taps"]); assertEquals(1L, counts["keyshadow.off.plain.edge.taps"])
        assertEquals(1L, counts["keyshadow.off.plain.edge.b_wrong_only"]); assertEquals(null, counts["keyshadow.off.plain.core.differ"])
    }
}
