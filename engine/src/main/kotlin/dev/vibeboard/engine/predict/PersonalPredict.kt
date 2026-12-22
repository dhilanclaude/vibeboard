// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.predict

import dev.vibeboard.engine.decode.LanguageModel
import dev.vibeboard.engine.decode.Lexicon
import dev.vibeboard.engine.decode.UserWords
import dev.vibeboard.engine.personal.Boundary
import dev.vibeboard.engine.personal.PersonalModel
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Personal next-word predictions: the user's own word sequences (the pairs and triples of the personal store, dev.vibeboard.engine.personal) blended
 * into the ranking of the next word as a mixture
 *
 *     P(w) = (1 - lambda) P_bg(w | context) + lambda P_user(w | context)
 *
 * (see [PersonalModel.userNext]: P_user is the store's own estimate from the words it knows, lambda grows with how often the user has continued the
 * last word). As a factor on the background's probability this is f(w) = (1 - lambda) + lambda P_user(w) / P_bg(w): the same for every word the store
 * has nothing on, large for a word the user often types after this context. The factor goes where the personal weight goes otherwise (the model
 * pipeline, [Predictor]); without the model, [rankTable] ranks the bundled n-gram's followers, the keyboard's own predictions and the store's
 * continuations by P(w) itself. Defaults: docs/engine-decoder.md, section on personal predictions.
 */
class PersonalPredictParams(
    /** the store's share at most, and the context count at which it is half of that */
    val lambdaMax: Double = 0.7,
    val k: Double = 2.0,
    /** the store's share when the last word has no followers in the store (or at a sentence start): lambdaWords * N / (N + kWords), N kept words */
    val lambdaWords: Double = 0.0,
    val kWords: Double = 3000.0,
    /** continuations taken from the store as candidates (known words only) */
    val cands: Int = 6,
    /** the store's most frequent known words taken as candidates when the last word gives none (0: none) */
    val topWords: Int = 0,
    /**
     * true: the mixture factor ranks the candidates; false: the store's personal weight (section 19) stays and only its continuations are restricted to
     * known words. With the model the mixture measured no better than the weight (offline, held-out writers), so the model's pipeline keeps the weight.
     */
    val blend: Boolean = true,
    /**
     * With the model ([Predictor.rank]): ONE ranking of the candidates as the mixture P(w) = (1 - lambda) P_bg(w) + lambda P_user(w), where P_bg is the
     * pipeline's own ranking (model, n-gram, personal weight) turned into probabilities over the candidates and lambda = [lambdaMax] c / (c + [k]) grows
     * with c, the count of the last word as a context in the store (docs/engine-decoder.md, section on one ranking of the next word). False: as before.
     */
    val mix: Boolean = false,
    /** the background of the mixture: 0 the pipeline's score with the store's personal weight (shipped), 1 the model and the n-gram alone (evaluation) */
    val mixBg: Int = 0,
    /** the mixture's share counts the context's different followers: lambda = [lambdaMax] c / (c + [k] t) (Witten-Bell), else c / (c + [k]) */
    val mixPerType: Boolean = false,
    /**
     * The mixture's two numbers for a next word that follows one to [shortBucket] ([LogBuckets.words]: 1 = one word; not 0, a sentence start) words of its sentence: there the model has no more to go on
     * than the user's own pairs (the whole field is the picked word), so the user's share may be larger. Negative: as [lambdaMax] and [k].
     */
    val lambdaMaxShort: Double = -1.0,
    val kShort: Double = -1.0,
    val shortBucket: Int = 1,
)

/** ln f of each candidate, whether the store lifted it (it has a count for it and a share), and the context level of the store (see [PersonalModel.UserNext]). */
class PersonalFactors(val lnF: DoubleArray, val lifted: BooleanArray, val level: Int) {
    /** the log value, as for the personal weight: 0 when the store did not lift the word, else round(log2 f) + 10 (1..17) */
    fun logCode(i: Int): Int = if (i !in lnF.indices || !lifted[i]) 0 else (lnF[i] / ln(2.0)).roundToInt().coerceIn(-9, 7) + 10
}

/**
 * One word of [PersonalPredict.rankTable]: [key] folded, [score] ln P, [lnF] the store's factor (0 without the store), [lifted] the store lifted it,
 * [byStore] it is among the best only because of the store (the n-gram alone would not have put it there), [hbRank] its rank among the keyboard's own
 * predictions (-1: not one), [code] its log value ([PersonalFactors.logCode]).
 */
class TableRanked(val key: String, val score: Double, val lnF: Double, val lifted: Boolean, val byStore: Boolean, val hbRank: Int, val code: Int)

object PersonalPredict {
    /** the settings of the strip without the model (chosen offline on development writers) and of the model's pipeline (the weight stays); docs/engine-decoder.md, section 22 */
    val WITHOUT_MODEL = PersonalPredictParams(lambdaMax = 0.7, k = 8.0, lambdaWords = 0.0, cands = 6, topWords = 0)
    val WITH_MODEL = PersonalPredictParams(blend = false, lambdaMax = MIX_LAMBDA_MAX, k = MIX_K, mix = true, mixPerType = true, lambdaMaxShort = SHORT_LAMBDA_MAX, kShort = SHORT_K, shortBucket = SHORT_BUCKET)
    /**
     * After the first word of a sentence (or of the field) the model has no more to go on than the user's own pairs, and the user's share is larger: lambda = 0.95 c / (c + 0.5 t)
     * (chosen on the odd public writers, held out on the even ones: docs/engine-decoder.md, "the first word"); from the second word on the shares above apply.
     */
    const val SHORT_LAMBDA_MAX = 0.95
    const val SHORT_K = 0.5
    const val SHORT_BUCKET = 1
    /** the mixture with the model: lambda = MIX_LAMBDA_MAX c / (c + MIX_K t), c the count of the last word as a context, t its different followers (chosen on public chat writers, docs/engine-decoder.md) */
    const val MIX_LAMBDA_MAX = 0.7
    const val MIX_K = 4.0
    private const val MIN_LP = -27.0
    /** ln probability given to a candidate the background cannot score */
    private const val OOV_LP = -20.0

