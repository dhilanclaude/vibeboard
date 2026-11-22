// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.Keys
import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard

/**
 * The personal hit regions of one keyboard: its letter and digit keys with their hit boxes moved by the learned offsets, as arrays
 * for [HitTable]. Function and punctuation keys (123/abc, comma, period, space, Enter, Shift, backspace, apostrophe, emoji and
 * language keys, spacers) are never moved and are not in the table: a touch that the stock detection gives to one of them stays
 * with it, whatever the offsets say. Built on the main thread when the table is adopted, never during a touch; immutable afterwards.
 *
 * The one exception to "never moved" is the boundary between the space bar and the letter keys directly above it: in the columns of those
 * letters the bar's top edge may move up into the letter row ([OffsetTable] gives the move per letter, see [SpaceEdge]). A touch inside the
 * stock cell of the bar is always a Space; a touch above the stock edge but below the moved boundary, at the x of such a letter's column, is
 * a Space as well. The bar's ends keep their stock cells because only the columns of letters are moved. Press, move and release use the
 * same boundary: [detect] and [squaredDistanceToEdge] (the hysteresis) read the same columns.
 */
class KeyHit private constructor(
    private val keys: Array<Key>,
    private val table: HitTable,
    private val offsetX: IntArray,
    private val offsetY: IntArray,
    private val mapKey: (Int) -> Int,
    /** the offsets table this was made from */
    val source: OffsetTable,
    val keyboard: Keyboard,
    /** the space bar, if a column of letters above it has a boundary that moved */
    private val bar: Key?,
    private val colLeft: IntArray, private val colRight: IntArray, private val colTop: IntArray, private val colShift: IntArray,
    private val colCode: IntArray,
) {
    /** keys that take part in the regions: letters and digits */
    private fun movable(key: Key) = Keys.isAlignable(mapKey(key.code))

    /** The key for the touch point (keyboard coordinates, like [Key.isOnKey]). [stock] is what the stock detection decided there. */
    fun detect(x: Int, y: Int, stock: Key): Key {
        if (!movable(stock)) return stock                 // the stock cell of a function or punctuation key always registers that key
        val b = bar
        if (b != null && y < b.hitBox.top) for (c in colLeft.indices) if (x >= colLeft[c] && x < colRight[c] && y >= colTop[c]) return b // above the stock edge, below the moved one
        val i = table.detect(x, y)
        return if (i < 0) stock else keys[i]
    }

    /**
     * [Key.squaredDistanceToEdge] as the tracker needs it for the hysteresis of a move from [key] to [newKey]: between two letter or
     * digit keys the edge of the current key's moved rectangle, in every other case (a function or punctuation key on either side)
     * the stock edge, so that a finger resting inside a function key's own cell is never taken for having left it, and the other way round.
     */
    fun squaredDistanceToEdge(key: Key, newKey: Key?, x: Int, y: Int): Int {
        val b = bar
        if (b != null && newKey != null && ((key === b && movable(newKey)) || (newKey === b && movable(key)))) {
            val s = shiftAt(x)
            // between the bar and a letter: the edge of the moved boundary, which is the stock edge moved up by the shift
            if (s > 0) return key.squaredDistanceToEdge(x, y + s)
        }
        if (newKey == null || !movable(key) || !movable(newKey)) return key.squaredDistanceToEdge(x, y)
        for (i in keys.indices) if (keys[i] === key) return key.squaredDistanceToEdge(x - offsetX[i], y - offsetY[i])
        return key.squaredDistanceToEdge(x, y)
    }

    /** how far the bar's top edge moves up at horizontal position [x], 0 outside the columns */
    private fun shiftAt(x: Int): Int { for (c in colLeft.indices) if (x >= colLeft[c] && x < colRight[c]) return colShift[c]; return 0 }

    /** the columns where the space bar's top edge moved: for the debug overlay and the tests */
    val spaceColumns get() = colLeft.size
    fun spaceLeft(c: Int) = colLeft[c]
    fun spaceRight(c: Int) = colRight[c]
    /** the moved boundary (keyboard y) of column [c] */
    fun spaceTop(c: Int) = colTop[c]
    fun spaceShift(c: Int) = colShift[c]
    fun spaceLetter(c: Int) = colCode[c]
    /** the key the columns belong to (the bar), null if none moved */
    val spaceBar: Key? get() = bar

    val size get() = keys.size
    fun left(i: Int) = table.left(i)
    fun top(i: Int) = table.top(i)
    fun right(i: Int) = table.right(i)
    fun bottom(i: Int) = table.bottom(i)

    companion object {
        /**
         * Null if no letter or digit key is moved by a whole pixel and no space boundary moved (then the stock detection is used as it is).
         * [space] false leaves the space bar's edge alone whatever the table says.
         */
        fun build(keyboard: Keyboard, offsets: OffsetTable, mapKey: (Int) -> Int, forceEngine: Boolean = false, space: Boolean = true): KeyHit? {
            val movable = keyboard.sortedKeys.filter { !it.isSpacer && Keys.isAlignable(mapKey(it.code)) }
            val n = movable.size
            val keys = Array(n) { movable[it] }
            val ox = IntArray(n); val oy = IntArray(n)
            var moved = false
            val cx = FloatArray(n); val cy = FloatArray(n)
            val l = IntArray(n); val t = IntArray(n); val r = IntArray(n); val b = IntArray(n)
            for (i in 0 until n) {
                val key = keys[i]
                val o = offsets[mapKey(key.code)]
                if (o != null) { ox[i] = Math.round(o.x); oy[i] = Math.round(o.y) }
                if (ox[i] != 0 || oy[i] != 0) moved = true
                val hb = key.hitBox
                l[i] = hb.left + ox[i]; t[i] = hb.top + oy[i]; r[i] = hb.right + ox[i]; b[i] = hb.bottom + oy[i]
                // the centre the offset is relative to: the centre of the full cell, as in the key table of the statistics
                cx[i] = key.x + key.width / 2f + (o?.x ?: 0f); cy[i] = key.y + (key.height + keyboard.mVerticalGap) / 2f + (o?.y ?: 0f)
            }
            // the columns of the space bar's moved top edge: each letter that ends where the bar begins and has a move
            val bar = if (space) keyboard.sortedKeys.filter { !it.isSpacer && mapKey(it.code) == Keys.SPACE }.maxByOrNull { it.hitBox.width() } else null
            val cl = ArrayList<IntArray>()
            if (bar != null) for (key in keys) {
                val shift = Math.round(offsets[mapKey(key.code)]?.spaceEdge ?: 0f)
                val hb = key.hitBox; val bb = bar.hitBox
                if (shift <= 0 || Math.abs(hb.bottom - bb.top) > 3) continue
                val left = maxOf(hb.left, bb.left); val right = minOf(hb.right, bb.right)
                if (right > left) cl.add(intArrayOf(left, right, bb.top - shift, shift, key.code))
            }
            if (cl.isNotEmpty()) moved = true
            if (!moved && !forceEngine) return null
            return KeyHit(keys, HitTable(l, t, r, b, cx, cy, IntArray(n) { keys[it].code }), ox, oy, mapKey, offsets, keyboard,
                if (cl.isEmpty()) null else bar, IntArray(cl.size) { cl[it][0] }, IntArray(cl.size) { cl[it][1] }, IntArray(cl.size) { cl[it][2] },
                IntArray(cl.size) { cl[it][3] }, IntArray(cl.size) { cl[it][4] })
        }
    }
}
