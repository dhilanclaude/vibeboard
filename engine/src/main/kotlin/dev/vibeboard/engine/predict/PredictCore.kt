// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.predict

import dev.vibeboard.engine.decode.AssetLm
import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.NgramAsset
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.min
import dev.vibeboard.engine.personal.Boundary
import dev.vibeboard.engine.personal.PersonalFilter
import dev.vibeboard.engine.personal.PersonalModel
import dev.vibeboard.engine.personal.PersonalWeigher

/*
 * Next-word suggestions from the on-device language model: the pure part (no Android, no native code). The keyboard (dev.vibeboard.predict) and
 * the offline evaluation (engine-eval, `EvalMain predict`) run exactly this code; they differ in where the model's numbers come from.
 *
 * 1. gather: candidates from (a) the keyboard's own next-word list (the user's history first), (b) the bundled n-gram's followers of the last
 *    words, (c) every known word whose first token is among the model's best next tokens;
 * 2. cheap score, keep the best [PredictConfig.keep];
 * 3. the model scores the kept words as whole words (outside this file, in one batch);
 * 4. final = model log-probability + a bounded personal boost for the candidates the user's history proposed; best three.
 */

/** One next token of the model (id in its vocabulary, natural log-probability). */
class TokenLp(val id: Int, val lp: Float)

/** Where a candidate came from. A candidate can have several; [Ranked.source] reports the first of history, table, model. */
object Source {
    const val HISTORY = 1
    const val TABLE = 2
    const val MODEL = 4
    /** a continuation from the personal store (dev.vibeboard.engine.personal) */
    const val PERSONAL = 8
    /** the log code: 0 history, 1 table, 2 model, 3 personal store */
    fun code(mask: Int): Int = if (mask and HISTORY != 0) 0 else if (mask and PERSONAL != 0) 3 else if (mask and TABLE != 0) 1 else 2
}

class PredictConfig(
    /** next word-start tokens read from the model */
    val topTokens: Int = 50,
    /** candidates the model scores as whole words */
    val keep: Int = 24,
    /** words kept per first token (the most frequent ones) */
    val perToken: Int = 6,
    /** followers taken from the n-gram: of the last two words, of the last word */
    val assetTrigram: Int = 15,
    val assetBigram: Int = 25,
    /** weight of the n-gram's log-probability in the cheap score (the rest is the model's first-token estimate) */
    val assetWeight: Double = 0.4,
    /** history candidates are never dropped by the cheap score (at most this many) */
    val protectHistory: Int = 4,
    /**
     * Personal boost: the history candidates, in the keyboard's order of its history predictions, get a multiplier on their probability of
     * [boostCap], half of it for the next, and so on, never below [boostFloor] (as a factor on the probability: log-probability + ln factor).
     */
    val boostCap: Double = 64.0,
    val boostFloor: Double = 0.5,
    /**
     * Weight of the n-gram's log-probability next to the model's in the final score, by words of context before the word (buckets of [LogBuckets.words]: 0, 1, 2-3, 4-7, 8-15, 16+): with
     * little context the model has little to go on and the table knows more (see docs/engine-decoder.md section 17).
     */
    val assetBeta: DoubleArray = doubleArrayOf(2.0, 2.0, 1.0, 0.5, 0.25, 0.25),
    /** continuations taken from the personal store (protected from the cheap cut like the history candidates) */
    val personalCands: Int = 4,
    /** milliseconds in all that the model's worker waits for a write to the personal store to end before it ranks without it ([Predictor.gatherStated]) */
    val personalWaitMs: Long = 40L,
)

/**
 * What a ranking could read of the user's personal store ([Predictor.gatherStated]). READY: all of it (a context the store does not know is READY
 * and empty: that is evidence too); BUSY: the store is there but a write held it and some reads returned nothing (partial evidence); LOADING: the store
 * is switched on for this field and has not been read from its file yet; OFF: not used here (switched off, a field where it is not used, device locked).
 * BUSY and LOADING are the states that pass: the user's words are missing, not absent.
 */
enum class PersonalState { READY, BUSY, LOADING, OFF;
    /** the evidence is missing for a reason that goes away by itself: a ranking made in it must not replace a personalized strip */
    val transient: Boolean get() = this == BUSY || this == LOADING
}

