// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import dev.vibeboard.engine.decode.ScoreLayout
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * End-to-end test of the JNI layer and the Kotlin engine against the real model, on the host JVM. Runs only when
 * gradle gets -Pvb.llm.libdir (directory with the host build of libvb_llm.so) and -Pvb.llm.model (GGUF file).
 */
class NativeBackendHostTest {
    private val model = System.getProperty("vb.llm.model")?.takeIf { it.isNotEmpty() && File(it).isFile }

    // ggml's threads spin at barriers and crawl when more threads are runnable than cores (a busy shared build machine):
    // two threads keep these tests quick there
    @Test fun benchmarkMeasuresAboutSixtyFourTokens() {
        assumeTrue("no host model configured", model != null)
        val engine = LlmEngine(NativeBackend(), "", LlmEngine.Settings(threads = 2))
        try {
            engine.setModel(model)
            val done = CountDownLatch(1)
            val ref = AtomicReference<BenchmarkResult>()
            Benchmark.run(engine) { ref.set(it); done.countDown() }
            assertTrue(done.await(600, TimeUnit.SECONDS), "benchmark did not finish")
            val r = ref.get()
            assertTrue(r.error == null, r.error ?: "")
            assertTrue(r.evalTokens in 56..80, "evaluated ${r.evalTokens} tokens")
            assertTrue(r.msPerToken > 0 && r.scoreMs > 0 && r.candidates == 20 && (r.loadMs ?: 0.0) > 0)
            assertTrue(r.format().contains("ms/token"))
        } finally {
            engine.shutdown()
        }
    }

    @Test fun sequentialAndBatchedScoringAgreeAndStateOpsAreMeasured() {
        assumeTrue("no host model configured", model != null)
        val engine = LlmEngine(NativeBackend(), "", LlmEngine.Settings(threads = 2))
        try {
            engine.setModel(model)
            val done = CountDownLatch(1)
            val ref = AtomicReference<BenchmarkResult>()
            Benchmark.run(engine) { ref.set(it); done.countDown() }
            assertTrue(done.await(600, TimeUnit.SECONDS), "benchmark did not finish")
            val r = ref.get()
            assertTrue(r.error == null, r.error ?: "")
            println("BENCHMARK-OUTPUT\n" + r.format())
            val s = r.score20!!
            assertTrue(s.batchedMs > 0 && s.sequentialMs > 0 && s.nodes > 0)
            assertEquals(s.nodes, s.sequentialDecodes, "sequential: one decode per token")
            assertTrue(s.batchedDecodes < s.sequentialDecodes, "batched needs fewer decodes")
            assertTrue((r.strategyDiff ?: 99.0) < 0.5, "strategies differ by ${r.strategyDiff}")
            assertTrue(r.appendMs != null && r.saveMs != null && r.restoreMs != null && r.consistencyOneByOne != null)
            assertTrue(r.format().lines().size <= 16 && r.probes.size >= 5)
            assertEquals(LlmStrategy.DEFAULT, engine.strategy())
        } finally {
            engine.shutdown()
        }
    }

