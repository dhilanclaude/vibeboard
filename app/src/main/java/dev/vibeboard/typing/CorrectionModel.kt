// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import dev.vibeboard.collect.SecureStore
import dev.vibeboard.collect.StorePayload
import java.util.Locale
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * The pure rules of learned corrections (see [LearnedCorrections]): which changes of a typed string count as a correction,
 * and how capitals are carried over. No Android, no state.
 */
object CorrectionRules {
    /** the key of a string: lower case, the typographic apostrophe as ' */
    fun norm(s: String): String = s.lowercase(Locale.ROOT).replace('’', '\'')

    private fun isWordChar(c: Char) = c.isLetter() || c == '\'' || c == '’' || c == '-'

    /** a word that can be one side of a pair: letters (at least two), apostrophes and hyphens, at most [MAX_LEN] characters */
    fun isWordish(s: String) = s.length in 2..MAX_LEN && s.all(::isWordChar) && s.count { it.isLetter() } >= 2

    /** letter edits a correction of a typed string with [letters] letters may make: none up to 2 letters, 1 for 3 to 4, 2 from 5 on */
    fun allowedEdits(letters: Int) = when { letters <= 2 -> 0; letters <= 4 -> 1; else -> 2 }

    /**
     * Whether [y] is a small edit of the typed string [x], the only kind of change that is learned: the same letters with apostrophes or hyphens
     * added or removed (dont / don't, its / it's), or at most [allowedEdits] letter edits (insert, delete, replace, swap of neighbours; teh / the).
     * Capitals do not count as edits, but a change of capitals only is not a correction here (that is learned capitals' job), and neither is
     * anything longer apart (good / great: a rephrase).
     */
    fun isSmallEdit(x: String, y: String): Boolean {
        if (!isWordish(x) || !isWordish(y)) return false
        if (norm(x) == norm(y)) return false
        val lx = norm(x).filter { it.isLetter() }
        val ly = norm(y).filter { it.isLetter() }
        if (lx == ly) return true
        val max = allowedEdits(lx.length)
        return max > 0 && distance(lx, ly, max) <= max
    }

    /** a pick that only completes what was typed (hel -> hello) is no correction */
    fun isCompletion(typed: String, picked: String) = picked.length > typed.length && norm(picked).startsWith(norm(typed))

    /** optimal string alignment distance (Damerau-Levenshtein with adjacent swaps); anything above [max] is returned as max + 1 */
    fun distance(a: String, b: String, max: Int): Int {
        if (kotlin.math.abs(a.length - b.length) > max) return max + 1
        val n = a.length; val m = b.length
        var pp = IntArray(m + 1); var p = IntArray(m + 1) { it }; var c = IntArray(m + 1)
        for (i in 1..n) {
            c[0] = i
            var rowMin = c[0]
            for (j in 1..m) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var v = min(min(p[j] + 1, c[j - 1] + 1), p[j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) v = min(v, pp[j - 2] + 1)
                c[j] = v
                rowMin = min(rowMin, v)
            }
            if (rowMin > max) return max + 1
            val t = pp; pp = p; p = c; c = t
        }
        return min(p[m], max + 1)
    }

    /**
     * The form of [y] that is stored for the typed string [x]: a capital at the start (a sentence start, or the keyboard's automatic capital) is not part of
     * the correction, and neither are all-capitals the typed string had too. Forms with capitals inside (iPhone, NASA) are kept as they are.
     */
    fun storedForm(x: String, y: String): String {
        val xl = x.filter { it.isLetter() }
        val yl = y.filter { it.isLetter() }
        if (yl.isEmpty()) return y
        if (xl.length >= 2 && xl.all { it.isUpperCase() } && yl.all { it.isUpperCase() }) return y.lowercase(Locale.ROOT)
        if (yl[0].isUpperCase() && yl.drop(1).none { it.isUpperCase() }) return y.replaceFirstChar { it.lowercaseChar() }
        return y
    }

