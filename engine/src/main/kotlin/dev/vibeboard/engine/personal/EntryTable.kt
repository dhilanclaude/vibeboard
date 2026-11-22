// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.personal

/**
 * Open-addressing hash table from a non-negative Long key to a slot with the fields of one store entry (linear probing, deletion by backward shift).
 * A slot index is valid only until the next [getOrAdd] or [remove]. Not thread-safe: [PersonalModel] guards it.
 */
internal class EntryTable(capacity: Int = 64) {
    var keys = LongArray(cap(capacity)) { EMPTY }; private set
    /** count (scaled, see [PersonalModel]) */
    var cnt = DoubleArray(keys.size); private set
    /** as a context: sum of the counts of its followers (scaled) */
    var tot = DoubleArray(keys.size); private set
    /** as a context: number of distinct followers */
    var types = IntArray(keys.size); private set
    /** day of the last use (days since 1970) */
    var day = IntArray(keys.size); private set
    /** number of uses (not faded) */
    var uses = IntArray(keys.size); private set
    var size = 0; private set

    private fun mix(k: Long): Int { var h = k * -7046029254386353131L; h = h xor (h ushr 29); return (h xor (h ushr 32)).toInt() }

    fun find(k: Long): Int {
        val m = keys.size - 1
        var i = mix(k) and m
        while (true) {
            val x = keys[i]
            if (x == EMPTY) return -1
            if (x == k) return i
            i = (i + 1) and m
        }
    }

    fun getOrAdd(k: Long): Int {
        if ((size + 1) * 4 > keys.size * 3) resize(keys.size * 2)
        val m = keys.size - 1
        var i = mix(k) and m
        while (true) {
            val x = keys[i]
            if (x == k) return i
            if (x == EMPTY) {
                keys[i] = k; cnt[i] = 0.0; tot[i] = 0.0; types[i] = 0; day[i] = 0; uses[i] = 0
                size++
                return i
            }
            i = (i + 1) and m
        }
    }

    fun remove(k: Long): Boolean {
        var i = find(k)
        if (i < 0) return false
        val m = keys.size - 1
        keys[i] = EMPTY; size--
        var j = i
        while (true) {
            j = (j + 1) and m
            val x = keys[j]
            if (x == EMPTY) break
            val h = mix(x) and m
            val move = if (i <= j) (h <= i || h > j) else (h <= i && h > j)
            if (move) { copy(j, i); keys[j] = EMPTY; i = j }
        }
        return true
    }

    private fun copy(from: Int, to: Int) {
        keys[to] = keys[from]; cnt[to] = cnt[from]; tot[to] = tot[from]; types[to] = types[from]; day[to] = day[from]; uses[to] = uses[from]
    }

    private fun resize(n: Int) {
        val ok = keys; val oc = cnt; val ot = tot; val oy = types; val od = day; val ou = uses
        keys = LongArray(n) { EMPTY }; cnt = DoubleArray(n); tot = DoubleArray(n); types = IntArray(n); day = IntArray(n); uses = IntArray(n)
        size = 0
        for (s in ok.indices) if (ok[s] != EMPTY) {
            val i = getOrAdd(ok[s]); cnt[i] = oc[s]; tot[i] = ot[s]; types[i] = oy[s]; day[i] = od[s]; uses[i] = ou[s]
        }
    }

    /** the keys present now (a copy: the table may be changed while they are walked) */
    fun keyList(): LongArray { val out = LongArray(size); var n = 0; for (k in keys) if (k != EMPTY) out[n++] = k; return out }

    fun clear() { keys = LongArray(64) { EMPTY }; cnt = DoubleArray(64); tot = DoubleArray(64); types = IntArray(64); day = IntArray(64); uses = IntArray(64); size = 0 }

    /** shrinks the table after many removals */
    fun trim() { val want = cap(size * 2); if (want < keys.size / 2) resize(want) }

    fun scaleAll(f: Double) { for (i in keys.indices) if (keys[i] != EMPTY) { cnt[i] *= f; tot[i] *= f } }

    companion object {
        const val EMPTY = -1L
        private fun cap(n: Int): Int { var c = 64; while (c < n * 4 / 3 + 1) c *= 2; return c }
    }
}
