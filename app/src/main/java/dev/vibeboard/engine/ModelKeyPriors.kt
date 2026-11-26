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
 * No prediction for a word (model predictions off or paused, the model not loaded, a field start without text, the request replaced or canceled, an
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
    /**
     * The requests of the current word slot that may still be answered: the table's own request (at the commit), the strip's next-word prediction (100 ms later, its text can
     * differ: a mark's automatic space, the previous message) and a resume. An answer to ANY of them serves the slot (the distribution after the same words is the same); a single
     * remembered request made the first of two answers stale (docs section 76). Guarded by itself; holds the requests of one slot only.
     */
    private val askList = ArrayList<Ask>(4)
    private fun addAsk(a: Ask) = synchronized(askList) { askList.removeAll { !SHARE_ASKS || it.slot != a.slot || it.text == a.text }; askList.add(a); while (askList.size > MAX_ASKS) askList.removeAt(0) }
    private fun askFor(text: String): Ask? = synchronized(askList) { askList.lastOrNull { it.text == text } }
    private fun clearAsks() = synchronized(askList) { askList.clear() }
    private const val MAX_ASKS = 4
    /** false: only the latest request is remembered (the behavior before docs section 76; the baseline build of the measurements) */
    const val SHARE_ASKS = true
    @Volatile private var held: Held? = null

    /** what happened to the table of one word slot (the test hook and the timing; memory only) */
    private class Ledger(val slot: Long) {
        @Volatile var firstAskNs = 0L; @Volatile var asks = 0; @Volatile var arrivedNs = 0L
        @Volatile var stale = 0; @Volatile var dropped = 0; @Volatile var kind = ""
    }
    @Volatile private var ledger: Ledger? = null
    private fun ledgerFor(slot: Long): Ledger { val l = ledger; if (l != null && l.slot == slot) return l; return Ledger(slot).also { ledger = it } }

    /** the engine job of a table request of word slot [slot] ended without an answer ([ok] false: superseded, failed, refused); the answer itself arrives through [boundary] */
    fun answered(slot: Long, ok: Boolean) { if (!ok) ledger?.takeIf { it.slot == slot }?.let { it.dropped++ } }

    /**
     * The table's state at a touch of word slot [slot] for the test hook: ` tbl=have|pending|stale|dropped|never|off tblage=MS asks=N kind=K`. have: the table is there (age: from the
     * first request of the slot to its arrival); pending: asked, not answered (age since the request); stale: an answer was thrown away; dropped: the job ended without one; never:
     * nothing was asked in this slot; off: no model or key priors off. [slotAgeMs]: since the slot began.
     */
    fun hookState(slot: Long, slotAgeMs: Long, now: Long = System.nanoTime()): String {
        val on = try { wanted() && modelLoaded() } catch (_: Throwable) { false }
        if (!on) return " tbl=off tblage=-1 asks=0 kind=- slotage=$slotAgeMs"
        val l = ledger?.takeIf { it.slot == slot }
        val have = held?.slot == slot
        val age = when {
            l == null || l.firstAskNs == 0L -> -1L
            have && l.arrivedNs != 0L -> (l.arrivedNs - l.firstAskNs) / 1_000_000L
            else -> (now - l.firstAskNs) / 1_000_000L
        }
        val st = when {
            have -> "have"
            l == null || l.asks == 0 -> "never"
            l.dropped > 0 -> "dropped"
            l.stale > 0 -> "stale"
            else -> "pending"
        }
        return " tbl=$st tblage=$age asks=${l?.asks ?: 0} kind=${l?.kind?.ifEmpty { "-" } ?: "-"} slotage=$slotAgeMs"
    }
    private val scratch = ThreadLocal.withInitial { DoubleArray(ModelLetterTable.ALNUM) }

    /** whether a model is loaded (the key-target shadow counts only then); replaced by tests */
    @Volatile var modelLoaded: () -> Boolean = { dev.vibeboard.glue.LlmGlue.modelLoaded() }

    /** whether the boundary decode should keep its distribution: key priors are computed (the setting or the key-target view) in a collected field */
    @JvmStatic fun wanted(): Boolean = KeyPriors.computeWanted() || (dev.vibeboard.typing.VbComplete.on && VbCollect.machinery())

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
        val a = askFor(text) ?: return
        if (a.slot != KeyPriors.slot()) return
        marks =Marks(a.slot, PunctuationPrior.masses(pieces, DoubleArray(tokens.size) { tokens[it].logProb.toDouble() }))
    }

    /** (comma, period) masses of the model at the start of word slot [slot], null if none were read for it (any thread) */
    fun punctFor(slot: Long): DoubleArray? = marks?.takeIf { it.slot == slot }?.masses

    /** Main thread: a next-word prediction is about to ask [engine] about [text] (the text before the next word). */
    @JvmStatic @JvmOverloads fun requested(engine: LlmEngine, text: String, kind: String = "strip"): Boolean {
        if (!wanted()) { engine.boundaryTap = null; clearAsks(); return false }
        // completions without key priors: nothing else starts a word slot, so each new text of a prediction does (the table of the slot before is never read for this word)
        if (!KeyPriors.computeWanted() && !alreadyAsked(text)) KeyPriors.slotForCompletions()
        val slot = KeyPriors.slot()
        addAsk(Ask(text, slot))
        ledgerFor(slot).also { if (it.firstAskNs == 0L) { it.firstAskNs = System.nanoTime(); it.kind = kind }; it.asks++ }
        engine.boundaryTokens = TOKENS
        engine.boundaryMarks = MARK_TOKENS
        engine.boundaryTap = tap
        return true
    }

    /** Model worker: the prediction's decode of [text] gave [tokens] (best first) with their texts [pieces]. */
    fun boundary(text: String, tokens: List<TokenScore>, pieces: List<String>) {
        val a = askFor(text)
        if (a == null || a.slot != KeyPriors.slot()) {
            Timing.record("key_model_stale", 0f, 1)
            ledger?.takeIf { it.slot == KeyPriors.slot() }?.let { it.stale++ }   // an answer for this slot was thrown away (its request had been replaced)
            return
        }
        val t0 = System.nanoTime()
        val cpu0 = dev.vibeboard.collect.Cpu.begin()
        val table = ModelLetterTable.build(pieces, DoubleArray(tokens.size) { tokens[it].logProb.toDouble() }, TOKENS)
        dev.vibeboard.collect.Cpu.end(dev.vibeboard.collect.Cpu.Stage.KEY_MODEL, cpu0)
        held = Held(a.slot, table)
        ledger?.takeIf { it.slot == a.slot }?.let { if (it.arrivedNs == 0L) it.arrivedNs = System.nanoTime() }
        Timing.record("key_model_build", (System.nanoTime() - t0) / 1e6f, table.tokens)
        // from the start of the word slot (the space or pick that began it) to the table: whether it can be there before the first tap of the word
        if (KeyPriors.slotStartNs != 0L) Timing.recordHist("key_model_after_slot", (System.nanoTime() - KeyPriors.slotStartNs) / 1e6f, 1)
        KeyPriors.modelArrived(a.slot)
    }

    /** a table for [text] was already asked for in the word slot now, up to trailing spaces (a mark and the space after it read the same words): a request for it is under way or its answer is held; asking again would only repeat it (main thread) */
    fun alreadyAsked(text: String): Boolean { val s = KeyPriors.slot(); val t = text.trimEnd(); return synchronized(askList) { askList.any { it.slot == s && it.text.trimEnd() == t } } }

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
    @JvmStatic fun forget() { held = null; marks = null; clearAsks(); ledger = null }

    /** tests */
    fun resetForTest() { forget(); live = DEFAULT; modelLoaded = { dev.vibeboard.glue.LlmGlue.modelLoaded() } }
    fun putForTest(slot: Long, table: ModelLetterTable) { held = Held(slot, table) }
}