    /** [stored] in the capitals of the typed string [typed]: all capitals, a capital first letter, or as stored */
    fun applyCase(typed: String, stored: String): String {
        val tl = typed.filter { it.isLetter() }
        if (tl.isEmpty()) return stored
        if (tl.length >= 2 && tl.all { it.isUpperCase() }) return stored.uppercase(Locale.ROOT)
        if (tl[0].isUpperCase()) return stored.replaceFirstChar { it.uppercaseChar() }
        return stored
    }

    const val MAX_LEN = 32
}

/**
 * The learned pairs: typed string X (the key, [CorrectionRules.norm]) -> word Y, with fading counts of "X was corrected to Y" and "X was typed and
 * left as it was (or ended as something else)", kept apart for the first word of a sentence or message ([START]) and every other position ([MID]).
 * A pair exists only from the user's first correction of X to Y on: typing X without a pair stores nothing.
 *
 * Fading: every count halves in [halfLifeHours] (default [HALF_LIFE_DAYS] days) of wall-clock time, so the share of corrections stays what it was,
 * and only the absolute evidence fades.
 *
 * Decisions ([decision]) per position bucket: see [Decision]; the thresholds are the constants below.
 * Persisted as text (gzip inside [SecureStore]): a header line, then one line per pair.
 */
class CorrectionModel(private val halfLifeHours: Double = HALF_LIFE_DAYS * 24.0) : StorePayload {
    class Pair internal constructor(val typed: String, val word: String) {
        internal val c = DoubleArray(2)
        internal val k = DoubleArray(2)
        internal var hour = 0L
        fun corrected(pos: Int) = c[pos]
        fun left(pos: Int) = k[pos]
        val correctedTotal get() = c[0] + c[1]
        val leftTotal get() = k[0] + k[1]
    }

    /** what the pair says for one position: [automatic] (replace the typed string), [offer] (show the word in the strip), and the decoder's prior in nats */
    class Decision(val pair: Pair, val automatic: Boolean, val offer: Boolean, val prior: Double)

    /** what an observation did to the pairs of its typed string (for the numbers-only counters) */
    enum class Effect { NONE, AGAINST, NEW_PAIR, CORRECTED, UNDONE }

    private val byKey = LinkedHashMap<String, ArrayList<Pair>>() // least recently used first
    private var changes = 0L

    private fun decay(p: Pair, hour: Long) {
        if (hour > p.hour) {
            if (halfLifeHours.isFinite() && halfLifeHours > 0) {
                val f = 0.5.pow((hour - p.hour) / halfLifeHours)
                for (i in 0..1) { p.c[i] *= f; p.k[i] *= f }
            }
            p.hour = hour
        }
    }

    /**
     * One finished occurrence of the typed string [typed] at position [pos], which ended as [outcome] (the typed string itself when it was left).
     * Every pair of [typed] gets one count: a correction if [outcome] is its word, [UNDO_WEIGHT] against it if it is [undoOf] (the word an automatic
     * correction had put there and the user restored the typed string), otherwise one against. [create]: [outcome] is the user's own correction of
     * [typed] (see [CorrectionRules.isSmallEdit]); without a pair for it, one is created with this first correction.
     */
    @Synchronized fun observe(typed: String, outcome: String, pos: Int, create: Boolean, undoOf: String?, hour: Long): Effect {
        val key = CorrectionRules.norm(typed)
        var list = byKey.remove(key)
        if (list == null) {
            if (!create) return Effect.NONE
            list = ArrayList()
        }
        val o = CorrectionRules.norm(outcome)
        val u = undoOf?.let { CorrectionRules.norm(it) }
        var effect = Effect.AGAINST
        var matched = false
        for (p in list) {
            decay(p, hour)
            val w = CorrectionRules.norm(p.word)
            when {
                w == o -> { p.c[pos] += 1.0; matched = true; effect = Effect.CORRECTED }
                w == u -> { p.k[pos] += UNDO_WEIGHT; if (effect == Effect.AGAINST) effect = Effect.UNDONE }
                else -> p.k[pos] += 1.0
            }
        }
        if (create && !matched) {
            val p = Pair(key, CorrectionRules.storedForm(typed, outcome))
            p.c[pos] = 1.0; p.hour = hour
            list.add(p)
            effect = Effect.NEW_PAIR
            if (list.size > MAX_WORDS_PER_KEY) list.remove(list.minByOrNull { it.correctedTotal - it.leftTotal * 0.25 })
        }
        list.removeAll { dead(it) }
        if (list.isNotEmpty()) byKey[key] = list
        while (byKey.size > MAX_PAIRS) byKey.remove(byKey.keys.first())
        changes++
        return effect
    }