/** the candidates of one request and what the personal store could give them */
class Gathered(val cands: List<Cand>, val personal: PersonalState, /** a read had to wait for a write and then got the store */ val waited: Boolean = false)

/** A suggestion of the keyboard's own predictions: [history] = it came from a dictionary that learns from the user. */
class HbCand(val word: String, val history: Boolean)

/** A candidate on its way to the model: [key] lower case (as the lexicon has it), [display] what would be shown and scored. */
class Cand(val key: String, val display: String) {
    var sources = 0
    /** rank among the keyboard's own predictions, -1 when it is not one */
    var hbRank = -1
    var cheap = 0.0
    /** ln P of the word after the context by the bundled n-gram (0 when there is none) */
    var assetLp = 0.0
    /** rank among the history candidates (0 = the keyboard's first history prediction), -1 when not a history candidate */
    var historyRank = -1
    /** ln of the personal weight (NaN: the personal store is not in use, the history boost applies) and its log code (PersonalWeights.logCode) */
    var personalLn = Double.NaN
    var personalCode = 0
    /** the mixture ([PersonalPredictParams.mix]): the store's own P_user(word | context) and the store's share lambda for this context (0: no mixture) */
    var userP = 0.0
    var mixLambda = 0.0
    /** faded count of the last word as a context in the store and the number of its different followers (0: none; the same for every candidate of one request) */
    var mixC = 0.0
    var mixT = 0.0
}

/**
 * One candidate of the model's ranking: [score] the combined score it is ranked by (ln P of the mixture when [lambda] > 0, else the pipeline's
 * log-linear score), [bgP] the pipeline's own probability of it before the store's share (NaN: no mixture), [userP] the store's P_user, [assetLp] the
 * n-gram's ln P (0: none), [sources] the [Source] mask.
 */
class Ranked(val display: String, val source: Int, val modelLp: Double, val boostLn: Double, val score: Double, val historyRank: Int, val personalCode: Int = 0,
             val bgP: Double = Double.NaN, val userP: Double = 0.0, val lambda: Double = 0.0, val assetLp: Double = 0.0, val sources: Int = 0) {
    fun withDisplay(d: String) = Ranked(d, source, modelLp, boostLn, score, historyRank, personalCode, bgP, userP, lambda, assetLp, sources)
}

/**
 * Lexicon indexed by first token. [first] is the first token of " " + display form of each lexicon word (-1 none); [extra] are words that are not in
 * the lexicon (the user's own) as (word, ln probability, first token). Per first token the most frequent words are kept and the unigram probability
 * mass of all its words is stored, which gives a word's share of its token class.
 */
class PredictIndex(val lexicon: Lexicon, private val first: IntArray, private val extraKeys: Array<String> = emptyArray(),
                   private val extraLp: DoubleArray = DoubleArray(0), private val extraFirst: IntArray = IntArray(0), perToken: Int = 6) {
    private val byToken = HashMap<Int, IntArray>()
    private val mass = HashMap<Int, Double>()
    private val extraIndex = HashMap<String, Int>()

    init {
        require(first.size == lexicon.size)
        val groups = HashMap<Int, ArrayList<Int>>()
        for (i in 0 until lexicon.size) { val t = first[i]; if (t >= 0) { groups.getOrPut(t) { ArrayList() }.add(i); mass.merge(t, exp(lexicon.lp[i]), Double::plus) } }
        for (j in extraKeys.indices) {
            extraIndex[extraKeys[j]] = j
            val t = extraFirst[j]; if (t >= 0) { groups.getOrPut(t) { ArrayList() }.add(-(j + 1)); mass.merge(t, exp(extraLp[j]), Double::plus) }
        }
        for ((t, g) in groups) {
            g.sortByDescending { lpOfRef(it) }
            byToken[t] = IntArray(min(perToken, g.size)) { g[it] }
        }
    }

    private fun lpOfRef(ref: Int) = if (ref >= 0) lexicon.lp[ref] else extraLp[-ref - 1]
    private fun keyOfRef(ref: Int) = if (ref >= 0) lexicon.words[ref] else extraKeys[-ref - 1]

    /** the most frequent words whose tokenization starts with [token] */
    fun wordsFor(token: Int): List<String> = byToken[token]?.map { keyOfRef(it) } ?: emptyList()

    fun firstToken(key: String): Int { val i = lexicon.indexOf(key); return if (i >= 0) first[i] else extraIndex[key]?.let { extraFirst[it] } ?: -1 }

    /** ln of the word's unigram probability, null for a word that is not known */
    fun lp(key: String): Double? { val i = lexicon.indexOf(key); return if (i >= 0) lexicon.lp[i] else extraIndex[key]?.let { extraLp[it] } }

    /** ln of the share of the token class that the word has by unigram frequency (0 for a class that is only this word) */
    fun shareLn(key: String, token: Int): Double { val m = mass[token] ?: return -6.0; val l = lp(key) ?: return -6.0; return min(0.0, l - ln(m)) }

    val tokenCount get() = byToken.size
}