    @Test fun scoresThroughJniWithUnicodeText() {
        assumeTrue("no host model configured", model != null)
        val engine = LlmEngine(NativeBackend(), "", LlmEngine.Settings(threads = 4))
        try {
            engine.setModel(model)
            val done = CountDownLatch(1)
            val ref = AtomicReference<LlmOutcome<ScoreResult>>()
            // emoji (surrogate pairs), accents and an apostrophe in the context; candidates with an apostrophe and accents
            engine.score(ScoreRequest("I can’t believe it 😂 café time, let’s go to the ", listOf("park", "Park", "café", "don't", "", "unbelievably"), 7)) {
                ref.set(it); done.countDown()
            }
            assertTrue(done.await(60, TimeUnit.SECONDS), "no result")
            val r = ref.get()
            assertIs<LlmOutcome.Done<ScoreResult>>(r)
            val w = r.value.score.words
            assertEquals(6, w.size)
            assertTrue(w[0].scorable && w[0].logProb < 0 && w[0].logProb <= w[0].firstLogProb + 1e-4f)
            assertTrue(!w[4].scorable, "empty word is not scorable")
            assertTrue(w[5].tokenCount > 1)
            assertEquals(LlmEngine.State.Ready, engine.state)
            // same text again: everything is reused
            val again = CountDownLatch(1)
            val second = AtomicReference<LlmOutcome<ScoreResult>>()
            engine.score(ScoreRequest("I can’t believe it 😂 café time, let’s go to the ", listOf("park"), 8)) { second.set(it); again.countDown() }
            assertTrue(again.await(60, TimeUnit.SECONDS))
            val s2 = (second.get() as LlmOutcome.Done<ScoreResult>).value
            assertEquals(0, s2.context.tokensEvaluated)
            // same word, scored alone instead of with five others: K-quant models depend slightly on the batch shape
            assertEquals(w[0].logProb, s2.score.words[0].logProb, 0.05f)
            // next words
            val nw = CountDownLatch(1)
            val nwRef = AtomicReference<LlmOutcome<NextWordsResult>>()
            engine.nextWords("Thank you so much for your ", "he", 5) { nwRef.set(it); nw.countDown() }
            assertTrue(nw.await(60, TimeUnit.SECONDS))
            val words = (nwRef.get() as LlmOutcome.Done<NextWordsResult>).value.words
            assertTrue(words.isNotEmpty() && words.all { it.word.startsWith("he", ignoreCase = true) && it.logProb.isFinite() }, words.toString())
        } finally {
            engine.shutdown()
        }
    }

    /** p2-llmfast: the word memo answers a repeated scoring only after exactly the same text, and flat scoring agrees with batched. */
    @Test fun theWordMemoIsUsedOnlyForTheSameContextAndFlatScoringAgreesWithBatched() {
        assumeTrue("no host model configured", model != null)
        val engine = LlmEngine(NativeBackend(), "", LlmEngine.Settings(threads = 2))
        try {
            engine.setModel(model)
            val done = CountDownLatch(1)
            val err = AtomicReference<String?>(null)
            engine.exclusive({ b ->
                val words = listOf("the", "there", "restaurant", "teh", "don't")
                val a = "We met at the station and then"
                fun check(ok: Boolean, what: String) { if (!ok && err.get() == null) err.set(what) }
                b.setStrategy(LlmStrategy.BATCHED)
                check(b.setContext("$a ").status == LlmStatus.OK, "context")
                val w0 = System.nanoTime()
                val s1 = b.scoreWords(words)
                val wall = (System.nanoTime() - w0) / 1e6
                // JNI and marshalling: wall time around the call minus the native timer (printed for the speed notes)
                println("JNI_OVERHEAD_MS " + String.format(java.util.Locale.US, "%.3f", wall - s1.ms) + " native_ms " + String.format(java.util.Locale.US, "%.2f", s1.ms))
                check(s1.status == LlmStatus.OK && s1.memoHits == 0 && s1.decodes > 0, "first scoring decodes: ${s1.memoHits} ${s1.decodes}")
                val s2 = b.scoreWords(words)
                check(s2.memoHits == words.size && s2.decodes == 0, "the same context again: all from the memo (${s2.memoHits})")
                check(s1.words.map { it.logProb } == s2.words.map { it.logProb }, "memo values identical")
                // the raw answer, read through the layout the evaluation tools share (ScoreLayout in :engine)
                val raw = NativeLlm.scoreWords(words.toTypedArray())
                check(ScoreLayout.valid(raw, words.size), "raw answer of ${raw.size} numbers is not in ScoreLayout's layout (header ${ScoreLayout.HEADER})")
                if (ScoreLayout.valid(raw, words.size)) {
                    val lp = ScoreLayout.logProbs(raw, words.size, -60.0)!!
                    check(lp.any { it > -60.0 }, "the evaluation tools' reader gets model scores: ${lp.toList()}")
                    for (k in words.indices) {
                        val x = ScoreLayout.logProb(raw, k).toFloat(); val y = s2.words[k].logProb
                        check(x == y && ScoreLayout.tokens(raw, k) == s2.words[k].tokenCount, "tools' reader v NativeBackend for '${words[k]}': $x v $y")
                    }
                }
                b.setContext("We met at the station and so ")
                val s3 = b.scoreWords(words)
                check(s3.memoHits == 0, "the last word changed: no hit (${s3.memoHits})")
                b.setContext("$a ")
                check(b.scoreWords(words).memoHits == words.size, "back to the first text: its memo is used")
                b.setStrategy(LlmStrategy.FLAT)   // clears the memo
                val f = b.scoreWords(words)
                check(f.memoHits == 0 && f.decodes == 1 && f.flatGroups == 1, "flat: one decode, no stale memo (${f.memoHits} ${f.decodes})")
                for (k in words.indices) {
                    val x = s1.words[k].logProb; val y = f.words[k].logProb
                    check(x.isFinite() == y.isFinite() && (!x.isFinite() || Math.abs(x - y) < 0.1), "flat vs batched '${words[k]}': $x vs $y")
                }
                b.setStrategy(LlmStrategy.COST)
                val c = b.scoreWords(words + listOf("tomorrow"))
                check(c.status == LlmStatus.OK && c.costFixedMs > 0 && c.costRowMs > 0, "cost strategy scores and reports its model")
                b.setStrategy(LlmStrategy.DEFAULT)
            }) { done.countDown() }
            assertTrue(done.await(300, TimeUnit.SECONDS), "did not finish")
            assertEquals(null, err.get())
        } finally {
            engine.shutdown()
        }
    }

