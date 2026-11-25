// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import dev.vibeboard.collect.PrevLog
import dev.vibeboard.collect.Timing
import dev.vibeboard.collect.VbCollect
import dev.vibeboard.engine.decode.PrevWordRule
import dev.vibeboard.glue.LlmGlue
import dev.vibeboard.glue.TextSource
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * The right-context check of the previous word, in shadow (nothing the user sees changes; docs/engine-decoder.md, section "Right-context check of the previous word").
 * Once word N+1 is committed, the model compares the committed word N with a few alternatives ([PrevWordRule.alternatives]: the decoder's candidates for N,
 * the other side of a learned-correction pair, real-word neighbours from the lexicon) given the text before N and the word N+1, and the rule
 * ([PrevWordRule.decide]) says whether a revision would be proposed. The numbers go to N's word event ([PrevLog], decoder element `prev_check`); the
 * collector fills in what the user finally kept for N when the event closes (two committed words later), which is the label.
 *
 * Cost and priority: one request per checked word, straight to the model engine at its lowest priority ([dev.vibeboard.llm.LlmEngine.scoreLow]): it runs
 * only when nothing else waits, never loads the model, and any other request cancels it. Not asked when the cascade has a request for a word waiting or
 * running (status [BUSY]), when the model is not ready and warm for the field ([LlmGlue.cascadeReady]: nothing is recorded then), or outside collected fields.
 * Timing stages: prev_check_call (n = strings), prev_check_model (ms = the model's time, n = strings), prev_check_dropped (cancelled or failed), prev_check_late
 * (answered after N's event closed), prev_check_busy, prev_check_stale, prev_check_none (no alternatives).
 */
object PrevCheck {
    // PrevLog.status
    const val CHECKED = 1
    const val NO_ANSWER = 2
    const val STALE = 3
    const val NO_ALTS = 4
    const val BUSY = 5

    /** the last committed word that can be checked once the next one is committed: its tuning event and the text committed */
    private class Last(val eventId: Long, val committed: String)
    @Volatile private var last: Last? = null
    /** a field change, a moved cursor or incognito starts a new generation: answers of an older one are not attached */
    private val generation = AtomicLong()

    /** the margin of the rule (tests change it) */
    @Volatile @JvmField var margin = PrevWordRule.DEFAULT_MARGIN
    /**
     * The switch of the whole check (nothing is asked, nothing recorded, no `prev_check` element when it is off). OFF by default: the user decided the check is not
     * useful to them; the code stays, behind this switch (tests of the check turn it on).
     */
    @Volatile @JvmField var enabled = DEFAULT_ENABLED
    const val DEFAULT_ENABLED = false

    /** a field change, a cursor move, incognito: the words before are no longer the context of the next one */
    @JvmStatic fun reset() { last = null; generation.incrementAndGet() }

    private fun round(x: Double?): Float? = if (x == null || !x.isFinite()) null else (x * 4).roundToInt() / 4f

    /**
     * Main thread, from InputLogic right after the collector saw the commit of [chosen] ([VbCollect.lastCommitEventId]: its tuning event, 0 none).
     * [source] reads the text before the cursor (the connection's cache). Checks the word committed before it, if that one is the word right before.
     */
    @JvmStatic fun afterCommit(chosen: String, source: TextSource) {
        try { afterCommitImpl(chosen, source) } catch (_: Throwable) {}
    }

    private fun afterCommitImpl(chosen: String, source: TextSource) {
        if (dev.vibeboard.collect.Quiet.on) return   // measuring only
        val eventId = VbCollect.lastCommitEventId()
        val p = last
        last = if (eventId != 0L && PrevWordRule.eligible(chosen)) Last(eventId, chosen) else null
        if (!enabled || p == null || eventId == 0L || chosen.isEmpty() || chosen.any { it.isWhitespace() } || !VbCollect.collecting()) return
        if (!LlmGlue.cascadeReady()) return
        val tl = VbCollect.tuning() ?: return
        val input = tl.prevInput(p.eventId) ?: return
        if (input.committed != p.committed) return
        if (LlmGlue.cascadeBusy()) { tl.setPrev(p.eventId, PrevLog(BUSY, version = PrevWordRule.VERSION)); Timing.record("prev_check_busy", 0f, 1); return }
        // the text must end with exactly "N N+1": otherwise the word was edited, the cursor moved or another separator came between them
        val context = LlmGlue.prevContext(p.committed + " " + chosen, source)
        if (context == null) { tl.setPrev(p.eventId, PrevLog(STALE, version = PrevWordRule.VERSION)); Timing.record("prev_check_stale", 0f, 1); return }
        val g = generation.get()
        val log = PrevLog(NO_ANSWER, version = PrevWordRule.VERSION)
        if (!tl.setPrev(p.eventId, log)) return
        val id = p.eventId; val committed = p.committed
        DecoderShadow.executor.execute {
            try {
                if (generation.get() != g) return@execute
                val learned = try { dev.vibeboard.typing.LearnedCorrections.otherSides(committed) } catch (_: Throwable) { emptyList() }
                val alts = PrevWordRule.alternatives(committed, input.cands, input.committedTouch, learned, DecoderShadow.lexiconNow())
                if (alts.isEmpty()) { tl.updatePrev(id) { it.status = NO_ALTS }; Timing.record("prev_check_none", 0f, 1); return@execute }
                val strings = PrevWordRule.strings(committed, alts, chosen)
                tl.updatePrev(id) { it.alts = alts.size; it.altStrings = alts.map { a -> a.text } }
                Timing.record("prev_check_call", 0f, strings.size)
                LlmGlue.submitPrev(context, strings) { scores, ms ->
                    if (scores == null) { Timing.record("prev_check_dropped", ms.toFloat(), 1); return@submitPrev }
                    Timing.record("prev_check_model", ms.toFloat(), strings.size)
                    if (generation.get() != g) return@submitPrev
                    val d = PrevWordRule.decide(alts, scores, margin, weight = dev.vibeboard.llm.MixWeights.model())
                    val ok = tl.updatePrev(id) { pl ->
                        pl.status = CHECKED
                        if (d != null) {
                            pl.leadLeft = round(d.leadLeft); pl.leadRight = round(d.leadRight); pl.touchLead = round(d.touchLead); pl.score = round(d.score)
                            pl.source = alts[d.best].source; pl.would = if (d.propose) 1 else 0; pl.best = alts[d.best].text
                        }
                    }
                    if (!ok) Timing.record("prev_check_late", 0f, 1)
                }
            } catch (_: Throwable) {}
        }
    }
}