/** Words that followed the last words in the bundled n-gram's corpus. One instance per thread is not needed: read-only after construction. */
class AssetFollowers(private val asset: NgramAsset) {
    private val words: Array<String> = asset.words().toTypedArray()
    private val ids = HashMap<String, Int>(words.size * 2).also { m -> for ((i, w) in words.withIndex()) m[w] = i + 1 }

    /** Followers of [context] (lower case, oldest first, at most the last two used), pair followers first, at most [nTri] + [nBi] words in all. */
    fun top(context: List<String>, nTri: Int, nBi: Int): List<String> {
        val n = context.size
        val b = if (n >= 1) ids[context[n - 1]] ?: return emptyList() else asset.bos
        val a = if (n >= 2) ids[context[n - 2]] ?: -1 else asset.bos
        val out = LinkedHashSet<String>()
        fun take(limit: Int, feed: ((Int, Long) -> Unit) -> Unit) {
            val ent = ArrayList<LongArray>()
            feed { id, c -> if (id > 0) ent.add(longArrayOf(id.toLong(), c)) }
            ent.sortByDescending { it[1] }
            for (e in ent.take(limit)) out.add(words[e[0].toInt() - 1])
        }
        if (a >= 0 && n >= 1) take(nTri) { f -> asset.forEachTrigramFollower(a, b, f) }
        take(nBi) { f -> asset.forEachBigramFollower(b, f) }
        return out.toList()
    }
}

/**
 * The pipeline around the model. [lm] is the n-gram as a language model over the lexicon (null: no n-gram, the cheap score is the model's alone).
 * [followers] are the n-gram's followers (null: none). [display] gives the form a lower-case word is shown in (the keyboard's capital rules).
 * Stateless apart from its inputs; safe to call from the model's worker thread.
 */
