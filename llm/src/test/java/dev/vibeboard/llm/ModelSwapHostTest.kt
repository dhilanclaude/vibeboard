// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File
import java.io.FileInputStream
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

/**
 * Two real models with different vocabularies imported one over the other (the same file path), the second without a restart: the header is read, the
 * identity changes, the engine unloads and loads again, and the model answers with its own tokens and scores. Runs only when gradle gets
 * -Pvb.llm.libdir, -Pvb.llm.model (first GGUF) and -Pvb.llm.model2 (a second one).
 */
class ModelSwapHostTest {
    private fun prop(n: String) = System.getProperty(n)?.takeIf { it.isNotEmpty() && File(it).isFile }?.let { File(it) }
    private val m1 = prop("vb.llm.model")
    private val m2 = prop("vb.llm.model2")

    private fun importFile(store: ModelStore, f: File): InstalledModel {
        val r = store.stage({ FileInputStream(f) }, f.name, f.length())
        val staged = when (r) { is ImportResult.Verified -> r.staged; is ImportResult.Unknown -> r.staged; else -> error("import: ${r::class.simpleName}") }
        return store.install(staged)!!
    }

    private fun scoreOnce(e: LlmEngine): Float {
        val latch = CountDownLatch(1); val out = AtomicReference<LlmOutcome<ScoreResult>>()
        e.score(ScoreRequest("We went to the shop and bought some ", listOf("bread"))) { out.set(it); latch.countDown() }
        assertTrue(latch.await(300, TimeUnit.SECONDS), "no answer")
        val done = out.get(); assertIs<LlmOutcome.Done<ScoreResult>>(done, "outcome $done")
        return done.value.score.words[0].logProb
    }

    private fun firstTokens(e: LlmEngine): IntArray {
        val latch = CountDownLatch(1); val out = AtomicReference<IntArray?>()
        e.exclusive({ b -> b.firstTokens(listOf("the", "bread", "shop", "tomorrow"), " ") }) { out.set(it); latch.countDown() }
        assertTrue(latch.await(300, TimeUnit.SECONDS)); return out.get()!!
    }

    @Test fun twoRealModelsOneAfterTheOtherWithoutARestart() {
        assumeTrue("needs -Pvb.llm.model and -Pvb.llm.model2", m1 != null && m2 != null)
        val dir = Files.createTempDirectory("vbswap").toFile()
        val store = ModelStore(File(dir, "llm"))
        val events = CopyOnWriteArrayList<String>()
        val e = LlmEngine(NativeBackend(), "", LlmEngine.Settings(threads = 2))
        e.eventListener = LlmEngine.EngineListener { k, _ -> events += k }
        try {
            val a = importFile(store, m1!!)
            println("first:  ${a.displayName} ${a.gguf} identity ${a.identity}")
            e.setModel(a.file.path, a.verified, a.identity, a.profile.priming)
            val s1 = scoreOnce(e); val t1 = firstTokens(e); val g1 = e.generation
            val b = importFile(store, m2!!)   // over the first: the same path
            println("second: ${b.displayName} ${b.gguf} identity ${b.identity}")
            assertEquals(a.file.path, b.file.path)
            assertNotEquals(a.identity, b.identity)
            assertTrue(a.gguf!!.vocabSize > 1000 && b.gguf!!.vocabSize > 1000)
            assertNotEquals(a.gguf!!.vocabSize, b.gguf!!.vocabSize, "the two models have different vocabularies")
            e.setModel(b.file.path, b.verified, b.identity, b.profile.priming)
            assertNotEquals(g1, e.generation)
            val s2 = scoreOnce(e); val t2 = firstTokens(e)
            println("score first ${"%.3f".format(s1)} second ${"%.3f".format(s2)}; tokens ${t1.toList()} -> ${t2.toList()}; events $events")
            assertNotEquals(s1, s2, "the second model answers, not the first one still in memory")
            assertTrue(t1.zip(t2).any { it.first != it.second }, "the same words have other token ids")
            assertEquals(2, events.count { it == "llm_load" })
            assertEquals(1, events.count { it == "llm_unload_model_change" })
            // and back: the first model again, its own numbers
            val a2 = importFile(store, m1)   // imported over the second one
            e.setModel(a2.file.path, a2.verified, a2.identity, a2.profile.priming)
            assertEquals(s1, scoreOnce(e), 1e-3f)
        } finally {
            e.shutdown(); dir.deleteRecursively()
        }
    }
}
