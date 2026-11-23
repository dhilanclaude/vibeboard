// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File
import org.junit.Assume.assumeTrue
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * The evaluation tools' model adapters receive real scores from the host library. Runs only with -Pvb.llm.lib=<libvb_llm.so> and
 * -Pvb.llm.model=<gguf> (a library built from the current llm/ sources): an evaluation "with the model" must never silently run without it.
 */
class ModelScoresHostTest {
    private val lib = System.getProperty("vb.llm.lib")?.takeIf { File(it).isFile }
    private val model = System.getProperty("vb.llm.model")?.takeIf { File(it).isFile }

    @Test fun realLmAndTextScorerReturnModelScores() {
        assumeTrue("no host library/model configured", lib != null && model != null)
        val cands = listOf("the", "there", "station", "zzqxv")
        val real = RealLm(lib!!, model!!, 2)
        try {
            val s = real.score(listOf("We", "met", "at", "the"), cands)
            assertTrue(s.size == cands.size && s.any { it != RealLm.UNSCORABLE }, "RealLm got no model scores: ${s.toList()}")
            assertTrue(s[2] > s[3], "a real word should beat a nonsense string: ${s.toList()}")
            val t = LmExpMain.TextScorer(lib, model, 2)   // second use of the loaded library in this process
            val r = t.score("We met at the ", cands)
            assertTrue(r.any { it.lp != LmExpMain.UNSCORABLE && it.ntok > 0 }, "TextScorer got no model scores")
        } finally {
            real.close()
        }
    }
}