class Predictor(private val index: PredictIndex, private val lm: LanguageModel?, private val followers: AssetFollowers?,
                private val cfg: PredictConfig = PredictConfig(),
                /** the personal store to use now (null: switched off, locked or not loaded; then the history boost applies as before) */
                private val personal: () -> PersonalModel? = { null },
                /** the personal next-word predictions (null: off; then the store's personal weight applies as before, see [PersonalPredict]) */
                private val personalPredict: () -> PersonalPredictParams? = { null },
                /** why [personal] gave nothing (null: the store is simply not in use): [PersonalState.LOADING] while it is switched on here but not read yet */
                private val personalState: () -> PersonalState? = { null },
                private val display: (String) -> String = { it }) {
    /** candidates found by the last [gather] call before the cheap score cut them to [PredictConfig.keep] (for the timing tables) */
    @Volatile var lastGathered = 0; private set

    /** [context]: the previous words, lower case (see LiveDecoder.contextFrom); [hb]: the keyboard's own predictions in its order; [blocked]: offensive words if that is to be filtered. */
    fun gather(context: List<String>, hb: List<HbCand>, top: List<TokenLp>, blocked: (String) -> Boolean = { false }): List<Cand> =
        gatherCore(context, hb, top, blocked).cands

    /**
     * [gather] for the strip's request (the model's worker, never the main thread): a write to the store that is in progress is waited for, up to
     * [PredictConfig.personalWaitMs] in all, and the result says what the store could give ([Gathered.personal]): a pass that did not have it must not replace a
     * strip that was drawn with the user's words.
     */
    fun gatherStated(context: List<String>, hb: List<HbCand>, top: List<TokenLp>, blocked: (String) -> Boolean = { false }): Gathered =
        PersonalModel.patiently(cfg.personalWaitMs) { gatherCore(context, hb, top, blocked) }

    private fun gatherCore(context: List<String>, hb: List<HbCand>, top: List<TokenLp>, blocked: (String) -> Boolean): Gathered {
        PersonalModel.clearMissed()
        val map = LinkedHashMap<String, Cand>()
        fun add(key: String, shown: String?, source: Int): Cand? {
            if (key.isEmpty()) return null
            val c = map[key] ?: Cand(key, shown ?: display(key)).also { map[key] = it }
            c.sources = c.sources or source
            return c
        }
        var histRank = 0
        for ((rank, h) in hb.withIndex()) {
            val key = h.word.lowercase().replace('’', '\'')
            if (blocked(key)) continue
            val c = add(key, null, if (h.history) Source.HISTORY else Source.TABLE) ?: continue
            if (c.hbRank < 0) c.hbRank = rank
            if (h.history && c.historyRank < 0) c.historyRank = histRank++
        }
        val pm = personal()
        // no store: unavailable for a reason that passes (not read yet) or not in use here; read AFTER personal(), so that a load that ended in between does not count as "not in use"
        val noStore = if (pm != null) PersonalState.READY else (personalState() ?: PersonalState.OFF).let { if (it == PersonalState.READY) PersonalState.LOADING else it }
        val pp = if (pm != null) personalPredict() else null
        val blend = pp != null && pp.blend
        if (pm != null) {
            val pc = if (pp != null && blend) PersonalPredict.candidates(pm, context, pp) else pm.continuations(context, cfg.personalCands, knownOnly = pp != null)
            for (w in pc) if (!blocked(w)) add(w, null, Source.PERSONAL)
        }
        val ngram = Boundary.forNgram(context)   // a boundary marker: the n-gram reads its sentence start
        followers?.top(ngram, cfg.assetTrigram, cfg.assetBigram)?.forEach { w -> if (!blocked(w)) add(w, null, Source.TABLE) }
        for (t in top) for (w in index.wordsFor(t.id)) if (!blocked(w)) add(w, null, Source.MODEL)
        val all = map.values.toList()
        lastGathered = all.size
        if (all.isEmpty()) return Gathered(all, noStore, PersonalModel.readsWaited())
        val tokLp = HashMap<Int, Double>(top.size * 2)
        for (t in top) tokLp[t.id] = t.lp.toDouble()
        val floor = (top.lastOrNull()?.lp?.toDouble() ?: -12.0) - 1.0
        val keys = all.map { it.key }
        val asset = lm?.score(ngram, keys)
        if (pm != null) {
            for (c in all) c.personalLn = 0.0
            val uni = DoubleArray(all.size) { index.lp(keys[it]) ?: OOV_LP }
            if (pp != null && blend) {
                val bg = asset ?: uni
                PersonalPredict.raiseOwnWords(pm, keys, bg, index.lexicon)
                PersonalPredict.factors(pm, context, keys, bg, pp)?.let { f -> for ((i, c) in all.withIndex()) { c.personalLn = f.lnF[i]; c.personalCode = f.logCode(i) } }
            } else PersonalWeigher.weigh(pm, context, keys, asset ?: uni, uni, index.lexicon)?.let { w ->
                for ((i, c) in all.withIndex()) { c.personalLn = if (pp != null && pp.mix && pp.mixBg == 1) 0.0 else w.lnW[i]; c.personalCode = w.logCode(i); if (asset != null) asset[i] = w.bg[i] }
            }
            if (pp != null && pp.mix) pm.userNext(context, keys, pp.lambdaMax, pp.k, 0.0, -1.0, pp.mixPerType)?.let { u ->
                val lam = u.lambda.coerceIn(0.0, 0.99)
                for ((i, c) in all.withIndex()) { c.userP = u.p[i]; c.mixLambda = lam; c.mixC = u.c; c.mixT = u.t }
            }
        }
        for ((i, c) in all.withIndex()) {
            val tok = index.firstToken(c.key)
            val modelCheap = (if (tok >= 0) tokLp[tok] ?: floor else floor - 2.0) + (if (tok >= 0) index.shareLn(c.key, tok) else -6.0)
            c.assetLp = asset?.get(i) ?: 0.0
            c.cheap = if (asset != null) (1 - cfg.assetWeight) * modelCheap + cfg.assetWeight * asset[i] else modelCheap
            if (!c.personalLn.isNaN()) c.cheap += c.personalLn
        }
        val protectedHist = all.filter { it.historyRank in 0 until cfg.protectHistory || it.sources and Source.PERSONAL != 0 }
        val rest = all.filter { it !in protectedHist }.sortedByDescending { it.cheap }
        val kept = (protectedHist + rest.take(maxOf(0, cfg.keep - protectedHist.size))).sortedByDescending { it.cheap }
        return Gathered(kept, if (pm != null && PersonalModel.readsMissed()) PersonalState.BUSY else noStore, PersonalModel.readsWaited())
    }

    /** [lp]: the model's whole-word log-probabilities of [cands] in order (-infinity: not scorable, dropped). Best first, at most [n]. */
    fun rank(cands: List<Cand>, lp: DoubleArray, n: Int = 3, assetBeta: Double = 0.0, bucket: Int = -1): List<Ranked> {
        val out = ArrayList<Ranked>(cands.size)
        val lam = cands.firstOrNull()?.mixLambda ?: 0.0
        if (lam > 0.0) return mixRank(cands, lp, n, assetBeta, lam, personalPredict()?.takeIf { it.mix }, bucket)
        for ((i, c) in cands.withIndex()) {
            val l = lp.getOrNull(i) ?: continue
            if (!l.isFinite()) continue
            val boost = if (!c.personalLn.isNaN()) c.personalLn else boostLn(c)   // the personal weight replaces the rank-based history boost
            out.add(Ranked(c.display, Source.code(c.sources), l, boost, l + boost + assetBeta * c.assetLp, c.historyRank, c.personalCode, assetLp = c.assetLp, sources = c.sources))
        }
        out.sortByDescending { it.score }
        return out.take(n)
    }

    /**
     * The mixture ([PersonalPredictParams.mix]): the pipeline's log-linear scores s (as in [rank]) become probabilities over the scorable candidates with
     * the model's own mass on them, P_bg(w) = M exp(s_w) / sum exp(s) with M = sum P_model(w); then P(w) = (1 - lambda) P_bg(w) + lambda P_user(w), ranked
     * by ln P. A word the store knows but the model cannot score keeps lambda P_user (the user's slang is not dropped). With lambda = 0 this is [rank].
     */
    private fun mixRank(cands: List<Cand>, lp: DoubleArray, n: Int, assetBeta: Double, lam0: Double, pp: PersonalPredictParams?, bucket: Int): List<Ranked> {
        // the store's share: at the first words of a sentence the user's own pairs may count for more ([PersonalPredictParams.lambdaMaxShort])
        var lam = lam0
        val first = cands.firstOrNull()
        if (pp != null && pp.lambdaMaxShort >= 0.0 && bucket in 1..pp.shortBucket && first != null && first.mixC > 0.0) {   // not at a sentence start (bucket 0: not measured)
            val k = if (pp.kShort >= 0.0) pp.kShort else pp.k
            lam = (pp.lambdaMaxShort * first.mixC / (first.mixC + k * (if (pp.mixPerType) maxOf(1.0, first.mixT) else 1.0))).coerceIn(0.0, 0.99)
        }
        val s = DoubleArray(cands.size) { Double.NEGATIVE_INFINITY }
        var mass = 0.0; var smax = Double.NEGATIVE_INFINITY
        for ((i, c) in cands.withIndex()) {
            val l = lp.getOrNull(i) ?: continue
            if (!l.isFinite()) continue
            val boost = if (!c.personalLn.isNaN()) c.personalLn else boostLn(c)
            s[i] = l + boost + assetBeta * c.assetLp
            mass += exp(l); if (s[i] > smax) smax = s[i]
        }
        var z = 0.0
        for (v in s) if (v.isFinite()) z += exp(v - smax)
        val m = mass.coerceAtMost(1.0)
        val out = ArrayList<Ranked>(cands.size)
        for ((i, c) in cands.withIndex()) {
            val l = lp.getOrNull(i) ?: Double.NEGATIVE_INFINITY
            val bg = if (s[i].isFinite() && z > 0) m * exp(s[i] - smax) / z else 0.0
            val p = (1 - lam) * bg + lam * c.userP
            if (p <= 0.0) continue
            val boost = if (!c.personalLn.isNaN()) c.personalLn else boostLn(c)
            out.add(Ranked(c.display, Source.code(c.sources), l, boost, ln(p), c.historyRank, c.personalCode, bg, c.userP, lam, c.assetLp, c.sources))
        }
        out.sortByDescending { it.score }
        return out.take(n)
    }

    /** [rank] with the n-gram weight of a word that follows words of [sentenceBucket] ([LogBuckets.words] of the words before it in its sentence) */
    fun rankByBucket(cands: List<Cand>, lp: DoubleArray, sentenceBucket: Int, n: Int = 3, mixBucket: Int = sentenceBucket): List<Ranked> =
        rank(cands, lp, n, cfg.assetBeta[sentenceBucket.coerceIn(0, cfg.assetBeta.size - 1)], mixBucket)

    /** ln of the factor on the probability of a history candidate: [boostCap] for the keyboard's first history prediction, half for each next one, never below [boostFloor]; 0 for others. */
    fun boostLn(c: Cand): Double {
        if (c.historyRank < 0) return 0.0
        val f = (cfg.boostCap * Math.pow(0.5, c.historyRank.toDouble())).coerceIn(cfg.boostFloor, cfg.boostCap)
        return ln(f)
    }
}