    /** a pair with almost no evidence or no correction left, or one the user leaves alone nine times out of ten in every position */
    private fun dead(p: Pair): Boolean {
        val c = p.correctedTotal; val n = c + p.leftTotal
        if (n < MIN_MASS || c < MIN_MASS / 4) return true
        return n >= 8.0 && (0..1).all { b -> val nb = p.c[b] + p.k[b]; p.c[b] < 0.5 || (nb >= 8.0 && p.c[b] / nb < 0.1) }
    }

    /** The decision for the typed string [typed] at [pos] now, or null (no pair, or nothing worth offering). Of several words, the best for this position. */
    @Synchronized fun decision(typed: String, pos: Int, hour: Long): Decision? {
        val list = byKey[CorrectionRules.norm(typed)] ?: return null
        var best: Decision? = null
        for (p in list) {
            val d = decide(p, pos, hour)
            if (!d.automatic && !d.offer) continue
            if (best == null || (d.automatic && !best.automatic) || (d.automatic == best.automatic && d.prior > best.prior)) best = d
        }
        return best
    }

    private fun decide(p: Pair, pos: Int, hour: Long): Decision {
        // read with fading to now, without changing what is stored
        val f = if (hour > p.hour && halfLifeHours.isFinite() && halfLifeHours > 0) 0.5.pow((hour - p.hour) / halfLifeHours) else 1.0
        val c = p.correctedTotal * f; val k = p.leftTotal * f
        val cb = p.c[pos] * f; val kb = p.k[pos] * f
        val own = cb + kb >= BUCKET_OWN
        val share = share(c, k); val shareB = share(cb, kb)
        val automatic = if (own) cb >= MIN_CORRECTIONS && shareB >= AUTO_SHARE
            else c >= MIN_CORRECTIONS && share >= AUTO_SHARE && cb >= MIN_BUCKET_CORRECTIONS && shareB >= FALLBACK_BUCKET_SHARE
        val used = if (own) shareB else share
        val offer = !automatic && c >= OFFER_MIN && used >= OFFER_SHARE
        val rho = used.coerceIn(0.05, 0.95)
        return Decision(p, automatic, offer, ln(rho / (1 - rho)))
    }

    private fun share(c: Double, k: Double) = if (c + k <= 0.0) 0.0 else c / (c + k)

    /** every pair, most recently used first (settings list) */
    @Synchronized fun pairs(): List<Pair> = byKey.values.reversed().flatten()

    @Synchronized fun pairCount(): Int = byKey.values.sumOf { it.size }

    /** pairs that are applied automatically in at least one position now */
    @Synchronized fun automaticCount(hour: Long): Int = byKey.values.sumOf { l -> l.count { p -> decide(p, START, hour).automatic || decide(p, MID, hour).automatic } }

    /** forgets one pair ("Forget" in the list); true if it existed */
    @Synchronized fun forget(typed: String, word: String): Boolean {
        val key = CorrectionRules.norm(typed)
        val list = byKey[key] ?: return false
        val removed = list.removeAll { it.word == word }
        if (list.isEmpty()) byKey.remove(key)
        if (removed) changes++
        return removed
    }

    @Synchronized fun isEmpty() = byKey.isEmpty()

    override fun changeCount() = changes

    @Synchronized override fun clear() { byKey.clear(); changes++ }

