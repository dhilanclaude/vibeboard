// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.inspect

import dev.vibeboard.engine.predict.Ranked
import dev.vibeboard.engine.predict.Source
import dev.vibeboard.engine.predict.TableRanked
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.suggestions.SuggestedWords

/**
 * The Suggestions page of the decision inspector: for the strip at the cursor, the pictures the strip showed since the last key (stage, milliseconds
 * after the key, the three words) and every candidate the stages ranked, with each source's own number, the combined score and rank, and why a
 * better-ranked word is not on the strip. Live data only: references to what the stages computed anyway, held for the current position and dropped
 * at the next key; nothing is stored or exported. With the inspector's setting off nothing is held (only the two counters below run). Main thread.
 *
 * Counters (numbers only, the open field's scorecard): `pred.strip_first` next-word strips drawn after a key, `pred.strip_replaced_500` of them
 * redrawn with other words within 500 ms of the key, `pred.strip_hist_out_500` redrawn so that a word of the user's history on the first picture
 * was gone.
 */
object SuggestInspector {
    /** one picture of the strip: [stage] what drew it, [ms] after the key, [words] by slot (left, middle, right; null empty) */
    class Picture(val stage: String, val ms: Long, val words: List<String?>)

    /** what a stage of this position did: its outcome, its time after its request and its whole ranking */
    class StageResult(val stage: String, val outcome: String, val ms: Float, val ranked: List<Ranked>?, val table: List<TableRanked>?, val arranged: List<String?>?)

    /** one line of the page: a candidate with its sources' numbers, the combined score of the deciding stage, its rank there and its slot or why not */
    class Row(val word: String, val sources: List<String>, val score: Double, val rank: Int, val slot: Int, val why: String?)

    /** set by the keyboard (the inspector's setting): hold the data of the current position */
    @Volatile @JvmField var enabled = false
    /** the counters' sink (VbCollect.countArm in the keyboard; tests replace it) */
    @JvmField var count: (String) -> Unit = { m -> try { dev.vibeboard.collect.VbCollect.countArm(m) } catch (_: Throwable) {} }
    @JvmField var clock: () -> Long = { android.os.SystemClock.uptimeMillis() }
    /** the open panel's refresh (null while closed) */
    @Volatile @JvmField var changed: Runnable? = null

    private var keyAt = 0L
    private var posKey = -1L
    private var first: List<String?>? = null
    private var firstHist = BooleanArray(3)
    private var last: List<String?>? = null
    private var replacedCounted = false
    private var histOutCounted = false
    private val pics = ArrayList<Picture>()
    private val stages = ArrayList<StageResult>()
    private var keyboard: SuggestedWords? = null

    /** a key went down (any key: a letter, a space, a pick): a new position starts with the next picture */
    @JvmStatic fun onKey() { keyAt = clock() }

    /**
     * The strip drew [words] (slots left, middle, right) for [stage]: "keyboard" (HeliBoard's own list [sw]), "model", "personal", "start", "typing",
     * "neutral", "paste chip". [prediction]: a next-word strip; [histSlots]: which slots hold a word of the user's history.
     */
    @JvmStatic fun picture(stage: String, words: List<String?>, prediction: Boolean, histSlots: BooleanArray?, sw: SuggestedWords?) {
        try {
            val now = clock()
            if (posKey != keyAt) {
                posKey = keyAt; first = null; last = null; replacedCounted = false; histOutCounted = false
                pics.clear(); stages.clear(); keyboard = null
            }
            val ms = now - keyAt
            if (prediction) {
                val f = first
                if (f == null) { first = words; firstHist = histSlots ?: BooleanArray(3); count("pred.strip_first") }
                else if (!sameWords(words, last) && ms <= REPLACED_MS) {
                    if (!replacedCounted) { replacedCounted = true; count("pred.strip_replaced_500") }
                    if (!histOutCounted && (0..2).any { i -> firstHist[i] && f[i] != null && words.none { it.equals(f[i], ignoreCase = true) } }) {
                        histOutCounted = true; count("pred.strip_hist_out_500")
                    }
                }
                last = words
            }
            if (!enabled) return
            if (pics.size < MAX_PICS) pics.add(Picture(stage, ms, words))
            if (stage == "keyboard" && sw != null) keyboard = sw
            changed?.run()
        } catch (_: Throwable) {
        }
    }

    /** a stage of the model's pipeline decided (see PredictSink.inspect) */
    @JvmStatic fun stage(r: StageResult) {
        if (!enabled) return
        if (stages.size < MAX_PICS) stages.add(r)
        changed?.run()
    }

    @JvmStatic fun pictures(): List<Picture> = ArrayList(pics)
    @JvmStatic fun stages(): List<StageResult> = ArrayList(stages)

    private fun sameWords(a: List<String?>, b: List<String?>?): Boolean = b != null && a.map { it?.lowercase() } == b.map { it?.lowercase() }

    private fun fmt(v: Double, d: Int = 2): String = if (v.isNaN()) "-" else if (v.isInfinite()) (if (v > 0) "inf" else "-inf") else java.lang.String.format(java.util.Locale.ROOT, "%.${d}f", v)
    private fun pct(p: Double): String = if (p >= 0.1) fmt(100 * p, 0) + " %" else if (p >= 0.001) fmt(100 * p, 1) + " %" else java.lang.String.format(java.util.Locale.ROOT, "%.1e", p)

    /** the name of a keyboard dictionary type for the page */
    private fun dictName(t: String): String = when (t) {
        Dictionary.TYPE_USER_HISTORY -> "your history"
        Dictionary.TYPE_MAIN -> "dictionary"
        Dictionary.TYPE_USER -> "your dictionary"
        Dictionary.TYPE_CONTACTS -> "contacts"
        Dictionary.TYPE_USER_TYPED -> "typed word"
        else -> t
    }

