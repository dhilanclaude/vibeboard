// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import dev.vibeboard.collect.Timing
import dev.vibeboard.engine.decode.AssetLm
import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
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
 * tokenization starts with it. Built off the main thread from what [DecoderShadow] already holds in memory (its lexicon, the bundled n-gram and its trie of
 * the user's words): it never reads or writes the keyboard's dictionary files. The tokens come from the model (a context-free call of its tokenizer, in chunks
 * on its worker so that predictions are not held up), so an index needs a loaded model; until it is built [predictor] returns null and the strip stays as
 * HeliBoard made it. One index per (what precedes the word, capitalized or not); they are built when first needed. A new lexicon invalidates them all.
 */
object PredictIndexStore {
    /** words handed to the tokenizer in one model-worker task: as before dev85 (small background chunks starved behind a busy worker and the index never finished; see docs section 153) */
    private const val CHUNK = 8000
    private val builder = Executors.newSingleThreadExecutor { r -> Thread(r, "vb-predict-index").apply { isDaemon = true; priority = Thread.MIN_PRIORITY } }

    /** [personalLm]: a second n-gram model for the personal ranking's own worker (an [AssetLm] keeps scratch state: one instance per thread) */
    private class State(val lexicon: Any, val asset: Any?, val lm: LanguageModel?, val followers: AssetFollowers?, val personalLm: LanguageModel?) {
        /** the predictors (the first-token indexes) below belong to the model of this [LlmEngine.generation]; another model has other token ids */
        @Volatile var readyGen = Int.MIN_VALUE
        val ready = ConcurrentHashMap<String, Predictor>()
        val building = ConcurrentHashMap.newKeySet<String>()
        /** per index: the lexicon words' first tokens of its last build, taken over by the next one ([FirstTokenReuse]); dropped with the indexes when the model changes */
        val memo = ConcurrentHashMap<String, FirstTokenReuse.Memo>()
    }
    @Volatile private var state: State? = null
    private val creating = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile var builds = 0; private set

    /** the form a lower-case word is shown in: the keyboard's rules (automatic I, learned capitals), capitalized at a sentence start */
    fun display(word: String, capitalize: Boolean): String {
        val vb = helium314.keyboard.latin.settings.Settings.getValues()?.mVbTyping
        if (vb?.autoIActive != false) VbTyping.automaticIForm(word)?.let { return it }
        if (vb?.learnedCapitals != false) LearnedCapitals.formFor(word)?.let { return it }
        return if (capitalize) word.replaceFirstChar { it.uppercaseChar() } else word
    }

    /** The pipeline for words that follow [lead], or null while its index is not built (a build is started on the builder thread). Any thread; never blocks, never builds anything itself. */
    fun predictor(engine: LlmEngine, lead: String, capitalize: Boolean, user: UserDict?): Predictor? {
        val parts = DecoderShadow.lexiconParts() ?: return null
        val s = current(parts) ?: return null
        lastEngine = engine; lastUser = user
        val gen = engine.generation
        // another model than the one the indexes were built with (an import over it, its removal): its tokens are not this model's; start again
        if (s.readyGen != gen) synchronized(s) {
            if (s.readyGen != gen) { s.ready.clear(); s.memo.clear(); s.building.clear(); s.readyGen = gen; Timing.record("predict_index_reset", 0f, 1) }
        }
        val key = "$lead|$capitalize"
        s.ready[key]?.let { return it }
        if (s.building.add(key)) builder.execute { try { start(engine, s, key, lead, capitalize, parts, user, gen) } catch (_: Throwable) { if (engine.generation == gen) s.building.remove(key) } }
        return null
    }

    /** [gen]: the model's generation the index is built for; it is dropped (nothing stored, nothing touched) if the model changes meanwhile, as its tokens would be mixed from two vocabularies */
    private fun start(engine: LlmEngine, s: State, key: String, lead: String, capitalize: Boolean, parts: DecoderShadow.LexiconParts, user: UserDict?, gen: Int) {
        val t0 = System.nanoTime()
        val cpuA = dev.vibeboard.collect.Cpu.begin()   // battery account, stage index_build: this thread's CPU here, the model worker's in the tokenizing job, the builder's in the finishing job
        val extras = try { user?.let { DecoderShadow.userWords(parts.lexicon, it, personal = true) } } catch (_: Throwable) { null }   // the index serves normal fields only
        val lex = parts.lexicon
        val shown = ArrayList<String>(lex.size + (extras?.size ?: 0))
        for (w in lex.words) shown.add(display(w, capitalize))
        if (extras != null) for (w in extras.words) shown.add(display(w, capitalize))
        val first = IntArray(shown.size)
        // a rebuild asks the tokenizer only for what changed since the last build of this index (the user's words, a changed shown form), not for the whole lexicon again
        val need = FirstTokenReuse.plan(lex.words, lex.size, shown, capitalize, s.memo[key], gen, first)
        dev.vibeboard.collect.Cpu.end(dev.vibeboard.collect.Cpu.Stage.INDEX_BUILD, cpuA)
        fun step(from: Int) {
            if (from >= need.size) {
                builder.execute {
                    val cpuB = dev.vibeboard.collect.Cpu.begin()
                    try {
                        if (engine.generation != gen) return@execute
                        s.memo[key] = FirstTokenReuse.memoOf(lex.words, lex.size, shown, capitalize, gen, first)
                        val index = PredictIndex(lex, first.copyOfRange(0, lex.size), extras?.words ?: emptyArray(),
                            extras?.let { e -> DoubleArray(e.size) { e.lp[it] } } ?: DoubleArray(0), extras?.let { first.copyOfRange(lex.size, first.size) } ?: IntArray(0))
                        s.ready[key] = Predictor(index, s.lm, s.followers, PredictConfig(), { dev.vibeboard.personal.VbPersonal.modelForUse() },
                            { VbPredict.personalParams(withModel = true) },
                            personalState = { dev.vibeboard.personal.VbPersonal.state(helium314.keyboard.latin.settings.Settings.getValues()) }) { w -> display(w, capitalize) }
                        s.building.remove(key)   // (a rebuild: the next idle rebuild may start again)
                        builds++
                        Timing.record("predict_index_build", (System.nanoTime() - t0) / 1e6f, shown.size)
                    } catch (_: Throwable) {
                        if (engine.generation == gen) s.building.remove(key)
                    } finally { dev.vibeboard.collect.Cpu.end(dev.vibeboard.collect.Cpu.Stage.INDEX_BUILD, cpuB) }
                }
                return
            }
            val to = minOf(need.size, from + CHUNK)
            val words = ArrayList<String>(to - from)
            for (j in from until to) words.add(shown[need[j]])
            engine.exclusive({ b -> val cpuT = dev.vibeboard.collect.Cpu.begin(); try { b.firstTokens(words, lead) } finally { dev.vibeboard.collect.Cpu.end(dev.vibeboard.collect.Cpu.Stage.INDEX_BUILD, cpuT) } }) { res ->
                if (engine.generation != gen) return@exclusive   // another model now: these tokens (or none) are not its own; the new generation's build is its own
                if (res == null || res.size != to - from) { s.building.remove(key); return@exclusive }   // the model is gone: a later request starts again
                for (j in res.indices) first[need[from + j]] = res[j]
                step(to)
            }
        }
        step(0)
    }

    /** The state of the current lexicon and n-gram, or null while it is being made (started here: the n-gram's language model and followers take tens of milliseconds, on the builder thread). */
    private fun current(parts: DecoderShadow.LexiconParts): State? {
        val s = state
        if (s == null || s.lexicon !== parts.lexicon || s.asset !== parts.asset) {
            if (creating.compareAndSet(false, true)) builder.execute {
                try {
                    state = State(parts.lexicon, parts.asset, parts.asset?.let { AssetLm(it, parts.lexicon, parts.chars) }, parts.asset?.let { AssetFollowers(it) },
                        parts.asset?.let { AssetLm(it, parts.lexicon, parts.chars) })
                } catch (_: Throwable) {
                } finally { creating.set(false) }
            }
            return null
        }
        return s
    }

    /** The bundled n-gram over the keyboard's lexicon, for the personal predictions without the model. */
    class Tables(val lexicon: Lexicon, val lm: LanguageModel, val followers: AssetFollowers?)

    /** [Tables] of the current lexicon (its language model only for the personal worker), or null without an n-gram (a language other than English) or while they are being made (no model needed). Any thread; never blocks. */
    fun tables(): Tables? {
        val parts = DecoderShadow.lexiconParts() ?: return null
        val s = current(parts) ?: return null
        return Tables(parts.lexicon, s.personalLm ?: return null, s.followers)
    }

    /** A word became known to the personal store: the indexes are rebuilt at the next idle moment ([idleRebuild]), not before. Any thread. */
    @JvmStatic fun markStale() { stale = true }

    /**
     * An idle moment (DecoderShadow has just rebuilt its trie of user words, which happens only with no key pressed for a while): stale indexes are rebuilt in the
     * background, at most every [REBUILD_MS]; the old ones serve until the new ones are ready.
     */
    @JvmStatic fun idleRebuild(now: Long) {
        if (!stale) return
        val s = state ?: return
        val engine = lastEngine ?: return
        if (lastRebuildMs != 0L && now - lastRebuildMs < REBUILD_MS) return
        val parts = DecoderShadow.lexiconParts() ?: return
        if (s.lexicon !== parts.lexicon) return
        val gen = engine.generation
        if (s.readyGen != gen) return   // the next prediction request starts the indexes of the new model
        stale = false; lastRebuildMs = now
        for (key in s.ready.keys.toList()) if (s.building.add(key)) {
            val lead = key.substringBeforeLast('|'); val cap = key.substringAfterLast('|').toBoolean()
            builder.execute { try { start(engine, s, key, lead, cap, parts, lastUser, gen) } catch (_: Throwable) { if (engine.generation == gen) s.building.remove(key) } }
        }
    }

    @Volatile private var stale = false
    @Volatile private var lastRebuildMs = 0L
    @Volatile private var lastEngine: LlmEngine? = null
    @Volatile private var lastUser: UserDict? = null
    const val REBUILD_MS = 5 * 60 * 1000L

    fun reset() { state = null; builds = 0; stale = false; lastRebuildMs = 0L; lastEngine = null; lastUser = null }
}