    @Synchronized override fun encode(): ByteArray {
        val sb = StringBuilder(HEADER).append('\n')
        for ((key, list) in byKey) for (p in list) {
            sb.append(key).append('\t').append(p.word)
            for (v in doubleArrayOf(p.c[START], p.k[START], p.c[MID], p.k[MID])) sb.append('\t').append(String.format(Locale.ROOT, "%.4f", v))
            sb.append('\t').append(p.hour).append('\n')
        }
        return SecureStore.gzip(sb.toString().toByteArray(Charsets.UTF_8))
    }

    /** what was stored before everything in memory: pairs unknown here are added (older first), counts of a pair known here are added to it */
    @Synchronized override fun mergeOlder(bytes: ByteArray): Boolean {
        val lines = try { String(SecureStore.gunzip(bytes), Charsets.UTF_8).split('\n') } catch (_: Exception) { return false }
        if (lines.firstOrNull() != HEADER) return false
        val disk = LinkedHashMap<String, ArrayList<Pair>>()
        for (line in lines.drop(1)) {
            val f = line.split('\t')
            if (f.size != 7) continue
            val v = f.subList(2, 6).map { it.toDoubleOrNull() ?: return@map Double.NaN }
            val hour = f[6].toLongOrNull() ?: continue
            if (v.any { it.isNaN() || it < 0 } || !CorrectionRules.isWordish(f[0]) || !CorrectionRules.isWordish(f[1])) continue
            val p = Pair(f[0], f[1]); p.c[START] = v[0]; p.k[START] = v[1]; p.c[MID] = v[2]; p.k[MID] = v[3]; p.hour = hour
            disk.getOrPut(f[0]) { ArrayList() }.add(p)
        }
        val merged = LinkedHashMap<String, ArrayList<Pair>>()
        for ((key, l) in disk) if (key !in byKey) merged[key] = l
        for ((key, l) in byKey) {
            disk[key]?.let { old ->
                for (o in old) {
                    val mine = l.firstOrNull { it.word == o.word }
                    if (mine == null) { l.add(0, o); continue }
                    val h = max(mine.hour, o.hour)
                    decay(mine, h); decay(o, h)
                    for (i in 0..1) { mine.c[i] += o.c[i]; mine.k[i] += o.k[i] }
                }
            }
            merged[key] = l
        }
        byKey.clear(); byKey.putAll(merged)
        while (byKey.size > MAX_PAIRS) byKey.remove(byKey.keys.first())
        changes++ // an import (backup copy, backup file) has to be saved
        return true
    }

    /** the backup copy and the backup file carry the same text as the store's file */
    override fun encodeForTransport(): ByteArray = encode()

    companion object {
        const val START = 0
        const val MID = 1
        const val HALF_LIFE_DAYS = 90.0
        /** "at least 3 corrections": 2.5 lets fading take half a correction (about 70 days for a pair corrected three times and not typed since) */
        const val MIN_CORRECTIONS = 2.5
        /** "corrected at least three times out of four since the first correction" */
        const val AUTO_SHARE = 0.75
        /** a position bucket with this much evidence (3 uses, less fading) decides alone; with less, the pooled counts decide (see [decide]) */
        const val BUCKET_OWN = 2.5
        /** with the pooled counts deciding, the user must have corrected the pair at least once in this position ... */
        const val MIN_BUCKET_CORRECTIONS = 0.75
        /** ... and the position's own share must not contradict (at most as many "left" as corrections) */
        const val FALLBACK_BUCKET_SHARE = 0.5
        /** offered in the strip: at least one correction, and corrected at least one time in four */
        const val OFFER_MIN = 0.75
        const val OFFER_SHARE = 0.25
        /**
         * restoring the typed string after the pair (or the keyboard) replaced it: counts as three "left". A new pair (3 corrections) is off after one
         * undo; for someone who means the typed word one time in five, about one such use in six is replaced wrongly in the long run (two would give one in three)
         */
        const val UNDO_WEIGHT = 3.0
        const val MIN_MASS = 0.2
        const val MAX_PAIRS = 1000
        const val MAX_WORDS_PER_KEY = 3
        private const val HEADER = "VBCORR1"
    }
}