/**
 * Where the three suggestions go on the strip. [shown]: what the strip shows now, slot by slot (left, middle, right; null = empty slot). [best]: the new
 * top three, best first. A word that is already shown stays in its slot; the others fill the free slots, the best of them in the middle when the middle
 * is free (it was empty or its word is gone), then left, then right.
 */
object StripArranger {
    fun arrange(shown: List<String?>, best: List<String>): List<String?> {
        val slots = arrayOfNulls<String>(3)
        val b = best.take(3)
        val shownLower = shown.take(3).map { it?.lowercase() }
        val left = ArrayList<String>()
        for (w in b) {
            val s = shownLower.indexOf(w.lowercase())
            if (s in 0..2 && slots[s] == null) slots[s] = w else left.add(w)
        }
        for (w in left) {   // best first: middle, then left, then right
            val s = intArrayOf(1, 0, 2).firstOrNull { slots[it] == null } ?: break
            slots[s] = w
        }
        return slots.toList()
    }
}

/** Small buckets for the logs: sizes of the context the model had and positions of the word. */
object LogBuckets {
    /** words: 0, 1, 2-3, 4-7, 8-15, 16+ -> 0..5 */
    fun words(n: Int): Int = when { n <= 0 -> 0; n == 1 -> 1; n <= 3 -> 2; n <= 7 -> 3; n <= 15 -> 4; else -> 5 }
    /** tokens: 0, 1-3, 4-7, 8-15, 16-31, 32-63, 64-127, 128+ -> 0..7 */
    fun tokens(n: Int): Int = when { n <= 0 -> 0; n <= 3 -> 1; n <= 7 -> 2; n <= 15 -> 3; n <= 31 -> 4; n <= 63 -> 5; n <= 127 -> 6; else -> 7 }
    /** how warm the model's context was: 0 warm (only the new tokens were run), 1 partly rebuilt (a window jump or a state restore), 2 rebuilt from scratch */
    fun warmth(fresh: Boolean, restoredOrJumped: Boolean): Int = if (fresh) 2 else if (restoredOrJumped) 1 else 0
    /** the log's 'time to the result' buckets (ms): <=25, <=50, <=100, <=120, <=150, <=250, <=400, more -> 0..7 */
    fun ms(ms: Double): Int = when { ms <= 25 -> 0; ms <= 50 -> 1; ms <= 100 -> 2; ms <= 120 -> 3; ms <= 150 -> 4; ms <= 250 -> 5; ms <= 400 -> 6; else -> 7 }
}

