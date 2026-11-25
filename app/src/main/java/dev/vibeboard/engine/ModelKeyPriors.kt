// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.KeyPrior
import dev.vibeboard.engine.decode.ModelKeyPrior
import dev.vibeboard.engine.decode.ModelLetterTable
import dev.vibeboard.engine.decode.ModelMixParams
import dev.vibeboard.engine.decode.PunctuationPrior
import dev.vibeboard.llm.LlmEngine
import dev.vibeboard.llm.TokenScore
import java.util.concurrent.atomic.AtomicReference

/**
 * Model-mixed key targets (docs/engine-decoder.md, "Model-mixed key targets"): the model's next-token distribution at a word boundary, kept as a letter
 * table ([ModelLetterTable]) for the word that follows, and mixed into the n-gram's key prior at every state of that word ([mixedFor], a table lookup on
 * the key prior's own thread).
 *
 * Source: the next-word prediction's decode after a space ([LlmEngine.predict], asked by dev.vibeboard.predict.VbPredict) already evaluates the text
 * before the next word; [requested] (main thread, when that request is made) asks it to read its distribution further ([TOKENS] word-start tokens, one
 * partial sort, no extra decode) and hand it to [boundary] (model worker), which builds the table for the word slot ([KeyPriors.slot]) of the request.
 * No prediction for a word (model predictions off or paused, the model not loaded, a field start without text, the request replaced or cancelled, an
 * answer for a slot that has moved on): no table for that word, the n-gram's prior stands. A table that arrives while the word is being typed serves
 * from the next state on ([KeyPriors.modelArrived] recomputes the current one). Nothing waits for the model.
 *
 * Switch [PREF] (off by default): the mixed prior decides the keys; off, it is only computed for the key-target shadow and view.
 */
object ModelKeyPriors {
    const val PREF = "vb_key_priors_model"
    const val DEFAULT = false
    /** the boundary's best word-start tokens kept in the table */
    const val TOKENS = 1024
    /** the mix (generic values chosen on public text, docs section "Model-mixed key targets") */
    val MIX = ModelMixParams(ngram = 0.25, model = 0.75, floor = 0.05)

    /** the switch; read from the preferences at the start of a field */
    @Volatile @JvmField var live = DEFAULT

    private class Ask(val text: String, val slot: Long)
    private class Held(val slot: Long, val table: ModelLetterTable)
    private val asked = AtomicReference<Ask?>()
    @Volatile private var held: Held? = null
    private val scratch = ThreadLocal.withInitial { DoubleArray(ModelLetterTable.ALNUM) }

    /** whether a model is loaded (the key-target shadow counts only then); replaced by tests */
    @Volatile var modelLoaded: () -> Boolean = { dev.vibeboard.glue.LlmGlue.modelLoaded() }

    /** whether the boundary decode should keep its distribution: key priors are computed (the setting or the key-target view) in a collected field */
    @JvmStatic fun wanted(): Boolean = KeyPriors.computeWanted()

    /** whether the key-target shadow compares the model-mixed rule: key targets in play, data collected, a model loaded */
    @JvmStatic fun shadowWanted(): Boolean = KeyPriors.wanted() && VbCollect.collecting() && (try { modelLoaded() } catch (_: Throwable) { false })

    private class Marks(val slot: Long, val masses: DoubleArray)
    @Volatile private var marks: Marks? = null
    /** tokens of the whole distribution read for the comma and period masses (punctuation is never a word-start token) */
    const val MARK_TOKENS = 64

    private val tap = object : LlmEngine.BoundaryTap {
        override fun boundary(textBeforeCursor: String, tokens: List<TokenScore>, pieces: List<String>) = this@ModelKeyPriors.boundary(textBeforeCursor, tokens, pieces)
        override fun marks(textBeforeCursor: String, tokens: List<TokenScore>, pieces: List<String>) = this@ModelKeyPriors.marks(textBeforeCursor, tokens, pieces)
    }

