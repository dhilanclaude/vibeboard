// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.layout

/**
 * The learned data of the keyboard (touch statistics, the landing offsets built from them, the posture sums, the samples) is kept per KEY CELL, named by the letter that the
 * layout file puts there: "changing what a key does does not change your aim" (owner, 2026-12-03). With a [KeyOverrides] change a cell types another letter than it was
 * learned under; this map says which cell a typed letter belongs to, so that
 *  - what is stored goes in under the cell's letter ([toCell]), and
 *  - what is read back for a key goes to the key that now types that cell's letter ([fromCell]).
 * Everything outside the stores (the decoder, the key priors, the language model, the keyboard's keys) works on the letters as typed. With no changes both are the identity,
 * so a store is byte-identical to one made without the feature, and a reset of the letters gives every cell its own data back with nothing copied or deleted.
 *
 * Letters are lower-case code points ([dev.vibeboard.collect.VbTouch.mapKey]); every other code (space, comma, digits, ...) maps to itself.
 */
object CellMap {
    private class Maps(val toCell: Map<Int, Int>, val fromCell: Map<Int, Int>)
    private val none = Maps(emptyMap(), emptyMap())

    @Volatile private var layout: String? = null
    @Volatile private var cached: Maps = none

    /** called when the overrides change (letters, [FnKeys]) */
    fun invalidate() { layout = null; cached = none }

    /**
     * The cells of letters changed on [layoutName] ([KeyOverrides]) and of the function keys whose action was changed ([FnKeys.cells]: the same rule for Shift, Backspace, ?123, comma,
     * period, space and Enter, on every layout; their codes are the statistics' own, [dev.vibeboard.collect.Keys], and never a letter's).
     */
    private fun maps(layoutName: String?): Maps {
        val m = layoutName?.let { KeyOverrides.current().of(it) }.orEmpty()
        val fn = FnKeys.cells()
        val numbers = KeyOverrides.current().of(KeyOverrides.PAGE_NUMBER_ROW) // the digits of the number row, on every layout
        if (m.isEmpty() && fn.isEmpty() && numbers.isEmpty()) return none
        val c = cached
        if (layout == layoutName && c !== none) return c
        val to = HashMap<Int, Int>(); val from = HashMap<Int, Int>()
        for ((orig, now) in m) { to[now] = orig; from[orig] = now }
        // a digit's cell: the key in it types another digit (the two cells swap) or another character (a key the statistics do not follow: the cell's data waits, and is not read as another key's)
        for ((orig, now) in numbers) if (Character.isDigit(orig)) {
            if (Character.isDigit(now)) { to[now] = orig; from[orig] = now } else from[orig] = dev.vibeboard.collect.Keys.OTHER
        }
        to.putAll(fn.toCell); from.putAll(fn.fromCell)
        val made = Maps(to, from)
        cached = made; layout = layoutName
        return made
    }

    /** the cell (the layout file's letter) of a key that types [code] on the layout named [layoutName] */
    @JvmStatic fun toCell(layoutName: String?, code: Int): Int = maps(layoutName).toCell[code] ?: code

    /** the letter that the key of the cell [cell] types now */
    @JvmStatic fun fromCell(layoutName: String?, cell: Int): Int = maps(layoutName).fromCell[cell] ?: cell

    /** whether any letter of [layoutName] is changed */
    @JvmStatic fun active(layoutName: String?): Boolean = maps(layoutName) !== none
}
