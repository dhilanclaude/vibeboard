// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/** One key: center and size of its full cell in keyboard-view pixels. [code]: lower-case letter, digit, 32 space, 44 comma, 46 period, negative = function keys. */
class Key(val code: Int, val cx: Double, val cy: Double, val w: Double, val h: Double) {
    val isLetter get() = code in 'a'.code..'z'.code
    val isDigit get() = code in '0'.code..'9'.code
    fun contains(x: Double, y: Double) = x >= cx - w / 2 && x < cx + w / 2 && y >= cy - h / 2 && y < cy + h / 2
}

/** Key rectangles of one keyboard geometry. All coordinates in px of the keyboard view; [pitch] = width of one letter-key cell. */
class KeyboardGeometry(val widthPx: Double, val pitch: Double, val keys: List<Key>) {
    val byCode: Map<Int, Key> = keys.associateBy { it.code }
    private val rowYs: List<Double> = keys.map { it.cy }.distinctBy { Math.round(it) }.sorted()

    /** Row index (0 = top row of the keyboard view) of a key, by its center height. */
    fun row(k: Key): Int = rowYs.indices.minByOrNull { Math.abs(rowYs[it] - k.cy) }!!

    /** 0 = left half, 1 = right half (as the collected statistics define the side of a tap). */
    fun hand(k: Key): Int = if (k.cx < widthPx / 2) 0 else 1

    val areaP: Double get() {
        val top = keys.minOf { it.cy - it.h / 2 }; val bottom = keys.maxOf { it.cy + it.h / 2 }
        return widthPx / pitch * (bottom - top) / pitch
    }

    /** The key whose cell contains the point, or null (a gap, or outside the keyboard). */
    fun keyAt(x: Double, y: Double): Key? {
        for (k in keys) if (k.contains(x, y)) return k
        return null
    }

    /** The key a keyboard without any correction would register for a touch: the cell containing it, else the nearest center. */
    fun printedKey(x: Double, y: Double): Key = keyAt(x, y) ?: nearest(x, y) { true }

    fun nearest(x: Double, y: Double, accept: (Key) -> Boolean): Key {
        var best: Key? = null; var bd = Double.MAX_VALUE
        for (k in keys) {
            if (!accept(k)) continue
            val d = (k.cx - x) * (k.cx - x) + (k.cy - y) * (k.cy - y)
            if (d < bd) { bd = d; best = k }
        }
        return best!!
    }

    companion object {
        /** A phone layout of HeliBoard's default shape (geometry only): number row, letter rows of 10/9/7 keys, bottom row 123 1.5 | comma 1 | space 5 | period 1.5 | Enter 1; 1080 px wide, pitch 108. */
        fun standard(): KeyboardGeometry {
            val p = 108.0; val h = 142.0
            val ys = doubleArrayOf(87.0, 229.0, 372.0, 514.0, 657.0)
            val keys = ArrayList<Key>()
            "1234567890".forEachIndexed { i, c -> keys += Key(c.code, (0.5 + i) * p, ys[0], p, h) }
            "qwertyuiop".forEachIndexed { i, c -> keys += Key(c.code, (0.5 + i) * p, ys[1], p, h) }
            "asdfghjkl".forEachIndexed { i, c -> keys += Key(c.code, (1.0 + i) * p, ys[2], p, h) }
            "zxcvbnm".forEachIndexed { i, c -> keys += Key(c.code, (2.0 + i) * p, ys[3], p, h) }
            keys += Key(-3, 0.75 * p, ys[3], 1.5 * p, h)     // shift
            keys += Key(-1, 9.25 * p, ys[3], 1.5 * p, h)     // backspace
            keys += Key(-4, 0.75 * p, ys[4], 1.5 * p, h)     // 123
            keys += Key(44, 2.0 * p, ys[4], p, h)            // comma
            keys += Key(32, 5.0 * p, ys[4], 5 * p, h)        // space
            keys += Key(46, 8.25 * p, ys[4], 1.5 * p, h)     // period
            keys += Key(-2, 9.5 * p, ys[4], p, h)            // enter
            return KeyboardGeometry(10 * p, p, keys)
        }

        /** From an export profile's key table rows [code, cx, cy, cell_width, cell_height]. */
        fun fromKeyTable(widthPx: Double, pitch: Double, rows: List<List<Double>>): KeyboardGeometry =
            KeyboardGeometry(widthPx, pitch, rows.map { Key(it[0].toInt(), it[1], it[2], it[3], it[4]) })
    }
}
