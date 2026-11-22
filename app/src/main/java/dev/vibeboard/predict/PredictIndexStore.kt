// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import dev.vibeboard.collect.Timing
import dev.vibeboard.engine.decode.AssetLm
import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.predict.AssetFollowers
import dev.vibeboard.engine.predict.PredictConfig
import dev.vibeboard.engine.predict.PredictIndex
import dev.vibeboard.engine.predict.Predictor
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.shadow.DecoderShadow
import dev.vibeboard.shadow.UserDict
import dev.vibeboard.typing.LearnedCapitals
import dev.vibeboard.typing.VbTyping
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * The first-token index of the keyboard's lexicon (the phone lexicon the decoder uses plus the user's own words): token -> the most frequent words whose
 * tokenisation starts with it. Built off the main thread from what [DecoderShadow] already holds in memory (its lexicon, the bundled n-gram and its trie of
 * the user's words): it never reads or writes the keyboard's dictionary files. The tokens come from the model (a context-free call of its tokenizer, in chunks
 * on its worker so that predictions are not held up), so an index needs a loaded model; until it is built [predictor] returns null and the strip stays as
 * HeliBoard made it. One index per (what precedes the word, capitalised or not); they are built when first needed. A new lexicon invalidates them all.
 */
object PredictIndexStore {
    private const val CHUNK = 8000
    private val builder = Executors.newSingleThreadExecutor { r -> Thread(r, "vb-predict-index").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

    private class State(val lexicon: Any, val asset: Any?, val lm: LanguageModel?, val followers: AssetFollowers?) {
        val ready = ConcurrentHashMap<String, Predictor>()
        val building = ConcurrentHashMap.newKeySet<String>()
    }
    @Volatile private var state: State? = null
    private val creating = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile var builds = 0; private set

    /** the form a lower-case word is shown in: the keyboard's rules (automatic I, learned capitals), capitalised at a sentence start */
    fun display(word: String, capitalize: Boolean): String {
        val vb = helium314.keyboard.latin.settings.Settings.getValues()?.mVbTyping
        if (vb?.autoIActive != false) VbTyping.automaticIForm(word)?.let { return it }
        if (vb?.learnedCapitals != false) LearnedCapitals.formFor(word)?.let { return it }
        return if (capitalize) word.replaceFirstChar { it.uppercaseChar() } else word
    }

    /** The pipeline for words that follow [lead], or null while its index is not built (a build is started on the builder thread). Any thread; never blocks, never builds anything itself. */
    fun predictor(engine: LlmEngine, lead: String, capitalize: Boolean, user: UserDict?): Predictor? {
        val parts = DecoderShadow.lexiconParts() ?: return null
        val s = state
        if (s == null || s.lexicon !== parts.lexicon || s.asset !== parts.asset) {
            // the n-gram's language model and followers are made on the builder thread too (tens of milliseconds)
            if (creating.compareAndSet(false, true)) builder.execute {
                try {
                    state = State(parts.lexicon, parts.asset, parts.asset?.let { AssetLm(it, parts.lexicon, parts.chars) }, parts.asset?.let { AssetFollowers(it) })
                } catch (_: Throwable) {
                } finally { creating.set(false) }
            }
            return null
        }
        val key = "$lead|$capitalize"
        s.ready[key]?.let { return it }
        if (s.building.add(key)) builder.execute { try { start(engine, s, key, lead, capitalize, parts, user) } catch (_: Throwable) { s.building.remove(key) } }
        return null
    }

    private fun start(engine: LlmEngine, s: State, key: String, lead: String, capitalize: Boolean, parts: DecoderShadow.LexiconParts, user: UserDict?) {
        val t0 = System.nanoTime()
        val extras = try { user?.let { DecoderShadow.userWords(parts.lexicon, it) } } catch (_: Throwable) { null }
        val lex = parts.lexicon
        val shown = ArrayList<String>(lex.size + (extras?.size ?: 0))
        for (w in lex.words) shown.add(display(w, capitalize))
        if (extras != null) for (w in extras.words) shown.add(display(w, capitalize))
        val first = IntArray(shown.size)
        fun step(from: Int) {
            if (from >= shown.size) {
                builder.execute {
                    try {
                        val index = PredictIndex(lex, first.copyOfRange(0, lex.size), extras?.words ?: emptyArray(),
                            extras?.let { e -> DoubleArray(e.size) { e.lp[it] } } ?: DoubleArray(0), extras?.let { first.copyOfRange(lex.size, first.size) } ?: IntArray(0))
                        s.ready[key] = Predictor(index, s.lm, s.followers, PredictConfig(), { dev.vibeboard.personal.VbPersonal.modelForUse() }) { w -> display(w, capitalize) }
                        builds++
                        Timing.record("predict_index_build", (System.nanoTime() - t0) / 1e6f, shown.size)
                    } catch (_: Throwable) {
                        s.building.remove(key)
                    }
                }
                return
            }
            val to = minOf(shown.size, from + CHUNK)
            engine.exclusive({ b -> b.firstTokens(shown.subList(from, to), lead) }) { res ->
                if (res == null || res.size != to - from) { s.building.remove(key); return@exclusive }   // the model is gone: a later request starts again
                System.arraycopy(res, 0, first, from, res.size)
                step(to)
            }
        }
        step(0)
    }

    fun reset() { state = null; builds = 0 }
}
