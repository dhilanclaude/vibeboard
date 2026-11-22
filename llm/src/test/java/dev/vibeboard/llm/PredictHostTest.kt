// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assume.assumeTrue
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** The next-token API against the real model on the host JVM (same switches as [NativeBackendHostTest]). */
class PredictHostTest {
    private val model = System.getProperty("vb.llm.model")?.takeIf { it.isNotEmpty() && File(it).isFile }

    @Test fun topTokensAreOrderedWordStartsAndMatchWholeWordFirstTokenScores() {
        assumeTrue("no host model configured", model != null)
        val engine = LlmEngine(NativeBackend(), "", LlmEngine.Settings(threads = 4))
        try {
            engine.setModel(model)
            val done = CountDownLatch(1)
            val ref = AtomicReference<LlmOutcome<PredictResult>>()
            var firstOfMuch = -2
            // the text ends in a space: the candidates are word starts with a leading space
            engine.predict("Thank you very ", 50, { top ->
                firstOfMuch = NativeBackend().firstTokens(listOf("much"), " ").first()
                listOf("much", "well", "lol")
            }) { ref.set(it); done.countDown() }
            assertTrue(done.await(120, TimeUnit.SECONDS), "no result")
            val r = ref.get()
            assertIs<LlmOutcome.Done<PredictResult>>(r)
            val p = r.value
            assertEquals(50, p.topTokens.size)
            for (i in 1 until p.topTokens.size) assertTrue(p.topTokens[i - 1].logProb >= p.topTokens[i].logProb, "not ordered at $i")
            assertTrue(p.topTokens.all { it.logProb <= 0f })
            assertTrue(p.topTokens.sumOf { Math.exp(it.logProb.toDouble()) } <= 1.0001)
            assertTrue(firstOfMuch >= 0)
            val at = p.topTokens.indexOfFirst { it.id == firstOfMuch }
            assertTrue(at in 0..9, "' much' is not among the best next tokens (at $at)")
            // the first-token score of the whole-word call is the same number as the token's log-prob (same context state)
            val much = p.score.words[0]
            assertTrue(abs(much.firstLogProb - p.topTokens[at].logProb) < 1e-3, "${much.firstLogProb} vs ${p.topTokens[at].logProb}")
            assertTrue(much.scorable && much.logProb > p.score.words[2].logProb, "'much' should beat 'lol' after 'very'")
            // context size as the log needs it: words and the tokens without the priming prefix
            assertTrue(p.context.words in 2..4, "words ${p.context.words}")
            assertTrue(p.context.prefixTokens > 0 && p.context.tokens > p.context.prefixTokens)
            assertTrue(p.msContext >= 0 && p.msScore > 0)
        } finally {
            engine.shutdown()
        }
    }

    @Test fun firstTokensAreContextIndependentAndUnscorableWordsAreMinusOne() {
        assumeTrue("no host model configured", model != null)
        val engine = LlmEngine(NativeBackend(), "", LlmEngine.Settings(threads = 2))
        try {
            engine.setModel(model)
            val done = CountDownLatch(1)
            val ref = AtomicReference<IntArray>()
            engine.exclusive({ b -> b.firstTokens(listOf("the", "lmao", "", "café", "don't"), " ") + b.firstTokens(listOf("the"), "") }) { ref.set(it); done.countDown() }
            assertTrue(done.await(120, TimeUnit.SECONDS))
            val a = ref.get()
            assertTrue(a[0] >= 0 && a[1] >= 0 && a[2] == -1 && a[3] >= 0 && a[4] >= 0, a.joinToString())
            assertTrue(a[5] >= 0 && a[5] != a[0], "with and without the leading space the first token differs")
        } finally {
            engine.shutdown()
        }
    }
}
