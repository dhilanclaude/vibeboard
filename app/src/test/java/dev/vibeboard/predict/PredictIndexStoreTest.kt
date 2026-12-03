// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.predict.TokenLp
import dev.vibeboard.llm.FakeBackend
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.shadow.DecoderShadow
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.CopyOnWriteArraySet
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/** The first-token index: built off the calling (main) thread, on the model's worker and a builder thread, cached, per lexicon. */
@RunWith(RobolectricTestRunner::class)
class PredictIndexStoreTest {
    private val lex = Lexicon.of("lol" to 500L, "lmao" to 400L, "haha" to 300L, "the" to 900L)
    private val seenThreads = CopyOnWriteArraySet<String>()
    private val backend = FakeBackend().apply { firstTokenOf = { w -> seenThreads.add(Thread.currentThread().name); if (w == "the") 9 else 7 } }
    private val file = File.createTempFile("model", ".gguf")
    private val engine = LlmEngine(backend, "", LlmEngine.Settings(threads = 1)).also { it.setModel(file.path, pinned = true) }

    @AfterTest fun tearDown() { engine.shutdown(); file.delete(); PredictIndexStore.reset(); DecoderShadow.reset() }

    private fun awaitPredictor(lead: String = " ", cap: Boolean = false) = run {
        val until = System.currentTimeMillis() + 15_000
        var p = PredictIndexStore.predictor(engine, lead, cap, null)
        while (p == null && System.currentTimeMillis() < until) { Thread.sleep(20); p = PredictIndexStore.predictor(engine, lead, cap, null) }
        p
    }

    @Test fun nothingIsBuiltBeforeALexiconExistsAndTheCallerNeverWaits() {
        DecoderShadow.reset()
        assertNull(PredictIndexStore.predictor(engine, " ", false, null))
        DecoderShadow.installLexiconForTest(lex)
        val caller = Thread.currentThread().name
        assertNull(PredictIndexStore.predictor(engine, " ", false, null), "the first ask only starts the build")
        val p = awaitPredictor()
        assertNotNull(p)
        assertTrue(seenThreads.isNotEmpty() && caller !in seenThreads, "the model's tokenizer ran on the model's worker, not on the caller: $seenThreads")
        assertTrue(seenThreads.all { it == "vb-llm" }, seenThreads.toString())
    }

    @Test fun theIndexFindsWordsByTheModelsTokensAndIsCached() {
        DecoderShadow.installLexiconForTest(lex)
        val p = awaitPredictor()!!
        val c = p.gather(emptyList(), emptyList(), listOf(TokenLp(9, -1f), TokenLp(7, -2f)))
        assertEquals(setOf("the", "lol", "lmao", "haha"), c.map { it.key }.toSet())
        assertSame(p, awaitPredictor(), "built once")
        assertEquals(1, PredictIndexStore.builds)
        // another variant (shown capitalized, as at a sentence start) is its own index
        val q = awaitPredictor(lead = "", cap = true)!!
        assertTrue(q !== p)
        assertEquals("Lol", q.gather(emptyList(), emptyList(), listOf(TokenLp(7, -2f))).first { it.key == "lol" }.display)
    }

    /** A rebuild (the personal store learned a word) makes the same index but asks the model's tokenizer only for what changed: here nothing, the lexicon is the same. */
    @Test fun aRebuildAsksTheTokenizerOnlyForWhatChanged() {
        val asked = java.util.concurrent.atomic.AtomicInteger()
        backend.firstTokenOf = { w -> asked.incrementAndGet(); if (w == "the") 9 else 7 }
        DecoderShadow.installLexiconForTest(lex)
        val p = awaitPredictor()!!
        assertEquals(4, asked.get(), "the first build tokenizes the whole lexicon")
        val before = p.gather(emptyList(), emptyList(), listOf(TokenLp(9, -1f), TokenLp(7, -2f))).map { it.key }.toSet()
        PredictIndexStore.markStale()
        PredictIndexStore.idleRebuild(System.currentTimeMillis())
        val until = System.currentTimeMillis() + 15_000
        while (PredictIndexStore.builds < 2 && System.currentTimeMillis() < until) Thread.sleep(20)
        assertEquals(2, PredictIndexStore.builds, "rebuilt")
        assertEquals(4, asked.get(), "no word of the unchanged lexicon was asked again")
        val q = awaitPredictor()!!
        assertTrue(q !== p, "a new pipeline replaced the old one")
        assertEquals(before, q.gather(emptyList(), emptyList(), listOf(TokenLp(9, -1f), TokenLp(7, -2f))).map { it.key }.toSet(), "the same index")
    }

    /** A model with another vocabulary imported over the first: its token ids are not the first one's, so the index is built again from the new model's tokens, with no restart. */
    @Test fun aNewModelGetsANewIndexBuiltFromItsOwnTokens() {
        DecoderShadow.installLexiconForTest(lex)
        var second = false
        backend.firstTokenOf = { w -> if (!second) (if (w == "the") 9 else 7) else (if (w == "the") 19 else 17) }
        val p1 = awaitPredictor()!!
        assertEquals(setOf("lol", "lmao", "haha"), p1.gather(emptyList(), emptyList(), listOf(TokenLp(7, -2f))).map { it.key }.toSet())
        val builds1 = PredictIndexStore.builds
        val gen1 = engine.generation
        // the same path, another identity: the model was replaced
        second = true
        engine.setModel(file.path, pinned = true, identity = "other-model")
        assertTrue(engine.generation != gen1)
        val p2 = awaitPredictor()!!
        assertTrue(p2 !== p1, "a different pipeline")
        assertEquals(builds1 + 1, PredictIndexStore.builds, "the index was built again")
        assertTrue(p2.gather(emptyList(), emptyList(), listOf(TokenLp(7, -2f))).isEmpty(), "the old model's ids find nothing")
        assertEquals(setOf("lol", "lmao", "haha"), p2.gather(emptyList(), emptyList(), listOf(TokenLp(17, -2f))).map { it.key }.toSet())
        assertEquals(setOf("the"), p2.gather(emptyList(), emptyList(), listOf(TokenLp(19, -1f))).map { it.key }.toSet())
    }
}
