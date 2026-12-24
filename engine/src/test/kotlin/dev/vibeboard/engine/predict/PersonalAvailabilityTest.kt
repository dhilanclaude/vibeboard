// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.predict

import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.personal.PersonalModel
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * What a ranking could read of the user's store, told apart: all of it (also when the store is empty or does not know the context), a store that a write held
 * (partial: its words are missing, not absent), a store not read from its file yet, a store not in use. The model's worker waits a little for a write; a pass that
 * did not get the store says so. Synthetic words only.
 */
class PersonalAvailabilityTest {
    private val lex = Lexicon.of("the" to 5000L, "and" to 4000L, "you" to 3000L, "so" to 2000L, "purple" to 20L, "monkey" to 20L, "great" to 300L, "lmao" to 50L)
    private val index = PredictIndex(lex, IntArray(lex.size) { it })
    private val flat = object : LanguageModel { override val name = "flat"; override fun score(context: List<String>, candidates: List<String>) = DoubleArray(candidates.size) { -5.0 } }
    private val top = listOf(TokenLp(lex.indexOf("the"), -1f), TokenLp(lex.indexOf("and"), -1.2f))

    private fun store(): PersonalModel {
        val m = PersonalModel()
        repeat(6) { val w = "that was great lmao purple monkey".split(' '); for (i in w.indices) m.observe(w[i], w.getOrNull(i - 1), w.getOrNull(i - 2), 480_000L) }
        return m
    }

    private fun predictor(pm: PersonalModel?, state: PersonalState? = null, waitMs: Long = 40L) =
        Predictor(index, flat, null, PredictConfig(personalWaitMs = waitMs), { pm }, { PersonalPredict.WITH_MODEL }, personalState = { state }) { it }

    /** another thread holds the store's write lock (as a compaction or a rebase does) for [ms]; returns when it holds it */
    private fun hold(pm: PersonalModel, ms: Long): Thread {
        val held = CountDownLatch(1)
        val t = thread { pm.writeForTest { held.countDown(); Thread.sleep(ms) } }
        held.await()
        return t
    }

    private val hb = listOf(HbCand("purple", true))

    @Test fun aStoreThatIsThereIsReadyAndGivesItsContinuations() {
        val g = predictor(store()).gatherStated(listOf("lmao"), hb, top)
        assertEquals(PersonalState.READY, g.personal)
        assertFalse(g.waited)
        assertTrue(g.cands.any { it.key == "purple" && it.sources and Source.PERSONAL != 0 }, "the store's continuation is a candidate")
    }

    @Test fun anEmptyStoreAndAContextItDoesNotKnowAreReadyNotUnavailable() {
        assertEquals(PersonalState.READY, predictor(PersonalModel()).gatherStated(listOf("lmao"), hb, top).personal, "available and empty")
        assertEquals(PersonalState.READY, predictor(store()).gatherStated(listOf("zorp"), hb, top).personal, "available, the context is new")
    }

    @Test fun aStoreHeldByAWriteIsBusyAndPartialWhenNobodyWaits() {
        val pm = store()
        val t = hold(pm, 400)
        try {
            val g = predictor(pm, waitMs = 0).gatherStated(listOf("lmao"), hb, top)
            assertEquals(PersonalState.BUSY, g.personal)
            assertFalse(g.cands.any { it.sources and Source.PERSONAL != 0 }, "no continuation of the store: its words are missing")
            // the old entry point never waits and has no state, but it reads the same nothing
            assertFalse(predictor(pm).gather(listOf("lmao"), hb, top).any { it.sources and Source.PERSONAL != 0 })
        } finally { t.join() }
    }

    @Test fun aShortWriteIsWaitedForAndThePassHasTheWholeStore() {
        val pm = store()
        val t = hold(pm, 30)
        try {
            val g = predictor(pm, waitMs = 1000).gatherStated(listOf("lmao"), hb, top)
            assertEquals(PersonalState.READY, g.personal)
            assertTrue(g.waited, "it had to wait")
            assertTrue(g.cands.any { it.key == "purple" && it.sources and Source.PERSONAL != 0 })
        } finally { t.join() }
    }

    @Test fun theWaitIsBoundedAndASlowWriteLeavesTheStoreBusy() {
        val pm = store()
        val t = hold(pm, 700)
        try {
            val t0 = System.nanoTime()
            val g = predictor(pm, waitMs = 40).gatherStated(listOf("lmao"), hb, top)
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertEquals(PersonalState.BUSY, g.personal)
            assertTrue(ms < 400, "waited $ms ms for a budget of 40")
        } finally { t.join() }
    }

    @Test fun aStoreNotReadYetIsLoadingAndOneNotInUseIsOff() {
        assertEquals(PersonalState.LOADING, predictor(null, PersonalState.LOADING).gatherStated(listOf("lmao"), hb, top).personal)
        assertEquals(PersonalState.OFF, predictor(null, PersonalState.OFF).gatherStated(listOf("lmao"), hb, top).personal)
        assertEquals(PersonalState.OFF, predictor(null, null).gatherStated(listOf("lmao"), hb, top).personal, "no store and no reason: not in use")
        // the store came between the two questions: it was loading, not unused
        assertEquals(PersonalState.LOADING, predictor(null, PersonalState.READY).gatherStated(listOf("lmao"), hb, top).personal)
        assertTrue(PersonalState.BUSY.transient && PersonalState.LOADING.transient && !PersonalState.READY.transient && !PersonalState.OFF.transient)
    }

    @Test fun aBusyReadOfAnotherThreadDoesNotMakeThisPassBusy() {
        val pm = store()
        val t = hold(pm, 200)
        val other = thread { assertTrue(pm.continuations(listOf("lmao"), 4).isEmpty()) }   // misses on its own thread
        other.join(); t.join()
        assertEquals(PersonalState.READY, predictor(pm, waitMs = 0).gatherStated(listOf("lmao"), hb, top).personal)
    }
}
