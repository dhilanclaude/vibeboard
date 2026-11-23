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
)

/**
 * The personal language store in memory: case-folded words with fading counts, and the word pairs and triples the user kept, plus unordered hourly delta
 * buckets for forgetting by time. It holds no order of words beyond the pairs and triples themselves and no time finer than the hour.
 *
 * Counts fade on a word clock: every kept word adds 2^((clock - base) / H) to the entries it touches, so the effective count of an entry is
 * stored / 2^((clock - base) / H) and no entry is ever rewritten for fading; [compact] rebases. Contexts carry the sum and the number of their followers
 * (Witten-Bell). One thread writes (the store's); readers ([lnWeights], [continuations], [userF]) never wait: they take the read lock with tryLock and
 * return null / nothing when a write is in progress.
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
    /** context key (word key or pair key) -> follower word ids */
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

    private fun add(key: Long, amt: Double, day: Int): Boolean {
        val s = t.getOrAdd(key)
        val fresh = t.uses[s] == 0
        t.cnt[s] += amt; t.uses[s] = min(t.uses[s] + 1, 1_000_000); t.day[s] = day
        return fresh
    }

    private fun touch(hour: Long, key: Long, amt: Double) {
        val b = buckets.getOrPut(hour) { HashMap() }.getOrPut(key) { DoubleArray(2) }
        b[0] += amt; b[1] += 1.0
    }

    /**
     * One kept word [w] (folded, see [PersonalFilter]) after [c1] (the word before it) and [c2] (the one before that), in [hour] (hours since 1970).
     * True if the word just became known (its second kept use: see [KNOWN_USES]).
     */
    fun observe(w: String, c1: String?, c2: String?, hour: Long): Boolean = write {
        clock++
        if (!params.halfLifeWords.isInfinite() && (clock - base) / params.halfLifeWords > 40) rebase()
        val amt = scale()
        val day = (hour / 24).toInt()
        val a = idOf(w, true) ?: return@write false
        val handle = isHandle(w)
        val fresh = add(wordKey(a), amt, day)
        val becameKnown = t.uses[t.find(wordKey(a))] == KNOWN_USES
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
        dropOldBuckets(hour)
        changes++
        becameKnown
    }

    private fun dropOldBuckets(nowHour: Long) {
        if (buckets.size <= params.bucketHours) return
        buckets.keys.filter { it <= nowHour - params.bucketHours }.forEach { buckets.remove(it) }
    }

    /**
     * ln of the personal weight of each candidate after [context] (folded words, oldest first; the last two are used): Witten-Bell smoothed personal
     * probability over the background, divided by the background, bounded by [PersonalParams.floor] and [PersonalParams.cap], normalised so that the
     * background mass of the candidates is unchanged, bounded again. [bgLp]: ln P(candidate | context) of the background; [bgUniLp]: its ln unigram
     * probability. [contributed], when given, is set for the candidates the store has counts for. Null when the store is empty or busy (weight 1).
     */
    fun lnWeights(context: List<String>, cands: List<String>, bgLp: DoubleArray, bgUniLp: DoubleArray, contributed: BooleanArray? = null): DoubleArray? = read {
        if (total <= 0.0 || cands.isEmpty()) return@read null
        val p = params
        val s = scale(); val k = p.prior
        val n0 = total / s; val t0 = nWords.toDouble(); val l0 = k * t0 + p.pseudoWords
        val v = context.lastOrNull()?.let { ids[it] }
        val u = if (v != null && context.size >= 2) ids[context[context.size - 2]] else null
        var cv = 0.0; var tv = 0.0; var cuv = 0.0; var tuv = 0.0
        if (v != null) { val sl = t.find(wordKey(v)); if (sl >= 0) { cv = t.tot[sl] / s; tv = t.types[sl].toDouble() } }
        if (u != null && v != null) { val sl = t.find(pairKey(u, v)); if (sl >= 0) { cuv = t.tot[sl] / s; tuv = t.types[sl].toDouble() } }
        val w = DoubleArray(cands.size)
        val pb = DoubleArray(cands.size)
        for (i in cands.indices) {
            pb[i] = exp(max(bgLp[i], MIN_LP))
            val pb0 = exp(max(bgUniLp[i], MIN_LP))
            // a word counts from its second kept use (or a restore), like its known-word status: one unnoticed typo gets no weight
            val id = ids[cands[i]]?.takeIf { x -> t.find(wordKey(x)).let { s0 -> s0 >= 0 && t.uses[s0] >= KNOWN_USES } }
            val c0 = if (id != null) cntOf(wordKey(id)) / s else 0.0
            contributed?.set(i, c0 > 0.0)
            var pr = pb[i] * ((c0 + l0 * pb0) / (n0 + l0)) / pb0
            if (v != null && tv > 0) { val c1 = if (id != null) cntOf(pairKey(v, id)) / s else 0.0; val l1 = k * tv + p.pseudoContext; pr = (c1 + l1 * pr) / (cv + l1) }
            if (u != null && v != null && tuv > 0) { val c2 = if (id != null) cntOf(tripleKey(u, v, id)) / s else 0.0; val l2 = k * tuv + p.pseudoContext; pr = (c2 + l2 * pr) / (cuv + l2) }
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
        val v = context.lastOrNull()?.let { ids[it] } ?: return@read emptyList<String>()
        val u = if (context.size >= 2) ids[context[context.size - 2]] else null
        fun take(ctx: Long, key: (Int) -> Long) {
            val bag = followers[ctx] ?: return
            val ranked = (0 until bag.n).map { bag.a[it] }.filter { t.find(key(it)) >= 0 && (!knownOnly || isKnownId(it)) }.sortedByDescending { cntOf(key(it)) }
            for (x in ranked) { if (out.size >= n) return; words.getOrNull(x)?.let { out.add(it) } }
        }
        if (u != null) take(pairKey(u, v)) { tripleKey(u, v, it) }
        take(wordKey(v)) { pairKey(v, it) }
        out.toList()
    } ?: emptyList()

    private fun isKnownId(id: Int): Boolean { val s = t.find(wordKey(id)); return s >= 0 && t.uses[s] >= KNOWN_USES }

    /** The store's own next-word estimate of a list of candidates ([userNext]). */
    class UserNext(val lambda: Double, val p: DoubleArray, val level: Int)

    /**
     * For the next-word predictions (dev.vibeboard.engine.predict.PersonalPredict): P_user(w | context) of each candidate (folded) after [context]
     * (folded words, oldest first; the last two are used), Witten-Bell within the store over triples, pairs and words, from the words the store KNOWS
     * only (any other word gets 0: a word kept once is never lifted); and lambda, the share of the store next to the background:
     * [lambdaMax] * c / (c + [k]) where c is the faded count of the last word as a context, or, with no such count, [lambdaWords] * N / (N + [kWords])
     * (N = faded kept words). [UserNext.level]: 2 the pair before has followers, 1 the last word has, 0 words only. Null when the store is empty or busy.
     */
    fun userNext(context: List<String>, cands: List<String>, lambdaMax: Double, k: Double, lambdaWords: Double, kWords: Double): UserNext? = read {
        if (total <= 0.0 || cands.isEmpty()) return@read null
        val s = scale()
        val n0 = total / s
        val v = context.lastOrNull()?.let { ids[it] }
        val u = if (v != null && context.size >= 2) ids[context[context.size - 2]] else null
        var cv = 0.0; var tv = 0.0; var cuv = 0.0; var tuv = 0.0
        if (v != null) { val sl = t.find(wordKey(v)); if (sl >= 0) { cv = t.tot[sl] / s; tv = t.types[sl].toDouble() } }
        if (u != null && v != null) { val sl = t.find(pairKey(u, v)); if (sl >= 0) { cuv = t.tot[sl] / s; tuv = t.types[sl].toDouble() } }
        val p = DoubleArray(cands.size)
        for (i in cands.indices) {
            val id = ids[cands[i]]?.takeIf { isKnownId(it) } ?: continue
            var pr = cntOf(wordKey(id)) / s / n0
            if (v != null && cv > 0 && tv > 0) pr = (cntOf(pairKey(v, id)) / s + tv * pr) / (cv + tv)
            if (u != null && v != null && cuv > 0 && tuv > 0) pr = (cntOf(tripleKey(u, v, id)) / s + tuv * pr) / (cuv + tuv)
            p[i] = pr
        }
        val lambda = if (cv > 0) lambdaMax * cv / (cv + k) else if (kWords >= 0) lambdaWords * n0 / (n0 + kWords) else 0.0
        UserNext(lambda, p, if (cuv > 0) 2 else if (cv > 0) 1 else 0)
    }

    /** The [n] known words with the highest faded counts (most first). Scans the store: callers cache it by [changeCount]. Empty when busy. */
    fun topWords(n: Int): List<String> = read {
        val s = scale()
        val l = ArrayList<Pair<String, Double>>()
        for ((w, id) in ids) { if (isHandle(w)) continue; val sl = t.find(wordKey(id)); if (sl >= 0 && t.uses[sl] >= KNOWN_USES) l.add(w to t.cnt[sl] / s) }
        l.sortedByDescending { it.second }.take(n).map { it.first }
    } ?: emptyList()

    /** The stored frequency (on the scale of the keyboard's user dictionaries, 100..140) of a word the store KNOWS (kept twice, or restored by the user), -1 otherwise (or busy). A word kept once is counted but not known: a single unnoticed typo must not become protected. */
    fun userF(w: String): Int = read { ids[w]?.let { id -> val s = t.find(wordKey(id)); if (s >= 0 && t.uses[s] >= KNOWN_USES) fOf(t.cnt[s] / scale()) else -1 } ?: -1 } ?: -1

    private fun fOf(c: Double): Int = (100 + 10 * ln(1 + max(0.0, c)) / ln(2.0)).roundToInt().coerceIn(100, 140)

    /** The user restored [w] explicitly (rejected a correction of it): it is known at once. True if that changed something. */
    fun markKnown(w: String): Boolean = write {
        val id = ids[w] ?: return@write false
        val s = t.find(wordKey(id))
        if (s < 0 || t.uses[s] >= KNOWN_USES) return@write false
        t.uses[s] = KNOWN_USES
        changes++
        true
    }

    /** Every word with its frequency as [userF] gives it (a background thread; waits for a write to finish). */
    fun forEachWord(sink: (String, Int) -> Unit) {
        val list = readBlocking {
            val s = scale()
            ArrayList<Pair<String, Int>>(nWords).also { l -> for ((w, id) in ids) { if (isHandle(w)) continue; val sl = t.find(wordKey(id)); if (sl >= 0 && t.uses[sl] >= KNOWN_USES) l.add(w to fOf(t.cnt[sl] / s)) } }
        }
        for ((w, f) in list) sink(w, f)
    }


    /**
     * Handles (a username typed after "@", see dev.vibeboard.typing.Handles in the app) are kept as their own class: entries named "@" + the handle, counted
     * and faded like words and known from the second use, but without pairs or triples, outside the words' mass, and never given out by the readers of words
     * ([forEachWord], [topWords], [continuations], [userNext], [lnWeights]). Every handle the store KNOWS with its frequency (without the "@"), as [userF].
     */
    fun forEachHandle(sink: (String, Int) -> Unit) {
        val list = readBlocking {
            val s = scale()
            ArrayList<Pair<String, Int>>().also { l -> for ((w, id) in ids) { if (!isHandle(w)) continue; val sl = t.find(wordKey(id)); if (sl >= 0 && t.uses[sl] >= KNOWN_USES) l.add(w.substring(1) to fOf(t.cnt[sl] / s)) } }
        }
        for ((w, f) in list) sink(w, f)
    }

    /** how many times the handle [name] (without the "@") was kept, known or not (0: never) */
    fun handleUses(name: String): Int = readBlocking { ids[HANDLE_PREFIX + name]?.let { id -> val s = t.find(wordKey(id)); if (s >= 0) t.uses[s] else 0 } ?: 0 }
    /** the faded count of [w] after [c1] (and [c2] before that); 0 if not stored */
    fun countOf(w: String, c1: String? = null, c2: String? = null): Double = readBlocking {
        val a = ids[w] ?: return@readBlocking 0.0
        val key = if (c1 == null) wordKey(a) else { val b = ids[c1] ?: return@readBlocking 0.0; if (c2 == null) pairKey(b, a) else tripleKey(ids[c2] ?: return@readBlocking 0.0, b, a) }
        cntOf(key) / scale()
    }

    /** the hours that have a delta bucket (tests) */
    fun bucketHours(): Set<Long> = readBlocking { buckets.keys.toSet() }

    class Counts(val words: Int, val pairs: Int, val triples: Int)
    fun counts(): Counts = readBlocking { Counts(nWords, nPairs, nTriples) }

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
                t.cnt[s] -= d[0]; t.uses[s] -= d[1].toInt()
                if (t.uses[s] <= 0 || t.cnt[s] <= 1e-12) t.remove(key)
            }
        }
        cleanUp()
        changes++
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
        clock = 0; base = 0; total = 0.0; nWords = 0; nPairs = 0; nTriples = 0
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
            val sl = t.find(key)
            val eff = t.cnt[sl] / s
            val drop = if (tagOf(key) == 0) eff < p.minWord else eff < p.minNgram || (t.uses[sl] <= 1 && t.day[sl] < today - p.oneOffDays)
            if (drop) { t.remove(key); removed++ }
        }
        rebase()
        if (removed > 0) { cleanUp(); changes++ }
        t.trim()
    }

    private fun rebase() {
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
        for (id in words.indices) { val w = words[id] ?: continue; if (t.find(wordKey(id)) < 0) { ids.remove(w); words[id] = null; free.add(id) } }
        for (b in buckets.values) b.keys.removeAll { t.find(it) < 0 }
        buckets.values.removeAll { it.isEmpty() }
        recompute()
    }

    private fun recompute() {
        followers.clear(); total = 0.0; nWords = 0; nPairs = 0; nTriples = 0
        val keys = t.keyList()
        for (key in keys) { val s = t.find(key); t.tot[s] = 0.0; t.types[s] = 0 }
        for (key in keys) {
            val s = t.find(key)
            when (tagOf(key)) {
                0 -> { if (!isHandle(words.getOrNull(key.toInt()) ?: "")) { total += t.cnt[s]; nWords++ } }
                1 -> { nPairs++; val c = t.find(wordKey(idA(key))); if (c >= 0) { t.tot[c] += t.cnt[s]; t.types[c]++ }; followers.getOrPut(wordKey(idA(key))) { IntBag() }.add(idB(key)) }
                2 -> { nTriples++; val ck = pairKey(idA(key), idB(key)); val c = t.find(ck); if (c >= 0) { t.tot[c] += t.cnt[s]; t.types[c]++ }; followers.getOrPut(ck) { IntBag() }.add(idC(key)) }
            }
        }
    }

    // ---- bytes: gzip of a small binary format (see [encode])

    /**
     * The store as bytes: magic, version, flags; the words (UTF, effective count, last day, uses); the pairs and triples (dense word indexes, count, day,
     * uses); with [withBuckets] the hourly delta buckets (hour, then unordered (entry, amount, uses)). The backup copy and file are made without buckets.
     */
    fun encode(withBuckets: Boolean): ByteArray = readBlocking {
        val s = scale()
        val dense = HashMap<Int, Int>()
        val bo = ByteArrayOutputStream(64 * 1024)
        DataOutputStream(GZIPOutputStream(bo)).use { o ->
            o.writeInt(MAGIC); o.writeByte(VERSION); o.writeByte(if (withBuckets) 1 else 0)
            val wordKeys = t.keyList().filter { tagOf(it) == 0 }
            o.writeInt(wordKeys.size)
            for (key in wordKeys) { val id = idA(key); val sl = t.find(key); dense[id] = dense.size; o.writeUTF(words[id]!!); o.writeFloat((t.cnt[sl] / s).toFloat()); o.writeInt(t.day[sl]); varint(o, t.uses[sl]) }
            for (tag in 1..2) {
                val ks = t.keyList().filter { tagOf(it) == tag }
                o.writeInt(ks.size)
                for (key in ks) { val sl = t.find(key); writeKey(o, key, dense); o.writeFloat((t.cnt[sl] / s).toFloat()); o.writeInt(t.day[sl]); varint(o, t.uses[sl]) }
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
            else -> { varint(o, dense[idA(key)]!!); varint(o, dense[idB(key)]!!); varint(o, dense[idC(key)]!!) }
        }
    }

    private class Parsed(val words: List<String>, val wv: List<Triple<Float, Int, Int>>, val ngrams: List<Pair<IntArray, Triple<Float, Int, Int>>>,
                         val buckets: List<Pair<Long, List<Pair<IntArray, Pair<Float, Int>>>>>)

    private fun parse(bytes: ByteArray): Parsed? = try {
        DataInputStream(GZIPInputStream(ByteArrayInputStream(bytes))).use { i ->
            if (i.readInt() != MAGIC || i.readByte().toInt() != VERSION) return null
            val hasBuckets = i.readByte().toInt() == 1
            val n = i.readInt(); require(n in 0..params.maxWords)
            val ws = ArrayList<String>(n); val wv = ArrayList<Triple<Float, Int, Int>>(n)
            repeat(n) { ws.add(i.readUTF()); wv.add(Triple(i.readFloat(), i.readInt(), readVarint(i))) }
            fun key(): IntArray { val tag = i.readByte().toInt(); require(tag in 0..2); return IntArray(tag + 1) { readVarint(i).also { v -> require(v in 0 until n) } } }
            val ng = ArrayList<Pair<IntArray, Triple<Float, Int, Int>>>()
            for (tag in 1..2) { val m = i.readInt(); require(m >= 0); repeat(m) { val k = key(); require(k.size == tag + 1); ng.add(k to Triple(i.readFloat(), i.readInt(), readVarint(i))) } }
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
                val m = k.map { map[it] }
                if (m.any { it < 0 }) return null
                return when (m.size) { 1 -> wordKey(m[0]); 2 -> pairKey(m[0], m[1]); else -> tripleKey(m[0], m[1], m[2]) }
            }
            fun put(key: Long, c: Float, day: Int, uses: Int) {
                val sl = t.getOrAdd(key)
                t.cnt[sl] += c * s; t.uses[sl] = min(t.uses[sl] + uses, 1_000_000); t.day[sl] = max(t.day[sl], day)
            }
            for ((j, v) in p.wv.withIndex()) if (map[j] >= 0) put(wordKey(map[j]), v.first, v.second, max(1, v.third))
            for ((k, v) in p.ngrams) keyOf(k)?.let { put(it, v.first, v.second, max(1, v.third)) }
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
        /** the key of a handle in the store: "@" + the handle (see [forEachHandle]) */
        const val HANDLE_PREFIX = "@"
        @JvmStatic fun isHandle(w: String): Boolean = w.startsWith(HANDLE_PREFIX)
        private const val MAGIC = 0x56425053   // "VBPS"
        private const val VERSION = 1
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

        private fun varint(o: DataOutputStream, v0: Int) { var v = v0; while (v >= 0x80) { o.writeByte((v and 0x7f) or 0x80); v = v ushr 7 }; o.writeByte(v) }
        private fun readVarint(i: DataInputStream): Int { var r = 0; var sh = 0; while (true) { val b = i.readUnsignedByte(); r = r or ((b and 0x7f) shl sh); if (b < 0x80) return r; sh += 7; require(sh < 32) } }
    }
}