/**
 * Position of the next word in the field and in its sentence, from the text before the cursor (as far as it was read). [field]: words since the field
 * start as [LogBuckets.words], or 6 when the text was longer than what was read; [sentence]: words since the last sentence end.
 */
class ContextShape(val field: Int, val sentence: Int) {
    companion object {
        /** [whole]: [text] starts where the field starts. */
        fun of(text: String, whole: Boolean): ContextShape {
            var inField = 0; var inSentence = 0
            var i = 0; var lastLen = 0
            while (i < text.length) {
                val c = text[i]
                if (c.isLetterOrDigit()) {
                    var j = i
                    while (j < text.length && (text[j].isLetterOrDigit() || ((text[j] == '\'' || text[j] == '’') && j + 1 < text.length && text[j + 1].isLetter()))) j++
                    inField++; inSentence++; lastLen = j - i
                    i = j; continue
                }
                if (c == '!' || c == '?' || c == '…' || c == '\n' || (c == '.' && lastLen != 1)) inSentence = 0
                i++
            }
            return ContextShape(if (whole) LogBuckets.words(inField) else 6, LogBuckets.words(inSentence))
        }
    }
}

/** Convenience for the offline evaluation and tests: an [AssetLm] of the asset over [lexicon] needs a CharModel; see [dev.vibeboard.engine.decode.CharModel]. */
fun assetLm(asset: NgramAsset, lexicon: Lexicon, chars: dev.vibeboard.engine.decode.CharModel): LanguageModel = AssetLm(asset, lexicon, chars)