    /**
     * The rows of the page for the held position: the words on the strip now first (by slot), then the best others of the deciding stage (the model's
     * ranking if it answered, else the personal ranking, else the keyboard's own list), about [n] in all.
     */
    @JvmStatic fun rows(n: Int = 13): List<Row> {
        val shownNow = pics.lastOrNull()?.words ?: emptyList()
        val model = stages.lastOrNull { it.stage == "model" && it.ranked != null }
        val pers = stages.lastOrNull { it.stage == "personal" && it.table != null }
        val kb = keyboard
        // per word (folded): the numbers each source gave
        val src = LinkedHashMap<String, MutableList<String>>()
        fun add(w: String, s: String) { src.getOrPut(w.lowercase()) { ArrayList() }.add(s) }
        if (kb != null) for (i in 0 until kb.size) {
            val info = kb.getInfo(i)
            add(info.word, "keyboard #${i + 1}: ${dictName(info.sourceDict.mDictType)} (score ${info.score})")
        }
        model?.ranked?.forEach { r ->
            val s = r.sources
            if (s and Source.TABLE != 0 && s and Source.HISTORY == 0) add(r.display, "n-gram ln P ${fmt(r.assetLp)}")
            else if (r.assetLp != 0.0) add(r.display, "n-gram ln P ${fmt(r.assetLp)}")
            add(r.display, "model ln P ${fmt(r.modelLp)}" + if (s and Source.MODEL != 0) " (its own guess)" else "")
            if (r.boostLn != 0.0) add(r.display, (if (r.historyRank >= 0 && r.personalCode == 0) "history boost" else "personal weight") + " ×${fmt(Math.exp(r.boostLn))}")
            if (r.userP > 0.0 || s and Source.PERSONAL != 0) add(r.display, "your words: P ${pct(r.userP)}, share ${fmt(r.lambda)}")
        }
        pers?.table?.forEach { t ->
            add(t.key, "personal ranking ln P ${fmt(t.score)}" + if (t.lifted) " (your words ×${fmt(Math.exp(t.lnF))})" else "")
        }
        // the deciding stage's order and scores
        data class Ranked1(val w: String, val score: Double)
        val order: List<Ranked1> = when {
            model != null && (model.outcome == "shown" || model.outcome.startsWith("same")) -> model.ranked!!.map { Ranked1(it.display, it.score) }
            pers != null && (pers.outcome == "shown" || pers.outcome.startsWith("same")) -> pers.table!!.map { Ranked1(it.key, it.score) }
            model != null -> model.ranked!!.map { Ranked1(it.display, it.score) }
            pers != null -> pers.table!!.map { Ranked1(it.key, it.score) }
            kb != null -> (0 until kb.size).map { Ranked1(kb.getWord(it), kb.getInfo(it).score.toDouble()) }
            else -> emptyList()
        }
        val decider = when {
            order.isEmpty() -> null
            model != null && (model.outcome == "shown" || model.outcome.startsWith("same")) -> model
            pers != null && (pers.outcome == "shown" || pers.outcome.startsWith("same")) -> pers
            else -> model ?: pers
        }
        val out = ArrayList<Row>()
        val seen = HashSet<String>()
        fun rowOf(w: String): Row {
            val k = w.lowercase()
            val ri = order.indexOfFirst { it.w.equals(w, ignoreCase = true) }
            val slot = shownNow.indexOfFirst { it != null && it.equals(w, ignoreCase = true) }
            var why: String? = null
            if (slot < 0 && ri in 0..2) why = when {
                pics.lastOrNull()?.stage == "paste chip" -> "the paste chip took a slot"
                decider != null && decider.outcome != "shown" && !decider.outcome.startsWith("same") -> "${decider.stage}: ${decider.outcome}"
                order.take(ri).any { it.w.equals(w, ignoreCase = true) } -> "duplicate"
                else -> "a later picture replaced it"
            } else if (slot < 0 && ri >= 3) why = "rank ${ri + 1}: below the three shown"
            return Row(w, src[k] ?: emptyList(), if (ri >= 0) order[ri].score else Double.NaN, ri + 1, slot, why)
        }
        for (w in shownNow) if (w != null && seen.add(w.lowercase())) out.add(rowOf(w))
        for (o in order) { if (out.size >= n) break; if (seen.add(o.w.lowercase())) out.add(rowOf(o.w)) }
        for (w in src.keys) { if (out.size >= n) break; if (seen.add(w)) out.add(rowOf(w)) }
        return out
    }

    /** the line of a picture for the timeline */
    @JvmStatic fun pictureLine(p: Picture): String = "${p.ms} ms  ${p.stage}:  " + p.words.joinToString("  |  ") { it ?: "·" }

    /** the line of a stage's decision */
    @JvmStatic fun stageLine(s: StageResult): String {
        val lam = s.ranked?.firstOrNull()?.lambda ?: 0.0
        return "${s.stage} answered after ${fmt(s.ms.toDouble(), 0)} ms: ${s.outcome}" + if (lam > 0) "; your words' share here ${fmt(lam)}" else ""
    }

    @JvmStatic fun slotName(slot: Int): String = when (slot) { 0 -> "left"; 1 -> "middle"; 2 -> "right"; else -> "" }

    @JvmStatic fun scoreText(v: Double): String = fmt(v)

    /** for tests: forget the held position */
    @JvmStatic fun resetForTest() { posKey = -1L; keyAt = 0L; pics.clear(); stages.clear(); keyboard = null; first = null; last = null }

    const val REPLACED_MS = 500L
    private const val MAX_PICS = 16
}
