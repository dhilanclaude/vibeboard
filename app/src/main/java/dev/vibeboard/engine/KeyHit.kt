// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import helium314.keyboard.keyboard.Key
import helium314.keyboard.keyboard.Keyboard

/**
 * The personal hit regions of one keyboard: its keys with their hit boxes moved by the learned offsets, as arrays for [HitTable].
 * Built on the main thread when the table is adopted, never during a touch; immutable afterwards.
 */
class KeyHit private constructor(
    private val keys: Array<Key>,
    private val table: HitTable,
    private val offsetX: IntArray,
    private val offsetY: IntArray,
    /** the offsets table this was made from */
    val source: OffsetTable,
    val keyboard: Keyboard,
) {
    /** the key for the touch point (keyboard coordinates, like [Key.isOnKey]); [stock] if there is no rectangle at all */
    fun detect(x: Int, y: Int, stock: Key): Key {
        val i = table.detect(x, y)
        return if (i < 0) stock else keys[i]
    }

    /** [Key.squaredDistanceToEdge] of the key's moved rectangle: the hysteresis of a move off the current key has to agree with the decision */
    fun squaredDistanceToEdge(key: Key, x: Int, y: Int): Int {
        for (i in keys.indices) if (keys[i] === key) return key.squaredDistanceToEdge(x - offsetX[i], y - offsetY[i])
        return key.squaredDistanceToEdge(x, y)
    }

    val size get() = keys.size
    fun left(i: Int) = table.left(i)
    fun top(i: Int) = table.top(i)
    fun right(i: Int) = table.right(i)
    fun bottom(i: Int) = table.bottom(i)

    companion object {
        /** Null if no key is moved by a whole pixel (then the stock detection is used as it is). */
        fun build(keyboard: Keyboard, offsets: OffsetTable, mapKey: (Int) -> Int, forceEngine: Boolean = false): KeyHit? {
            val list = keyboard.sortedKeys
            val n = list.size
            val keys = Array(n) { list[it] }
            val ox = IntArray(n); val oy = IntArray(n)
            var moved = false
            val rects = ArrayList<IntArray>(n)
            val cx = FloatArray(n); val cy = FloatArray(n)
            for (i in 0 until n) {
                val key = keys[i]
                val o = offsets[mapKey(key.code)]
                if (o != null) { ox[i] = Math.round(o.x); oy[i] = Math.round(o.y) }
                if (ox[i] != 0 || oy[i] != 0) moved = true
                val hb = key.hitBox
                rects.add(intArrayOf(hb.left + ox[i], hb.top + oy[i], hb.right + ox[i], hb.bottom + oy[i]))
                // the centre the offset is relative to: the centre of the full cell, as in the key table of the statistics
                cx[i] = key.x + key.width / 2f + (o?.x ?: 0f); cy[i] = key.y + (key.height + keyboard.mVerticalGap) / 2f + (o?.y ?: 0f)
            }
            if (!moved && !forceEngine) return null
            val table = HitTable(IntArray(n) { rects[it][0] }, IntArray(n) { rects[it][1] }, IntArray(n) { rects[it][2] }, IntArray(n) { rects[it][3] },
                cx, cy, IntArray(n) { keys[it].code }, BooleanArray(n) { keys[it].isSpacer })
            return KeyHit(keys, table, ox, oy, offsets, keyboard)
        }
    }
}