    /** "Suggest emojis": the chance of an emoji after a word is the same read from the word's end row and as the context's next token; all scoring strategies and the memo have it. */
    @Test fun theChanceOfAnEmojiAfterAWord() {
        assumeTrue("no host model configured", model != null)
        val engine = LlmEngine(NativeBackend(), "", LlmEngine.Settings(threads = 2))
        try {
            engine.setModel(model)
            val done = CountDownLatch(1)
            val err = AtomicReference<String?>(null)
            engine.exclusive({ b ->
                fun check(ok: Boolean, what: String) { if (!ok && err.get() == null) err.set(what) }
                fun close(x: Double, y: Double) = Math.abs(Math.log(x) - Math.log(y)) < 0.2
                val texts = listOf("omg that is so" to "funny", "I passed the exam, time for a" to "party", "The committee approved the annual" to "budget", "good morning" to "everyone")
                val p = HashMap<String, Double>()
                for ((t, w) in texts) {
                    b.setContext("$t ")
                    b.setStrategy(LlmStrategy.BATCHED)
                    val one = b.scoreWords(listOf(w, "the")).words[0]
                    val memo = b.scoreWords(listOf(w, "the")).words[0]
                    b.setStrategy(LlmStrategy.FLAT)
                    val flat = b.scoreWords(listOf(w, "the")).words[0]
                    b.setStrategy(LlmStrategy.DEFAULT)
                    check(b.setContext("$t $w ").status == LlmStatus.OK, "context")
                    val next = b.emojiStart()
                    println("EMOJI_START '$t $w' " + String.format(java.util.Locale.US, "%.2e %.2e %.2e %.2e", one.endEmoji, memo.endEmoji, flat.endEmoji, next))
                    check(one.endEmoji in 0f..one.endSpace && one.endEmoji > 0f, "part of the space: ${one.endEmoji} ${one.endSpace}")
                    check(memo.endEmoji == one.endEmoji, "memo")
                    check(close(one.endEmoji.toDouble(), flat.endEmoji.toDouble()), "flat ${flat.endEmoji} v ${one.endEmoji}")
                    check(close(one.endEmoji.toDouble(), next), "next token $next v ${one.endEmoji}")
                    p[w] = next
                }
                check(p.getValue("funny") > 3 * p.getValue("budget") && p.getValue("party") > 3 * p.getValue("budget"), "$p")
            }) { done.countDown() }
            assertTrue(done.await(300, TimeUnit.SECONDS), "did not finish")
            assertEquals(null, err.get())
        } finally {
            engine.shutdown()
        }
    }
}
