// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File
import java.io.FileInputStream
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertIs
import kotlin.test.assertTrue

/**
 * Host check of a model's whole-word scores on synthetic corrections (typed slip vs intended word, after a context): prints, per model file, the log-probability
 * difference intended minus typed and what the model-weighted rule would say with the n-gram score left out. Runs only with -Pvb.llm.libdir and -Pvb.llm.model (a GGUF).
 */
class ModelDecisionHostTest {
    private val m1 = System.getProperty("vb.llm.model")?.takeIf { it.isNotEmpty() && File(it).isFile }?.let { File(it) }
    private val cases = listOf(
        Triple("hello ", "wrold", "world"), Triple("we met at the ", "staton", "station"), Triple("she was very ", "hapy", "happy"),
        Triple("he went to the ", "markit", "market"), Triple("can you send me the ", "adress", "address"), Triple("that is a ", "wierd", "weird"),
        Triple("i will see you ", "tommorow", "tomorrow"), Triple("we had some ", "cofee", "coffee"), Triple("i think ", "thier", "their"),
        Triple("the ", "goverment", "government"), Triple("i did not go ", "becuase", "because"), Triple("my best ", "freind", "friend"),
    )

    @Test fun scoresOfTheSyntheticCorrections() {
        assumeTrue("needs -Pvb.llm.model", m1 != null)
        val mf = m1!!
        val dir = Files.createTempDirectory("vbdec").toFile()
        val store = ModelStore(File(dir, "llm"))
        val r = store.stage({ FileInputStream(mf) }, m1.name, m1.length())
        val staged = when (r) { is ImportResult.Verified -> r.staged; is ImportResult.Unknown -> r.staged; else -> error("import: ${r::class.simpleName}") }
        val a = store.install(staged)!!
        val e = LlmEngine(NativeBackend(), "", LlmEngine.Settings(threads = 2))
        try {
            e.setModel(a.file.path, a.verified, a.identity, a.profile.priming)
            println("DECISIONS model ${mf.name} known=${a.profile.known} weights ${a.profile.ngramWeight}/${a.profile.modelWeight}")
            var corrected = 0
            for ((ctx, typed, want) in cases) {
                val latch = CountDownLatch(1); val out = AtomicReference<LlmOutcome<ScoreResult>>()
                e.score(ScoreRequest(ctx, listOf(typed, want))) { out.set(it); latch.countDown() }
                assertTrue(latch.await(300, TimeUnit.SECONDS), "no answer")
                val done = out.get(); assertIs<LlmOutcome.Done<ScoreResult>>(done, "outcome $done")
                val w = done.value.score.words
                val d = w[1].logProb - w[0].logProb
                if (d > 0) corrected++
                println("DECISIONS %-20s %-10s -> %-10s typed %.2f intended %.2f delta %+.2f weighted %+.2f %s".format("'$ctx'", typed, want, w[0].logProb, w[1].logProb, d, d * a.profile.modelWeight, if (d > 0) "CORRECT" else "KEEP"))
            }
            println("DECISIONS model-only: intended word preferred in $corrected of ${cases.size}")
        } finally { e.shutdown(); dir.deleteRecursively() }
    }
}
