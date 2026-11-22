// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import dev.vibeboard.llm.NativeLlm

/**
 * Adapter to the on-device model through :llm's host library (whole-word scores, see llm/src/main/cpp/vb_llm.h). One model per process.
 * Context = the committed words of the sentence, a trailing space; an empty context is the start of a text (the model's priming prefix).
 */
class RealLm(libPath: String, modelPath: String, threads: Int = 4, private val maxContextWords: Int = 24) : LanguageModel {
    override val name = "real"
    var scoreCalls = 0L; private set
    var scoredWords = 0L; private set
    var nanosInModel = 0L; private set

    init {
        System.load(libPath)
        check(NativeLlm.init("").isNotEmpty()) { "no usable CPU backend" }
        val err = NativeLlm.load(modelPath, 512, threads)
        check(err.isEmpty()) { "model load failed: $err" }
        NativeLlm.setStrategy(1)
    }

    private val cache = HashMap<String, Double>()

    override fun score(context: List<String>, candidates: List<String>): DoubleArray {
        val ctx = context.takeLast(maxContextWords)
        val text = if (ctx.isEmpty()) "" else ctx.joinToString(" ") + " "
        val out = DoubleArray(candidates.size)
        val missing = ArrayList<Int>()
        for (i in candidates.indices) {
            val c = cache[text + "\u0001" + candidates[i]]
            if (c != null) out[i] = c else missing += i
        }
        if (missing.isEmpty()) return out
        val t0 = System.nanoTime()
        val st = NativeLlm.setContext(text)
        for (i in missing) out[i] = UNSCORABLE
        if (st.isNotEmpty() && st[0].toInt() == 0) {
            var from = 0
            while (from < missing.size) {
                val idx = missing.subList(from, minOf(missing.size, from + 40))
                val chunk = idx.map { candidates[it] }
                val a = NativeLlm.scoreWords(chunk.toTypedArray())
                if (a.size == 10 + 3 * chunk.size && a[0].toInt() == 0) {
                    for (j in chunk.indices) { val v = a[11 + 3 * j]; out[idx[j]] = if (v.isFinite()) v else UNSCORABLE }
                }
                from += chunk.size
            }
            for (i in missing) cache[text + "\u0001" + candidates[i]] = out[i]
            if (cache.size > 3_000_000) cache.clear()
        }
        scoreCalls++; scoredWords += missing.size; nanosInModel += System.nanoTime() - t0
        return out
    }

    fun close() { NativeLlm.unload() }

    companion object { const val UNSCORABLE = -60.0 }
}
