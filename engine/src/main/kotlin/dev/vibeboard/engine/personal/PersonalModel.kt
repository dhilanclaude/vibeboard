// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.personal

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.concurrent.locks.ReentrantReadWriteLock
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

/** The numbers of the personal store. Defaults are the operating point of the offline evaluation (docs/engine-decoder.md, section on the personal store). */
class PersonalParams(
    /** half-life of a count in kept words (the store's clock ticks once per kept word); infinity: no fading */
    val halfLifeWords: Double = 30_000.0,
    /** bounds of the personal weight (a factor on the background probability) */
    val cap: Double = 50.0,
    val floor: Double = 0.5,
    /** multiplier of Witten-Bell's weight of the lower level (1 = Witten-Bell as it is; more = more trust in the background) */
    val prior: Double = 1.0,
    /** pseudo-counts added to the weight of the lower level: [pseudoWords] at the word level (in words), [pseudoContext] at the pair and triple levels; they keep the weight near 1 until the user has typed enough */
    val pseudoWords: Double = 3000.0,
    val pseudoContext: Double = 3.0,
    /** a pair or triple used once is dropped at compaction when its last use is older than this */
    val oneOffDays: Int = 7,
    /** entries whose faded count fell below these are dropped at compaction */
    val minNgram: Double = 0.05,
    val minWord: Double = 0.02,
    /** the unordered delta buckets kept for "forget the last hour / day" */
    val bucketHours: Int = 25,
    val maxWords: Int = 500_000,
    /** a use that looks like a slip ([SlipEvidence]) counts 1 / [slipDivisor] of an ordinary use towards a word being known (two ordinary uses are needed) */
    val slipDivisor: Int = 2,
    /** a word the user changed or deleted more than this share of its kept uses stops being known (0.5: fixed twice after being kept twice) */
    val fixShare: Double = 0.5,
)

/**
 * The personal language store in memory: case-folded words with fading counts, and the word pairs and triples the user kept, plus unordered hourly delta
 * buckets for forgetting by time. It holds no order of words beyond the pairs and triples themselves and no time finer than the hour.
 *
 * Counts fade on a word clock: every kept word adds 2^((clock - base) / H) to the entries it touches, so the effective count of an entry is
 * stored / 2^((clock - base) / H) and no entry is ever rewritten for fading; [compact] rebases. Contexts carry the sum and the number of their followers
 * (Witten-Bell). One thread writes (the store's); readers ([lnWeights], [continuations], [userF]) never wait: they take the read lock with tryLock and
 * return null / nothing when a write is in progress.
 *
 * Starts ([Boundary]): for the first word after a boundary the store also counts (boundary type, word) and (word before the boundary, boundary type, word),
 * under the same rules as pairs and triples (fading, one-offs dropped, hourly buckets, removed with their words). A context that ends in a boundary marker
 * reads these as its pair and triple levels. Boundary types are not words: they add nothing to the word counts, the decoder's words or [topWords].
 */
class PersonalModel(@Volatile var params: PersonalParams = PersonalParams()) {
    private val lock = ReentrantReadWriteLock()
    private val t = EntryTable()
    private val words = ArrayList<String?>()
    private val ids = HashMap<String, Int>()
    private val free = ArrayDeque<Int>()
    private var clock = 0L
    private var base = 0L
    private var total = 0.0
    private var nWords = 0
    private var nPairs = 0
    private var nTriples = 0
    /** start entries (boundary, word) and (word before, boundary, word) */
    private var nStarts = 0
    /** context key (word key, pair key or boundary context key) -> follower word ids */
    private val followers = HashMap<Long, IntBag>()
    /** hour (since 1970) -> entry key -> (scaled amount, uses) added in that hour; no order inside */
    private val buckets = HashMap<Long, HashMap<Long, DoubleArray>>()
    @Volatile private var changes = 0L
    /** readers that found the store busy (for the logs) */
    @Volatile var busyReads = 0L; private set