    /**
     * Model worker, just before [boundary]: the best [MARK_TOKENS] tokens of the whole distribution at the boundary with their texts; the mass of those
     * that begin with a comma or a period is the prior of those keys at the start of the word slot ([punctFor], [PunctuationPrior]).
     */
    fun marks(text: String, tokens: List<TokenScore>, pieces: List<String>) {
        val a = asked.get() ?: return
        if (a.text != text || a.slot != KeyPriors.slot()) return
        marks = Marks(a.slot, PunctuationPrior.masses(pieces, DoubleArray(tokens.size) { tokens[it].logProb.toDouble() }))
    }

    /** (comma, period) masses of the model at the start of word slot [slot], null if none were read for it (any thread) */
    fun punctFor(slot: Long): DoubleArray? = marks?.takeIf { it.slot == slot }?.masses

    /** Main thread: a next-word prediction is about to ask [engine] about [text] (the text before the next word). */
    @JvmStatic fun requested(engine: LlmEngine, text: String): Boolean {
        if (!wanted()) { engine.boundaryTap = null; asked.set(null); return false }
        asked.set(Ask(text, KeyPriors.slot()))
        engine.boundaryTokens = TOKENS
        engine.boundaryMarks = MARK_TOKENS
        engine.boundaryTap = tap
        return true
    }

    /** Model worker: the prediction's decode of [text] gave [tokens] (best first) with their texts [pieces]. */
    fun boundary(text: String, tokens: List<TokenScore>, pieces: List<String>) {
        val a = asked.get() ?: return
        if (a.text != text || a.slot != KeyPriors.slot()) { Timing.record("key_model_stale", 0f, 1); return }
        val t0 = System.nanoTime()
        val cpu0 = dev.vibeboard.collect.Cpu.begin()
        val table = ModelLetterTable.build(pieces, DoubleArray(tokens.size) { tokens[it].logProb.toDouble() }, TOKENS)
        dev.vibeboard.collect.Cpu.end(dev.vibeboard.collect.Cpu.Stage.KEY_MODEL, cpu0)
        held = Held(a.slot, table)
        Timing.record("key_model_build", (System.nanoTime() - t0) / 1e6f, table.tokens)
        // from the start of the word slot (the space or pick that began it) to the table: whether it can be there before the first tap of the word
        if (KeyPriors.slotStartNs != 0L) Timing.recordHist("key_model_after_slot", (System.nanoTime() - KeyPriors.slotStartNs) / 1e6f, 1)
        KeyPriors.modelArrived(a.slot)
    }

    /** a table for [text] was already asked for in the word slot now (a request for it is under way or its answer is held): asking again would only repeat it (main thread) */
    fun alreadyAsked(text: String): Boolean = asked.get()?.let { it.text == text && it.slot == KeyPriors.slot() } == true

    /** The table of word slot [slot], null if none arrived for it (any thread). */
    fun tableFor(slot: Long): ModelLetterTable? = held?.takeIf { it.slot == slot }?.table

    /**
     * The model-mixed prior for the composing word [typed] of word slot [slot] whose n-gram prior is [ngram]; null without a table of that slot. [record]:
     * time it (`key_prior_model`, n = letters typed). Any thread.
     */
    fun mixedFor(slot: Long, typed: String, ngram: KeyPrior, record: Boolean): KeyPrior? {
        val t = tableFor(slot) ?: return null
        val t0 = System.nanoTime()
        val out = ModelKeyPrior.mix(ngram, t, typed.lowercase(), MIX, scratch.get())
        if (record) Timing.record("key_prior_model", (System.nanoTime() - t0) / 1e6f, typed.length)
        return out
    }

    /** "Erase collected data", tests: nothing kept */
    @JvmStatic fun forget() { held = null; marks = null; asked.set(null) }

    /** tests */
    fun resetForTest() { forget(); live = DEFAULT; modelLoaded = { dev.vibeboard.glue.LlmGlue.modelLoaded() } }
    fun putForTest(slot: Long, table: ModelLetterTable) { held = Held(slot, table) }
}