    /** The factors of [cands] (folded) after [context]; [bgLp] = the background's ln P of each. Null when the store is empty or busy (no change). */
    fun factors(pm: PersonalModel, context: List<String>, cands: List<String>, bgLp: DoubleArray, pp: PersonalPredictParams): PersonalFactors? {
        val u = pm.userNext(context, cands, pp.lambdaMax, pp.k, pp.lambdaWords, pp.kWords) ?: return null
        val lam = u.lambda.coerceIn(0.0, 0.99)
        val lnF = DoubleArray(cands.size); val lifted = BooleanArray(cands.size)
        for (i in cands.indices) {
            val pb = exp(max(bgLp[i], MIN_LP))
            lnF[i] = ln((1 - lam) + lam * u.p[i] / pb)
            lifted[i] = lam > 0 && u.p[i] > 0
        }
        return PersonalFactors(lnF, lifted, u.level)
    }

    /** The store's candidates after [context]: its continuations (known words), or its most frequent words when it has none for the last word and [PersonalPredictParams.topWords] > 0. */
    fun candidates(pm: PersonalModel, context: List<String>, pp: PersonalPredictParams, top: () -> List<String> = { pm.topWords(pp.topWords) }): List<String> {
        val c = pm.continuations(context, pp.cands, knownOnly = true)
        return if (c.isEmpty() && pp.topWords > 0) top() else c
    }

    /**
     * A store word outside [lexicon] gets at least the probability a user-dictionary word of its frequency has (as for the personal weight), so that the
     * n-gram's unknown-word mass does not bury it. Changes [bg] in place.
     */
    fun raiseOwnWords(pm: PersonalModel, cands: List<String>, bg: DoubleArray, lexicon: Lexicon?) {
        if (lexicon == null) return
        for (i in cands.indices) {
            if (lexicon.indexOf(cands[i]) >= 0) continue
            val f = pm.userF(cands[i])
            if (f >= 1) bg[i] = max(bg[i], UserWords.lpOf(lexicon, f))
        }
    }

    /**
     * Next-word ranking without the model: candidates are the keyboard's own predictions [hb] (in its order), the store's continuations and the n-gram's
     * followers of the last words ([followers]); each is scored by ln P_bg ([lm], the bundled n-gram over the lexicon) plus ln f of the store ([pm] null or
     * [pp] null: the n-gram alone). [blocked]: offensive words if that is to be filtered. Best first, at most [n].
     */
    fun rankTable(context: List<String>, hb: List<HbCand>, followers: AssetFollowers?, lm: LanguageModel, lexicon: Lexicon?, pm: PersonalModel?,
                  pp: PersonalPredictParams?, blocked: (String) -> Boolean = { false }, n: Int = 3, top: (() -> List<String>)? = null,
                  /** when given, [0] is set to the number of candidates scored */ stats: IntArray? = null): List<TableRanked> {
        val keys = ArrayList<String>(); val hbRank = HashMap<String, Int>()
        fun add(w: String) { if (w.isNotEmpty() && !blocked(w) && w !in hbRank && w !in keys) keys.add(w) }
        for ((r, h) in hb.withIndex()) { val k = h.word.lowercase().replace('’', '\''); if (k.isEmpty() || blocked(k) || k in hbRank) continue; hbRank[k] = r; keys.add(k) }
        if (pm != null && pp != null) for (w in if (top != null) candidates(pm, context, pp, top) else candidates(pm, context, pp)) add(w)
        val ngram = Boundary.forNgram(context)   // a boundary marker: the n-gram reads its sentence start
        followers?.top(ngram, 15, 25)?.forEach { add(it) }
        stats?.set(0, keys.size)
        if (keys.isEmpty()) return emptyList()
        val bg = lm.score(ngram, keys)
        for (i in bg.indices) if (!bg[i].isFinite()) bg[i] = OOV_LP
        var f: PersonalFactors? = null
        if (pm != null && pp != null) { raiseOwnWords(pm, keys, bg, lexicon); f = factors(pm, context, keys, bg, pp) }
        val plain = keys.indices.sortedByDescending { bg[it] }.take(n).toSet()
        val out = keys.indices.map { i ->
            TableRanked(keys[i], bg[i] + (f?.lnF?.get(i) ?: 0.0), f?.lnF?.get(i) ?: 0.0, f?.lifted?.get(i) == true, f != null && i !in plain, hbRank[keys[i]] ?: -1, f?.logCode(i) ?: 0)
        }
        return out.sortedByDescending { it.score }.take(n)
    }

    /**
     * The rule of the strip without the model: the n-gram and store ranking replaces the keyboard's own predictions only when the store has followers of the
     * last word and one of its known words is among the best three (so never at a sentence start, where the store knows nothing: the keyboard's own
     * history is better there). Chosen offline on development writers against "only when the store changed the n-gram's best three" and "always".
     */
    fun replacesStrip(ranked: List<TableRanked>): Boolean = ranked.any { it.lifted }
}
