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
) {
    /** keys that take part in the regions: letters and digits */
    private fun movable(key: Key) = Keys.isAlignable(mapKey(key.code))

    /** The key for the touch point (keyboard coordinates, like [Key.isOnKey]). [stock] is what the stock detection decided there. */
    fun detect(x: Int, y: Int, stock: Key): Key {
        if (!movable(stock)) return stock                 // the stock cell of a function or punctuation key always registers that key
        val i = table.detect(x, y)
        return if (i < 0) stock else keys[i]
    }

    /**
     * [Key.squaredDistanceToEdge] as the tracker needs it for the hysteresis of a move from [key] to [newKey]: between two letter or
     * digit keys the edge of the current key's moved rectangle, in every other case (a function or punctuation key on either side)
     * the stock edge, so that a finger resting inside a function key's own cell is never taken for having left it, and the other way round.
     */
    fun squaredDistanceToEdge(key: Key, newKey: Key?, x: Int, y: Int): Int {
        if (newKey == null || !movable(key) || !movable(newKey)) return key.squaredDistanceToEdge(x, y)
        for (i in keys.indices) if (keys[i] === key) return key.squaredDistanceToEdge(x - offsetX[i], y - offsetY[i])
        return key.squaredDistanceToEdge(x, y)
    }

    val size get() = keys.size
    fun left(i: Int) = table.left(i)
    fun top(i: Int) = table.top(i)
    fun right(i: Int) = table.right(i)
    fun bottom(i: Int) = table.bottom(i)

    companion object {
        /** Null if no letter or digit key is moved by a whole pixel (then the stock detection is used as it is). */
        fun build(keyboard: Keyboard, offsets: OffsetTable, mapKey: (Int) -> Int, forceEngine: Boolean = false): KeyHit? {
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
            if (!moved && !forceEngine) return null
            return KeyHit(keys, HitTable(l, t, r, b, cx, cy, IntArray(n) { keys[it].code }), ox, oy, mapKey, offsets, keyboard)
        }
    }
}