/** What the text before the cursor says about the next word: whether a word is open, how the model's context ends, and the last words for the n-gram. */
object ContextWords {
    private fun isEnder(t: String) = t.isNotEmpty() && t.last().let { it == '.' || it == '!' || it == '?' || it == '…' }

    /** a word (letters, digits, apostrophe) ends the text: a word is being typed or was resumed, the text is not a place for a next-word prediction */
    fun endsInWord(text: String): Boolean = text.isNotEmpty() && text.last().let { it.isLetterOrDigit() || it == '\'' || it == '’' }

    /** What precedes the next word in the model's text: " " or "" (the same rule as the native Llm::set_context split: nothing at a text or line start or after an opening bracket or quote). */
    fun lead(text: String): String {
        var end = text.length; var had = false
        while (end > 0 && (text[end - 1] == ' ' || text[end - 1] == '\t' || text[end - 1] == ' ')) { end--; had = true }
        if (end == 0 || text[end - 1] == '\n') return ""
        if (had) return " "
        val c = text[end - 1]
        return if ("([{\"'<-/@#$&“‘".indexOf(c) >= 0) "" else " "
    }

    /**
     * The context of a next-word prediction: at a sentence end, a line start or ([whole]: [text] starts at the field start) an empty field, the word before
     * the boundary and its marker ([Boundary.At.context]); elsewhere [last].
     */
    fun withBoundary(text: String, whole: Boolean, n: Int = 2): List<String> = Boundary.at(text, whole)?.context() ?: last(text, n)

    /** The last [n] words before the end, lower case, oldest first, cut at a sentence end, a line start or anything that is not a word the personal store keeps ([PersonalFilter.accept]). */
    fun last(text: String, n: Int = 2): List<String> {
        if (text.trimEnd(' ', '\t').endsWith('\n')) return emptyList()
        val toks = text.substringAfterLast('\n').trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val out = ArrayList<String>(n)
        for (i in toks.indices.reversed()) {
            val t = toks[i]
            if (isEnder(t)) break
            // a word as the personal store keeps it (letters of any script, apostrophes, inner hyphens, up to two digits): a context the store can read; "café" or "co-op" no longer
            // ends the context (an empty context read the n-gram's sentence starts: "the", "I", "and")
            val w = PersonalFilter.accept(t.lowercase().replace('’', '\'').trimEnd(',', ';', ':')) ?: break
            out.add(0, w)
            if (out.size == n) break
        }
        return out
    }
}

/** The weight of the n-gram's log-probability for a word that follows [wordsInSentence] words. */
fun PredictConfig.betaFor(wordsInSentence: Int): Double = assetBeta[LogBuckets.words(wordsInSentence).coerceIn(0, assetBeta.size - 1)]

/** ln unigram probability given to a candidate the lexicon does not know when the personal weight needs one */
private const val OOV_LP = -20.0