    private class IntBag { var a = IntArray(4); var n = 0; fun add(v: Int) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = v } }

    private fun scale(): Double { val h = params.halfLifeWords; return if (h.isInfinite() || h <= 0) 1.0 else 2.0.pow((clock - base) / h) }

    private fun cntOf(key: Long): Double { val s = t.find(key); return if (s >= 0) t.cnt[s] else 0.0 }

    fun changeCount() = changes

    private inline fun <T> read(block: () -> T): T? {
        val l = lock.readLock()
        if (!l.tryLock()) { busyReads++; return null }
        try { return block() } finally { l.unlock() }
    }
    private inline fun <T> write(block: () -> T): T { val l = lock.writeLock(); l.lock(); try { return block() } finally { l.unlock() } }
    private inline fun <T> readBlocking(block: () -> T): T { val l = lock.readLock(); l.lock(); try { return block() } finally { l.unlock() } }

    private fun idOf(w: String, create: Boolean): Int? {
        ids[w]?.let { return it }
        if (!create || ids.size >= params.maxWords) return null
        val id = free.removeFirstOrNull() ?: words.size.also { words.add(null) }
        words[id] = w; ids[w] = id
        return id
    }

    private fun add(key: Long, amt: Double, day: Int, suspect: Boolean = false): Boolean {
        note(key)
        val s = t.getOrAdd(key)
        val u = t.uses[s]
        val fresh = nUses(u) == 0
        t.cnt[s] += amt; t.day[s] = day
        t.uses[s] = pack(min(nUses(u) + 1, MAX_USES), min(nSusp(u) + (if (suspect) 1 else 0), 63), nFix(u), vouched(u), imported(u))
        return fresh
    }

    private fun touch(hour: Long, key: Long, amt: Double) {
        journalTouches?.add(Touch(hour, key, amt))
        val b = buckets.getOrPut(hour) { HashMap() }.getOrPut(key) { DoubleArray(2) }
        b[0] += amt; b[1] += 1.0
    }

    /**
     * One kept word [w] (folded, see [PersonalFilter]) after [c1] (the word before it) and [c2] (the one before that), in [hour] (hours since 1970).
     * [boundary] >= 0: [w] is the first word after a boundary of that type ([Boundary]) and [before] (folded, or null) the word before the boundary: the
     * start entries are counted too. True if the word just became known (its second kept use: see [KNOWN_USES]).
     */
    fun observe(w: String, c1: String?, c2: String?, hour: Long, boundary: Int = -1, before: String? = null, suspect: Boolean = false): Boolean = write {
        clock++
        if (!params.halfLifeWords.isInfinite() && (clock - base) / params.halfLifeWords > 40) rebase()
        val amt = scale()
        val day = (hour / 24).toInt()
        val a = idOf(w, true) ?: return@write false
        val handle = isHandle(w)
        val s0 = t.find(wordKey(a)); val wasKnown = s0 >= 0 && knownSlot(s0)
        val fresh = add(wordKey(a), amt, day, suspect)
        val becameKnown = !wasKnown && knownSlot(t.find(wordKey(a)))
        if (fresh && !handle) nWords++
        if (!handle) total += amt   // a handle is its own class: it is not part of the words' mass
        touch(hour, wordKey(a), amt)
        if (c1 != null && !handle && !isHandle(c1)) idOf(c1, true)?.let { b ->   // a handle has no context and is no context
            if (t.find(wordKey(b)) < 0) return@let   // the previous word is not in the store (removed a moment ago): no pair
            val pk = pairKey(b, a)
            val newPair = add(pk, amt, day)
            val cs = t.find(wordKey(b))
            if (newPair) { nPairs++; t.types[cs]++; followers.getOrPut(wordKey(b)) { IntBag() }.add(a) }
            t.tot[cs] += amt
            touch(hour, pk, amt)
            if (c2 != null) ids[c2]?.let { c ->
                val ck = pairKey(c, b)
                if (t.find(ck) < 0) return@let     // the triple's context pair is not stored: no triple
                val tk = tripleKey(c, b, a)
                val newTriple = add(tk, amt, day)
                val ps = t.find(ck)
                if (newTriple) { nTriples++; t.types[ps]++; followers.getOrPut(ck) { IntBag() }.add(a) }
                t.tot[ps] += amt
                touch(hour, tk, amt)
            }
        }
        if (boundary in 0 until Boundary.COUNT) {
            // the first word after a boundary: (boundary, word), and (word before, boundary, word) when the word before is in the store
            val sk = startKey(boundary, a)
            val newStart = add(sk, amt, day)
            val ck = bCtxKey(boundary)
            val cs = t.getOrAdd(ck)
            if (newStart) { nStarts++; t.types[cs]++; followers.getOrPut(ck) { IntBag() }.add(a) }
            t.tot[cs] += amt
            touch(hour, sk, amt)
            if (before != null) ids[before]?.let { p ->
                if (t.find(wordKey(p)) < 0) return@let
                val sk2 = startKey2(p, boundary, a)
                val new2 = add(sk2, amt, day)
                val ck2 = bCtxKey2(p, boundary)
                val cs2 = t.getOrAdd(ck2)
                if (new2) { nStarts++; t.types[cs2]++; followers.getOrPut(ck2) { IntBag() }.add(a) }
                t.tot[cs2] += amt
                touch(hour, sk2, amt)
            }
        }
        dropOldBuckets(hour)
        changes++
        becameKnown
    }

    // ---- a restore that can be taken back

    internal class Prior(val cnt: Double, val day: Int, val uses: Int)
    internal class Touch(val hour: Long, val key: Long, val amt: Double)

    /** What [observeRestored] changed, for [takeBack]. */
    class Restore internal constructor(/** the folded word */ val word: String, internal val prior: Map<Long, Prior?>, internal val touches: List<Touch>, internal val changesAfter: Long)

    /** while [observeRestored] runs: the entries it changes, with their values before (null: the entry did not exist), and the hourly amounts it added */
    private var journal: HashMap<Long, Prior?>? = null
    private var journalTouches: ArrayList<Touch>? = null
    private var journalBroken = false

    private fun note(key: Long) {
        val j = journal ?: return
        if (j.containsKey(key)) return
        val s = t.find(key)
        j[key] = if (s >= 0) Prior(t.cnt[s], t.day[s], t.uses[s]) else null
    }

    /**
     * The word [w] the user restored (rejected its correction): [observe] and [markKnown] as one step, which [takeBack] can undo while nothing else has
     * changed the store. Returns whether it became known (as [observe] or [markKnown] would), and the undo.
     */
    fun observeRestored(w: String, c1: String?, c2: String?, hour: Long, boundary: Int = -1, before: String? = null): Pair<Boolean, Restore> = write {
        journal = HashMap(); journalTouches = ArrayList(); journalBroken = false
        try {
            val known = observe(w, c1, c2, hour, boundary, before) or markKnown(w)
            known to Restore(w, HashMap(journal!!), ArrayList(journalTouches!!), if (journalBroken) -1L else changes)
        } finally { journal = null; journalTouches = null }
    }

    /**
     * Takes back the restore [r] (the user deleted the restored word right away): every entry it changed has its values from before, one it created is gone
     * (with its pairs and triples), the hourly amounts are taken out. False, and nothing done, when the store has changed since.
     */
    fun takeBack(r: Restore): Boolean = write {
        if (r.changesAfter < 0 || changes != r.changesAfter) return@write false
        for ((key, p) in r.prior) {
            if (p == null) t.remove(key)
            else { val s = t.getOrAdd(key); t.cnt[s] = p.cnt; t.day[s] = p.day; t.uses[s] = p.uses }
        }
        for (x in r.touches) {
            val b = buckets[x.hour] ?: continue
            val d = b[x.key] ?: continue
            d[0] -= x.amt; d[1] -= 1.0
            if (d[1] <= 0.0) b.remove(x.key)
            if (b.isEmpty()) buckets.remove(x.hour)
        }
        cleanUp()
        changes++
        true
    }

    private fun dropOldBuckets(nowHour: Long) {
        if (buckets.size <= params.bucketHours) return
        buckets.keys.filter { it <= nowHour - params.bucketHours }.forEach { buckets.remove(it) }
    }

    /**
     * ln of the personal weight of each candidate after [context] (folded words, oldest first; the last two are used): Witten-Bell smoothed personal
     * probability over the background, divided by the background, bounded by [PersonalParams.floor] and [PersonalParams.cap], normalized so that the
     * background mass of the candidates is unchanged, bounded again. [bgLp]: ln P(candidate | context) of the background; [bgUniLp]: its ln unigram
     * probability. [contributed], when given, is set for the candidates the store has counts for. Null when the store is empty or busy (weight 1).
     */
    fun lnWeights(context: List<String>, cands: List<String>, bgLp: DoubleArray, bgUniLp: DoubleArray, contributed: BooleanArray? = null): DoubleArray? = read {
        if (total <= 0.0 || cands.isEmpty()) return@read null
        val p = params
        val s = scale(); val k = p.prior
        val n0 = total / s; val t0 = nWords.toDouble(); val l0 = k * t0 + p.pseudoWords
        val cx = Ctx(context)
        var cv = 0.0; var tv = 0.0; var cuv = 0.0; var tuv = 0.0
        if (cx.vKey >= 0) { val sl = t.find(cx.vKey); if (sl >= 0) { cv = t.tot[sl] / s; tv = t.types[sl].toDouble() } }
        if (cx.uvKey >= 0) { val sl = t.find(cx.uvKey); if (sl >= 0) { cuv = t.tot[sl] / s; tuv = t.types[sl].toDouble() } }
        val w = DoubleArray(cands.size)
        val pb = DoubleArray(cands.size)
        for (i in cands.indices) {
            pb[i] = exp(max(bgLp[i], MIN_LP))
            val pb0 = exp(max(bgUniLp[i], MIN_LP))
            // a word counts from its second kept use (or a restore), like its known-word status: one unnoticed typo gets no weight
            val id = ids[cands[i]]?.takeIf { x -> t.find(wordKey(x)).let { s0 -> s0 >= 0 && knownSlot(s0) } }
            val c0 = if (id != null) cntOf(wordKey(id)) / s else 0.0
            contributed?.set(i, c0 > 0.0)
            var pr = pb[i] * ((c0 + l0 * pb0) / (n0 + l0)) / pb0
            if (tv > 0) { val c1 = if (id != null) cntOf(cx.entV(id)) / s else 0.0; val l1 = k * tv + p.pseudoContext; pr = (c1 + l1 * pr) / (cv + l1) }
            if (tuv > 0) { val c2 = if (id != null) cntOf(cx.entUV(id)) / s else 0.0; val l2 = k * tuv + p.pseudoContext; pr = (c2 + l2 * pr) / (cuv + l2) }
            w[i] = (pr / pb[i]).coerceIn(p.floor, p.cap)
        }
        var sb = 0.0; var sw = 0.0
        for (i in cands.indices) { sb += pb[i]; sw += pb[i] * w[i] }
        val z = if (sb > 0 && sw > 0) sw / sb else 1.0
        DoubleArray(cands.size) { ln((w[it] / z).coerceIn(p.floor, p.cap)) }
    }

    /**
     * The words the user continued [context] with most (triple followers of the last two words first, then pair followers of the last word), at most [n].
     * [knownOnly]: only words the store knows (kept at least [KNOWN_USES] times), as the personal next-word predictions require.
     */
    fun continuations(context: List<String>, n: Int, knownOnly: Boolean = false): List<String> = read {
        val out = LinkedHashSet<String>()
        val cx = Ctx(context)
        if (cx.vKey < 0) return@read emptyList<String>()
        fun take(ctx: Long, key: (Int) -> Long) {
            val bag = followers[ctx] ?: return
            val ranked = (0 until bag.n).map { bag.a[it] }.filter { t.find(key(it)) >= 0 && (!knownOnly || isKnownId(it)) }.sortedByDescending { cntOf(key(it)) }
            for (x in ranked) { if (out.size >= n) return; words.getOrNull(x)?.let { out.add(it) } }
        }
        if (cx.uvKey >= 0) take(cx.uvKey) { cx.entUV(it) }
        take(cx.vKey) { cx.entV(it) }
        out.toList()
    } ?: emptyList()

    /** known (protected as typed, in the user-word trie, weighed by the decoder): see [knownSlot]; caller holds the lock */
    private fun knownSlot(s: Int): Boolean = isKnownUses(t.uses[s])

    private fun isKnownUses(u: Int): Boolean { val n = nUses(u); val p = params; val sus = min(nSusp(u), n); return vouched(u) || (n >= KNOWN_USES && p.slipDivisor * (n - sus) + sus >= p.slipDivisor * KNOWN_USES && nFix(u) <= n * p.fixShare) }

    /** One word entry of the store, for the data screen, the counters and the one-time clean-up (never exported with its text). */
    class WordInfo(val uses: Int, val suspect: Int, val fixes: Int, val vouched: Boolean, val known: Boolean, val f: Int, val imported: Boolean = false)

    /** Every word entry (not handles) with its evidence; a background thread (waits for a write to finish). */
    fun forEachEntry(includeImported: Boolean = false, sink: (String, WordInfo) -> Unit) {
        val list = readBlocking {
            val sc = scale()
            ArrayList<Pair<String, WordInfo>>(nWords).also { l -> for ((w, id) in ids) { if (isHandle(w)) continue; val sl = t.find(wordKey(id)); if (sl >= 0) { val u = t.uses[sl]; if (imported(u) && !includeImported) continue; l.add(w to WordInfo(nUses(u), nSusp(u), nFix(u), vouched(u), isKnownUses(u), fOf(t.cnt[sl] / sc), imported(u))) } } }
        }
        for ((w, i) in list) sink(w, i)
    }

    private fun isKnownId(id: Int): Boolean { val s = t.find(wordKey(id)); return s >= 0 && knownSlot(s) }

    /**
     * The two context levels of [context] (oldest first): [vKey] the last token's context key, [uvKey] the last two tokens' (-1: none), and the entry key
     * of a follower at each level. A word context reads pairs and triples; a context that ends in a boundary marker reads the start entries.
     */
    private inner class Ctx(context: List<String>) {
        var vKey = -1L; private set
        var uvKey = -1L; private set
        private var v = -1; private var u = -1; private var b = -1
        init {
            val last = context.lastOrNull()
            if (last != null) {
                b = Boundary.typeOf(last)
                val prev = if (context.size >= 2) context[context.size - 2] else null
                if (b >= 0) {
                    vKey = bCtxKey(b)
                    if (prev != null && Boundary.typeOf(prev) < 0) ids[prev]?.let { u = it; uvKey = bCtxKey2(it, b) }
                } else ids[last]?.let { x ->
                    v = x; vKey = wordKey(x)
                    if (prev != null) ids[prev]?.let { u = it; uvKey = pairKey(it, x) }
                }
            }
        }
        fun entV(id: Int): Long = if (b >= 0) startKey(b, id) else pairKey(v, id)
        fun entUV(id: Int): Long = if (b >= 0) startKey2(u, b, id) else tripleKey(u, v, id)
    }

    /** The store's own next-word estimate of a list of candidates ([userNext]). */
    class UserNext(val lambda: Double, val p: DoubleArray, val level: Int, /** faded count of the last word as a context and the number of its different followers (0: none) */ val c: Double = 0.0, val t: Double = 0.0)

    /**
     * For the next-word predictions (dev.vibeboard.engine.predict.PersonalPredict): P_user(w | context) of each candidate (folded) after [context]
     * (folded words, oldest first; the last two are used), Witten-Bell within the store over triples, pairs and words, from the words the store KNOWS
     * only (any other word gets 0: a word kept once is never lifted); and lambda, the share of the store next to the background:
     * [lambdaMax] * c / (c + [k]) where c is the faded count of the last word as a context (with [kPerType]: c / (c + [k] t), t the number of different words that followed it, the Witten-Bell form: a context the user always continues the same way gets a large share, one with many different followers a small one), or, with no such count, [lambdaWords] * N / (N + [kWords])
     * (N = faded kept words). [UserNext.level]: 2 the pair before has followers, 1 the last word has, 0 words only. Null when the store is empty or busy.
     */
    fun userNext(context: List<String>, cands: List<String>, lambdaMax: Double, k: Double, lambdaWords: Double, kWords: Double, kPerType: Boolean = false): UserNext? = read {
        if (total <= 0.0 || cands.isEmpty()) return@read null
        val s = scale()
        val n0 = total / s
        val cx = Ctx(context)
        var cv = 0.0; var tv = 0.0; var cuv = 0.0; var tuv = 0.0
        if (cx.vKey >= 0) { val sl = t.find(cx.vKey); if (sl >= 0) { cv = t.tot[sl] / s; tv = t.types[sl].toDouble() } }
        if (cx.uvKey >= 0) { val sl = t.find(cx.uvKey); if (sl >= 0) { cuv = t.tot[sl] / s; tuv = t.types[sl].toDouble() } }
        val p = DoubleArray(cands.size)
        for (i in cands.indices) {
            val id = ids[cands[i]]?.takeIf { isKnownId(it) } ?: continue
            var pr = cntOf(wordKey(id)) / s / n0
            if (cv > 0 && tv > 0) pr = (cntOf(cx.entV(id)) / s + tv * pr) / (cv + tv)
            if (cuv > 0 && tuv > 0) pr = (cntOf(cx.entUV(id)) / s + tuv * pr) / (cuv + tuv)
            p[i] = pr
        }
        val lambda = if (cv > 0) lambdaMax * cv / (cv + k * (if (kPerType) maxOf(1.0, tv) else 1.0)) else if (kWords >= 0) lambdaWords * n0 / (n0 + kWords) else 0.0
        UserNext(lambda, p, if (cuv > 0) 2 else if (cv > 0) 1 else 0, cv, tv)
    }

    /** The [n] known words with the highest faded counts (most first). Scans the store: callers cache it by [changeCount]. Empty when busy. */
    fun topWords(n: Int): List<String> = read {
        val s = scale()
        val l = ArrayList<Pair<String, Double>>()
        for ((w, id) in ids) { if (isHandle(w)) continue; val sl = t.find(wordKey(id)); if (sl >= 0 && knownSlot(sl)) l.add(w to t.cnt[sl] / s) }
        l.sortedByDescending { it.second }.take(n).map { it.first }
    } ?: emptyList()

    /** The stored frequency (on the scale of the keyboard's user dictionaries, 100..140) of a word the store KNOWS (kept twice, or restored by the user), -1 otherwise (or busy). A word kept once is counted but not known: a single unnoticed typo must not become protected. */
    fun userF(w: String): Int = read { ids[w]?.let { id -> val s = t.find(wordKey(id)); if (s >= 0 && knownSlot(s)) fOf(t.cnt[s] / scale()) else -1 } ?: -1 } ?: -1

    private fun fOf(c: Double): Int = (100 + 10 * ln(1 + max(0.0, c)) / ln(2.0)).roundToInt().coerceIn(100, 140)

    /** The user restored [w] explicitly (rejected a correction of it): it is known at once. True if that changed something. */
    fun markKnown(w: String): Boolean = write {
        val id = ids[w] ?: return@write false
        val s = t.find(wordKey(id))
        if (s < 0 || vouched(t.uses[s])) return@write false
        note(wordKey(id))
        val was = knownSlot(s)
        t.uses[s] = pack(max(nUses(t.uses[s]), KNOWN_USES), 0, 0, true, imported(t.uses[s]))   // the user vouched for it: restore, "add to my words", "keep" in the clean-up
        changes++
        !was
    }

    /**
     * The user changed or deleted [w] (a committed word, edited by hand or replaced from the suggestion strip): one fix against it (at most 15). A word the user
     * fixed more often than it was kept stops being known ([knownSlot]); a word the user vouched for never does. True if the word is in the store and became unknown by it.
     */
    fun noteFixed(w: String): Boolean = write {
        val id = ids[w] ?: return@write false
        val s = t.find(wordKey(id))
        if (s < 0 || vouched(t.uses[s])) return@write false
        val was = knownSlot(s)
        t.uses[s] = pack(nUses(t.uses[s]), nSusp(t.uses[s]), min(nFix(t.uses[s]) + 1, 15), false, imported(t.uses[s]))
        changes++
        was && !knownSlot(s)
    }

    /**
     * The store's entry for [w] as numbers, for the fix log (never exported with the word): [kept uses (capped at 15), fixes against it, status], status 0 kept fewer than twice,
     * 1 known, 2 doubted (kept twice or more, not known), 3 vouched; null: no entry (or busy).
     */
    fun entryOf(w: String): IntArray? = read { ids[w]?.let { id -> t.find(wordKey(id)).takeIf { it >= 0 }?.let { s ->
        val u = t.uses[s]
        intArrayOf(min(nUses(u), 15), nFix(u), if (vouched(u)) 3 else if (knownSlot(s)) 1 else if (nUses(u) >= KNOWN_USES) 2 else 0)
    } } }

    /** The store has [w] and kept it at least twice, but its evidence is against it (slip-like, or fixed by hand more often than kept): it is not known. */
    fun doubts(w: String): Boolean = read { ids[w]?.let { id -> val s = t.find(wordKey(id)); s >= 0 && nUses(t.uses[s]) >= KNOWN_USES && !knownSlot(s) } ?: false } ?: false

    /** Every word with its frequency as [userF] gives it (a background thread; waits for a write to finish). */
    fun forEachWord(sink: (String, Int) -> Unit) {
        val list = readBlocking {
            val s = scale()
            ArrayList<Pair<String, Int>>(nWords).also { l -> for ((w, id) in ids) { if (isHandle(w)) continue; val sl = t.find(wordKey(id)); if (sl >= 0 && knownSlot(sl)) l.add(w to fOf(t.cnt[sl] / s)) } }
        }
        for ((w, f) in list) sink(w, f)
    }


    /**
     * Handles (a username typed after "@", see dev.vibeboard.typing.Handles in the app) are kept as their own class: entries named "@" + the handle, counted
     * and faded like words and known from the second use, but without pairs or triples, outside the words' mass, and never given out by the readers of words
     * ([forEachWord], [topWords], [continuations], [userNext], [lnWeights]). Every handle the store KNOWS with its frequency (without the "@"), as [userF].
     */
    fun forEachHandle(sink: (String, Int) -> Unit) = forEachHandle(HANDLE_PREFIX[0], sink)

    /** The same for the tokens that start with [kind]: "@" (handles) or "#" (hashtags, channel names): each kind its own class, never mixed. */
    fun forEachHandle(kind: Char, sink: (String, Int) -> Unit) {
        val list = readBlocking {
            val s = scale()
            ArrayList<Pair<String, Int>>().also { l -> for ((w, id) in ids) { if (!isHandle(w) || w[0] != kind) continue; val sl = t.find(wordKey(id)); if (sl >= 0 && knownSlot(sl)) l.add(w.substring(1) to fOf(t.cnt[sl] / s)) } }
        }
        for ((w, f) in list) sink(w, f)
    }

    /**
     * Every token of the class [kind] that the store holds, known or not, with its frequency and whether it is known: a token typed once is stored (and in every copy of the store) but not known yet.
     * Only for the list on the data screen, which must show everything that is stored so that it can be forgotten; whatever acts on tokens (offers, corrections) reads [forEachHandle], known ones only.
     */
    fun forEachToken(kind: Char, sink: (String, Int, Boolean) -> Unit) {
        val list = readBlocking {
            val s = scale()
            ArrayList<Triple<String, Int, Boolean>>().also { l -> for ((w, id) in ids) { if (!isHandle(w) || w[0] != kind) continue; val sl = t.find(wordKey(id)); if (sl >= 0) l.add(Triple(w.substring(1), fOf(t.cnt[sl] / s), knownSlot(sl))) } }
        }
        for ((w, f, k) in list) sink(w, f, k)
    }

    /** how many times the handle [name] (without the "@") was kept, known or not (0: never) */
    fun handleUses(name: String): Int = handleUses(HANDLE_PREFIX[0], name)

    /** how many times the token [kind] + [name] was kept (see [forEachHandle]) */
    fun handleUses(kind: Char, name: String): Int = readBlocking { ids[kind + name]?.let { id -> val s = t.find(wordKey(id)); if (s >= 0) nUses(t.uses[s]) else 0 } ?: 0 }
    /** whether the token [kind] + [name] is known exactly like a word: kept twice (slip-like uses count half) or restored, and not fixed by hand more often than kept ([knownSlot]); a single use is not enough */
    fun handleKnown(kind: Char, name: String): Boolean = readBlocking { ids[kind + name]?.let { id -> val s = t.find(wordKey(id)); s >= 0 && knownSlot(s) } ?: false }
    /** the faded count of [w] after [c1] (and [c2] before that); 0 if not stored */
    fun countOf(w: String, c1: String? = null, c2: String? = null): Double = readBlocking {
        val a = ids[w] ?: return@readBlocking 0.0
        val key = if (c1 == null) wordKey(a) else { val b = ids[c1] ?: return@readBlocking 0.0; if (c2 == null) pairKey(b, a) else tripleKey(ids[c2] ?: return@readBlocking 0.0, b, a) }
        cntOf(key) / scale()
    }

    /** the hours that have a delta bucket (tests) */
    fun bucketHours(): Set<Long> = readBlocking { buckets.keys.toSet() }

    /** [starts]: the start entries ((boundary, word) and (word before, boundary, word)) */
    class Counts(val words: Int, val pairs: Int, val triples: Int, val starts: Int = 0)
    fun counts(): Counts = readBlocking { Counts(nWords, nPairs, nTriples, nStarts) }

    /** the faded count of [w] as the first word after [boundary] (and after [before] before that boundary); 0 if not stored */
    fun startCountOf(w: String, boundary: Int, before: String? = null): Double = readBlocking {
        val a = ids[w] ?: return@readBlocking 0.0
        val key = if (before == null) startKey(boundary, a) else startKey2(ids[before] ?: return@readBlocking 0.0, boundary, a)
        cntOf(key) / scale()
    }

    fun isEmpty(): Boolean = readBlocking { nWords == 0 }

    /** Forgets what was added in the hours from [hour] on (the buckets of those hours are subtracted exactly). */
    fun forgetSince(hour: Long) = write {
        val hs = buckets.keys.filter { it >= hour }
        if (hs.isEmpty()) return@write
        for (h in hs) {
            val b = buckets.remove(h) ?: continue
            for ((key, d) in b) {
                val s = t.find(key)
                if (s < 0) continue
                t.cnt[s] -= d[0]; t.uses[s] = pack(max(0, nUses(t.uses[s]) - d[1].toInt()), nSusp(t.uses[s]), nFix(t.uses[s]), vouched(t.uses[s]), imported(t.uses[s]))
                if (nUses(t.uses[s]) <= 0 || t.cnt[s] <= 1e-12) t.remove(key)
            }
        }
        cleanUp()
        changes++
    }

    /**
     * The stored form of web addresses changed: every entry of the address class (ADDRESS_PREFIX + address) is renamed to ADDRESS_PREFIX + [form] of it; [form]
     * null drops the entry. Entries that become equal are merged (counts, uses, last day and the hour buckets are added). True if anything changed.
     */
    fun renameAddresses(form: (String) -> String?): Boolean = write {
        var any = false
        for ((w, id) in ids.entries.toList()) {
            if (!w.startsWith(ADDRESS_PREFIX)) continue
            val nw = form(w.substring(1))?.let { ADDRESS_PREFIX + it }
            if (nw == w) continue
            val oldKey = wordKey(id)
            if (t.find(oldKey) < 0) continue
            if (nw != null) {
                val nid = idOf(nw, true)
                if (nid != null) {
                    val newKey = wordKey(nid)
                    val ns = t.getOrAdd(newKey)
                    val os = t.find(oldKey)
                    t.cnt[ns] += t.cnt[os]; t.day[ns] = max(t.day[ns], t.day[os]); t.uses[ns] = mergeUses(t.uses[ns], t.uses[os])
                    for (b in buckets.values) b.remove(oldKey)?.let { d -> val e = b.getOrPut(newKey) { DoubleArray(2) }; e[0] += d[0]; e[1] += d[1] }
                }
            }
            t.remove(oldKey)
            any = true
        }
        if (any) { cleanUp(); changes++ }
        any
    }

    // ---- Import words (a one-time import of the user's own words: contacts, a file, a typed list)

    /**
     * Imports [w] (folded): a word the user vouches for, known at once, with the count of one use, flagged as imported (bit 31 of its uses). No hourly bucket is
     * written (so "forget the last hour" leaves it), no pair or triple. A word the store already holds (typed by the user) is only vouched for and keeps its
     * history and its flag state: what the user typed stays what the user typed. True if a new entry was made.
     */
    fun importWord(w: String, hour: Long): Boolean = write {
        val a = idOf(w, true) ?: return@write false
        val s0 = t.find(wordKey(a))
        if (s0 >= 0) { if (!vouched(t.uses[s0])) { t.uses[s0] = pack(max(nUses(t.uses[s0]), KNOWN_USES), 0, 0, true, imported(t.uses[s0])); changes++ }; return@write false }
        val amt = scale()
        val s = t.getOrAdd(wordKey(a))
        t.cnt[s] = amt; t.day[s] = (hour / 24).toInt(); t.uses[s] = pack(KNOWN_USES, 0, 0, true, true)
        if (!isHandle(w)) { nWords++; total += amt }
        changes++
        true
    }

    /** Whether [w] (folded) is a word the user imported (and has not removed). Never blocks: false while a write is in progress. */
    fun isImported(w: String): Boolean = read { ids[w]?.let { id -> val s = t.find(wordKey(id)); s >= 0 && imported(t.uses[s]) } ?: false } ?: false

    /** Every imported word (folded), sorted; a background thread. */
    fun importedWords(): List<String> {
        val l = ArrayList<String>()
        readBlocking { for ((w, id) in ids) { if (isHandle(w)) continue; val s = t.find(wordKey(id)); if (s >= 0 && imported(t.uses[s])) l.add(w) } }
        l.sort()
        return l
    }

    /** Removes the imported words among [ws] (folded); returns how many went. A word that is not imported (typed by the user) stays. */
    fun removeImported(ws: Collection<String>): Int = write {
        var n = 0
        for (w in ws) { val id = ids[w] ?: continue; val s = t.find(wordKey(id)); if (s >= 0 && imported(t.uses[s])) { t.remove(wordKey(id)); n++ } }
        if (n > 0) { cleanUp(); changes++ }
        n
    }

    /** Removes [w] (folded) with every pair and triple that contains it. */
    fun removeWord(w: String): Boolean = write {
        val id = ids[w] ?: return@write false
        t.remove(wordKey(id))
        cleanUp()
        changes++
        true
    }

    fun clear() = write {
        t.clear(); words.clear(); ids.clear(); free.clear(); followers.clear(); buckets.clear()
        clock = 0; base = 0; total = 0.0; nWords = 0; nPairs = 0; nTriples = 0; nStarts = 0
        changes++
    }

    /**
     * Drops the buckets older than [PersonalParams.bucketHours], the pairs and triples used once whose last use is older than [PersonalParams.oneOffDays],
     * and entries that faded below the minimum; rebases the fading. [nowHour]: hours since 1970.
     */
    fun compact(nowHour: Long) = write {
        val p = params
        buckets.keys.filter { it <= nowHour - p.bucketHours }.forEach { buckets.remove(it) }
        val s = scale()
        val today = (nowHour / 24).toInt()
        var removed = 0
        for (key in t.keyList()) {
            if (tagOf(key) >= TAG_BCTX) continue   // context slots of the start entries: rebuilt by recompute
            val sl = t.find(key)
            val eff = t.cnt[sl] / s
            val drop = if (tagOf(key) == 0) eff < p.minWord && !imported(t.uses[sl]) else eff < p.minNgram || (t.uses[sl] <= 1 && t.day[sl] < today - p.oneOffDays)
            if (drop) { t.remove(key); removed++ }
        }
        rebase()
        if (removed > 0) { cleanUp(); changes++ }
        t.trim()
    }

    private fun rebase() {
        if (journal != null) journalBroken = true   // every count is scaled: a restore's earlier values no longer fit
        val s = scale()
        if (s == 1.0) { base = clock; return }
        val f = 1.0 / s
        t.scaleAll(f); total *= f
        for (b in buckets.values) for (d in b.values) d[0] *= f
        base = clock
    }

    /** After removals: pairs and triples whose words or context are gone go too, ids of removed words are freed, buckets lose missing keys, context sums are recomputed. */
    private fun cleanUp() {
        val keys = t.keyList()
        for (key in keys) if (tagOf(key) == 1 && (t.find(wordKey(idA(key))) < 0 || t.find(wordKey(idB(key))) < 0)) t.remove(key)
        for (key in keys) if (tagOf(key) == 2 && (t.find(pairKey(idA(key), idB(key))) < 0 || t.find(pairKey(idB(key), idC(key))) < 0 || t.find(wordKey(idC(key))) < 0)) t.remove(key)
        for (key in keys) if (tagOf(key) == TAG_START && t.find(wordKey(idC(key))) < 0) t.remove(key)
        for (key in keys) if (tagOf(key) == TAG_START2 && (t.find(wordKey(idB(key))) < 0 || t.find(wordKey(idC(key))) < 0)) t.remove(key)
        for (id in words.indices) { val w = words[id] ?: continue; if (t.find(wordKey(id)) < 0) { ids.remove(w); words[id] = null; free.add(id) } }
        for (b in buckets.values) b.keys.removeAll { t.find(it) < 0 }
        buckets.values.removeAll { it.isEmpty() }
        recompute()
    }

    private fun recompute() {
        followers.clear(); total = 0.0; nWords = 0; nPairs = 0; nTriples = 0; nStarts = 0
        for (key in t.keyList()) if (tagOf(key) >= TAG_BCTX) t.remove(key)   // the start entries' context slots are made again below
        val keys = t.keyList()
        for (key in keys) { val s = t.find(key); t.tot[s] = 0.0; t.types[s] = 0 }
        for (key in keys) {
            val s = t.find(key)
            when (tagOf(key)) {
                0 -> { if (!isHandle(words.getOrNull(key.toInt()) ?: "")) { total += t.cnt[s]; nWords++ } }
                1 -> { nPairs++; val c = t.find(wordKey(idA(key))); if (c >= 0) { t.tot[c] += t.cnt[s]; t.types[c]++ }; followers.getOrPut(wordKey(idA(key))) { IntBag() }.add(idB(key)) }
                2 -> { nTriples++; val ck = pairKey(idA(key), idB(key)); val c = t.find(ck); if (c >= 0) { t.tot[c] += t.cnt[s]; t.types[c]++ }; followers.getOrPut(ck) { IntBag() }.add(idC(key)) }
                TAG_START, TAG_START2 -> {
                    nStarts++
                    val ck = if (tagOf(key) == TAG_START) bCtxKey(bOf(key)) else bCtxKey2(idB(key), bOf(key))
                    val amt = t.cnt[s]
                    val c = t.getOrAdd(ck); t.tot[c] += amt; t.types[c]++
                    followers.getOrPut(ck) { IntBag() }.add(idC(key))
                }
            }
        }
    }

    // ---- bytes: gzip of a small binary format (see [encode])

    /**
     * The store as bytes: magic, version, flags; the words (UTF, effective count, last day, uses); the pairs and triples (dense word indexes, count, day,
     * uses); with [withBuckets] the hourly delta buckets (hour, then unordered (entry, amount, uses)). The backup copy and file are made without buckets.
     */
    fun encode(withBuckets: Boolean, forTransport: Boolean = false): ByteArray = readBlocking {
        val s = scale()
        val dense = HashMap<Int, Int>()
        val bo = ByteArrayOutputStream(64 * 1024)
        DataOutputStream(GZIPOutputStream(bo)).use { o ->
            // version 2 adds the start entries after the triples; a store without any is written as version 1 (readable by older builds)
            // forTransport (the backup copy and file): the words the user imported are left out, with everything that refers to them
            val skip = HashSet<Int>()
            if (forTransport) for (k in t.keyList()) if (tagOf(k) == 0 && imported(t.uses[t.find(k)])) skip.add(idA(k))
            fun kept(k: Long): Boolean = skip.isEmpty() || when (tagOf(k)) {
                0 -> idA(k) !in skip
                1 -> idA(k) !in skip && idB(k) !in skip
                2 -> idA(k) !in skip && idB(k) !in skip && idC(k) !in skip
                TAG_START -> idC(k) !in skip
                else -> idB(k) !in skip && idC(k) !in skip
            }
            val starts = t.keyList().filter { (tagOf(it) == TAG_START || tagOf(it) == TAG_START2) && kept(it) }
            val flagged = t.keyList().any { tagOf(it) == 0 && kept(it) && (t.uses[t.find(it)] ushr 20) != 0 }   // version 3: a word entry has slip evidence or fixes in the high bits of its uses
            o.writeInt(MAGIC); o.writeByte(if (flagged) 3 else if (starts.isEmpty()) 1 else 2); o.writeByte(if (withBuckets) 1 else 0)
            val wordKeys = t.keyList().filter { tagOf(it) == 0 && kept(it) }
            o.writeInt(wordKeys.size)
            for (key in wordKeys) { val id = idA(key); val sl = t.find(key); dense[id] = dense.size; o.writeUTF(words[id]!!); o.writeFloat((t.cnt[sl] / s).toFloat()); o.writeInt(t.day[sl]); varint(o, t.uses[sl]) }
            for (tag in 1..2) {
                val ks = t.keyList().filter { tagOf(it) == tag && kept(it) }
                o.writeInt(ks.size)
                for (key in ks) { val sl = t.find(key); writeKey(o, key, dense); o.writeFloat((t.cnt[sl] / s).toFloat()); o.writeInt(t.day[sl]); varint(o, t.uses[sl]) }
            }
            if (starts.isNotEmpty() || flagged) {
                o.writeInt(starts.size)
                for (key in starts) { val sl = t.find(key); writeKey(o, key, dense); o.writeFloat((t.cnt[sl] / s).toFloat()); o.writeInt(t.day[sl]); varint(o, t.uses[sl]) }
            }
            if (withBuckets) {
                o.writeInt(buckets.size)
                for ((h, b) in buckets) {
                    val live = b.filter { it.key.let { k -> t.find(k) >= 0 } }
                    o.writeLong(h); o.writeInt(live.size)
                    for ((key, d) in live) { writeKey(o, key, dense); o.writeFloat((d[0] / s).toFloat()); varint(o, d[1].toInt()) }
                }
            }
        }
        bo.toByteArray()
    }

    private fun writeKey(o: DataOutputStream, key: Long, dense: Map<Int, Int>) {
        val tag = tagOf(key)
        o.writeByte(tag)
        when (tag) {
            0 -> varint(o, dense[idA(key)]!!)
            1 -> { varint(o, dense[idA(key)]!!); varint(o, dense[idB(key)]!!) }
            TAG_START -> { varint(o, bOf(key)); varint(o, dense[idC(key)]!!) }
            TAG_START2 -> { varint(o, bOf(key)); varint(o, dense[idB(key)]!!); varint(o, dense[idC(key)]!!) }
            else -> { varint(o, dense[idA(key)]!!); varint(o, dense[idB(key)]!!); varint(o, dense[idC(key)]!!) }
        }
    }

    /** parsed keys are [tag, ...]: words and n-grams [tag, dense word indexes...], starts [tag, boundary, dense word indexes...] */
    private class Parsed(val words: List<String>, val wv: List<Triple<Float, Int, Int>>, val ngrams: List<Pair<IntArray, Triple<Float, Int, Int>>>,
                         val buckets: List<Pair<Long, List<Pair<IntArray, Pair<Float, Int>>>>>)

    private fun parse(bytes: ByteArray): Parsed? = try {
        DataInputStream(GZIPInputStream(ByteArrayInputStream(bytes))).use { i ->
            if (i.readInt() != MAGIC) return null
            val version = i.readByte().toInt()
            if (version !in 1..VERSION) return null
            val hasBuckets = i.readByte().toInt() == 1
            val n = i.readInt(); require(n in 0..params.maxWords)
            val ws = ArrayList<String>(n); val wv = ArrayList<Triple<Float, Int, Int>>(n)
            repeat(n) { ws.add(i.readUTF()); wv.add(Triple(i.readFloat(), i.readInt(), readVarint(i))) }
            fun ref(): Int = readVarint(i).also { v -> require(v in 0 until n) }
            fun key(): IntArray {
                val tag = i.readByte().toInt()
                return when (tag) {
                    0 -> intArrayOf(0, ref())
                    1 -> intArrayOf(1, ref(), ref())
                    2 -> intArrayOf(2, ref(), ref(), ref())
                    TAG_START -> { require(version >= 2); intArrayOf(TAG_START, readVarint(i).also { require(it in 0 until Boundary.COUNT) }, ref()) }
                    TAG_START2 -> { require(version >= 2); intArrayOf(TAG_START2, readVarint(i).also { require(it in 0 until Boundary.COUNT) }, ref(), ref()) }
                    else -> throw IllegalArgumentException("tag $tag")
                }
            }
            val ng = ArrayList<Pair<IntArray, Triple<Float, Int, Int>>>()
            for (tag in 1..2) { val m = i.readInt(); require(m >= 0); repeat(m) { val k = key(); require(k[0] == tag); ng.add(k to Triple(i.readFloat(), i.readInt(), readVarint(i))) } }
            if (version >= 2) { val m = i.readInt(); require(m >= 0); repeat(m) { val k = key(); require(k[0] == TAG_START || k[0] == TAG_START2); ng.add(k to Triple(i.readFloat(), i.readInt(), readVarint(i))) } }
            val bs = ArrayList<Pair<Long, List<Pair<IntArray, Pair<Float, Int>>>>>()
            if (hasBuckets) { val nb = i.readInt(); require(nb in 0..10_000); repeat(nb) { val h = i.readLong(); val m = i.readInt(); require(m >= 0); bs.add(h to List(m) { key() to (i.readFloat() to readVarint(i)) }) } }
            Parsed(ws, wv, ng, bs)
        }
    } catch (_: Exception) { null }

    /** Adds what [bytes] ([encode] of this or another store) hold below what is in memory (counts and uses add up). False, and nothing changed, if they cannot be read. */
    fun mergeOlder(bytes: ByteArray): Boolean {
        val p = parse(bytes) ?: return false
        write {
            val s = scale()
            val map = IntArray(p.words.size) { -1 }
            for ((j, w) in p.words.withIndex()) map[j] = idOf(w, true) ?: -1
            fun keyOf(k: IntArray): Long? {
                val start = k[0] == TAG_START || k[0] == TAG_START2
                val m = ((if (start) 2 else 1) until k.size).map { map[k[it]] }
                if (m.any { it < 0 }) return null
                return when (k[0]) {
                    0 -> wordKey(m[0]); 1 -> pairKey(m[0], m[1]); 2 -> tripleKey(m[0], m[1], m[2])
                    TAG_START -> startKey(k[1], m[0]); else -> startKey2(m[0], k[1], m[1])
                }
            }
            fun put(key: Long, c: Float, day: Int, uses: Int) {
                val sl = t.getOrAdd(key)
                t.cnt[sl] += c * s; t.uses[sl] = mergeUses(t.uses[sl], uses); t.day[sl] = max(t.day[sl], day)
            }
            for ((j, v) in p.wv.withIndex()) if (map[j] >= 0) put(wordKey(map[j]), v.first, v.second, loadedUses(v.third))
            for ((k, v) in p.ngrams) keyOf(k)?.let { put(it, v.first, v.second, loadedUses(v.third)) }
            for ((h, list) in p.buckets) for ((k, d) in list) keyOf(k)?.let { key ->
                val b = buckets.getOrPut(h) { HashMap() }.getOrPut(key) { DoubleArray(2) }; b[0] += d.first * s; b[1] += d.second.toDouble()
            }
            cleanUp()
            changes++
        }
        return true
    }

    companion object {
        /** kept uses after which a word is known to the decoder (protected as typed, in the user-word trie) */
        const val KNOWN_USES = 2
        private const val USES_MASK = (1 shl 20) - 1
        private const val MAX_USES = 1_000_000
        /** a word entry's [uses] holds more than the number of uses: bits 20..25 the uses that looked like slips (see [SlipEvidence]), 26..29 the times the user changed or deleted it, bit 30 the user vouched for it */
        internal fun nUses(u: Int) = u and USES_MASK
        internal fun nSusp(u: Int) = (u ushr 20) and 0x3F
        internal fun nFix(u: Int) = (u ushr 26) and 0xF
        internal fun vouched(u: Int) = (u ushr 30) and 1 == 1
        internal fun pack(n: Int, susp: Int, fix: Int, vouched: Boolean = false, imported: Boolean = false): Int = (n and USES_MASK) or (min(susp, 63) shl 20) or (min(fix, 15) shl 26) or (if (vouched) 1 shl 30 else 0) or (if (imported) 1 shl 31 else 0)
        /** bit 31: the word was imported by the user (Import words); it is private: never in the backup copy or file, never in the numbers */
        internal fun imported(u: Int) = (u ushr 31) and 1 == 1
        /** a stored uses value as read back: at least one use, flags kept (a flagged value is negative when bit 31 is set) */
        internal fun loadedUses(x: Int): Int = if (x < 0) x else max(1, x)
        internal fun mergeUses(a: Int, b: Int): Int = pack(min(nUses(a) + nUses(b), MAX_USES), nSusp(a) + nSusp(b), nFix(a) + nFix(b), vouched(a) || vouched(b), imported(a) || imported(b))
        /** the key of a handle in the store: "@" + the handle (see [forEachHandle]) */
        const val HANDLE_PREFIX = "@"
        /** the key prefix of a hashtag or channel name (a token that starts with "#"): its own class, like a handle */
        const val HASHTAG_PREFIX = "#"
        /**
         * The signs a token can start with, each its own class of the store (one table: key = sign + name, counted, faded and known like words, no pairs or
         * triples): "@" handles, "#" hashtags, "/" and "!" commands, a backslash (TeX commands), "$", ":" shortcodes, "." and "-" names. [ADDRESS_PREFIX] is the
         * class of web addresses typed in ordinary fields (key = "~" + scheme, host and path). No ordinary word starts with any of these.
         */
        const val SIGILS = "@#/!\\$:.-"
        const val ADDRESS_PREFIX = "~"
        @JvmStatic fun isHandle(w: String): Boolean = w.isNotEmpty() && (SIGILS.indexOf(w[0]) >= 0 || w[0] == ADDRESS_PREFIX[0])
        private const val MAGIC = 0x56425053   // "VBPS"
        private const val VERSION = 3
        /** key tags: 0 word, 1 pair, 2 triple, then the start entries (boundary, word) and (word before, boundary, word); from [TAG_BCTX] on context slots of starts (never stored in files) */
        internal const val TAG_START = 3
        internal const val TAG_START2 = 4
        internal const val TAG_BCTX = 5
        private const val TAG_BCTX2 = 6
        internal fun startKey(b: Int, a: Int): Long = (TAG_START.toLong() shl 60) or (b.toLong() shl 48) or a.toLong()
        internal fun startKey2(p: Int, b: Int, a: Int): Long = (TAG_START2.toLong() shl 60) or (b.toLong() shl 48) or (p.toLong() shl ID_BITS) or a.toLong()
        private fun bCtxKey(b: Int): Long = (TAG_BCTX.toLong() shl 60) or (b.toLong() shl 48)
        private fun bCtxKey2(p: Int, b: Int): Long = (TAG_BCTX2.toLong() shl 60) or (b.toLong() shl 48) or (p.toLong() shl ID_BITS)
        /** the boundary type of a start entry or context key */
        private fun bOf(k: Long): Int = ((k ushr 48) and 0xF).toInt()
        private const val MIN_LP = -27.0
        private const val ID_BITS = 20
        private const val ID_MASK = (1L shl ID_BITS) - 1
        internal fun wordKey(a: Int): Long = a.toLong()
        internal fun pairKey(a: Int, b: Int): Long = (1L shl 60) or (a.toLong() shl ID_BITS) or b.toLong()
        internal fun tripleKey(a: Int, b: Int, c: Int): Long = (2L shl 60) or (a.toLong() shl (2 * ID_BITS)) or (b.toLong() shl ID_BITS) or c.toLong()
        internal fun tagOf(k: Long): Int = (k ushr 60).toInt()
        private fun idA(k: Long): Int = when (tagOf(k)) { 0 -> k.toInt(); 1 -> ((k ushr ID_BITS) and ID_MASK).toInt(); else -> ((k ushr (2 * ID_BITS)) and ID_MASK).toInt() }
        private fun idB(k: Long): Int = if (tagOf(k) == 1) (k and ID_MASK).toInt() else ((k ushr ID_BITS) and ID_MASK).toInt()
        private fun idC(k: Long): Int = (k and ID_MASK).toInt()

        /** a value with bit 31 set (an imported word's uses) is negative and is written as five bytes */
        private fun varint(o: DataOutputStream, v0: Int) { var v = v0; while (v < 0 || v >= 0x80) { o.writeByte((v and 0x7f) or 0x80); v = v ushr 7 }; o.writeByte(v) }
        private fun readVarint(i: DataInputStream): Int { var r = 0; var sh = 0; while (true) { val b = i.readUnsignedByte(); r = r or ((b and 0x7f) shl sh); if (b < 0x80) return r; sh += 7; require(sh < 32) } }
    }
}
