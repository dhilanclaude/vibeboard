// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.content.SharedPreferences
import dev.vibeboard.engine.FieldShapes

/**
 * The table of "Key shapes by field type": rows are the field kinds of [FieldShapes.Row], columns the four switches of a row ([Col]). This object is the whole logic of a cell (its state, what a tap
 * does, the reset), so the page only draws and the tests can run it without a screen. The stored keys and defaults are the rows' own ([FieldShapes.Row]); nothing new is stored.
 * Every cell is a plain on/off checkbox.
 */
object FieldTable {
    enum class Col(val kind: FieldLearn.Kind?) { SHAPES(null), SHIFT(null), POSITIONS(FieldLearn.Kind.POSITIONS), WORDS(FieldLearn.Kind.WORDS) }

    /** the rows in the order the page shows them */
    @JvmField val rows: List<FieldShapes.Row> = listOf(
        FieldShapes.Row.PASSWORD, FieldShapes.Row.EMAIL, FieldShapes.Row.WEB, FieldShapes.Row.PRIVATE, FieldShapes.Row.INCOGNITO,
        FieldShapes.Row.OWN_APP, FieldShapes.Row.LOCKED, FieldShapes.Row.UNKNOWN)

    @JvmStatic fun key(row: FieldShapes.Row, col: Col): String = when (col) {
        Col.SHAPES -> row.shapesKey; Col.SHIFT -> row.shiftKey; Col.POSITIONS -> row.posKey; Col.WORDS -> row.wordsKey
    }

    @JvmStatic fun default(row: FieldShapes.Row, col: Col): Boolean = when (col) {
        Col.SHAPES -> row.shapesDefault; Col.SHIFT -> row.shiftDefault; Col.POSITIONS -> row.posDefault; Col.WORDS -> row.wordsDefault
    }

    /** whether turning the cell ON asks first (the strong warning of "Learn words" in password, private and incognito rows; [FieldLearn.needsWarning] decides) */
    @JvmStatic fun asksFirst(row: FieldShapes.Row, col: Col): Boolean = col.kind != null && FieldLearn.needsWarning(row, col.kind, true)

    /** whether the cell is on: its stored value, else the row's default */
    @JvmStatic fun isOn(row: FieldShapes.Row, col: Col, p: SharedPreferences): Boolean = p.getBoolean(key(row, col), default(row, col))

    /**
     * The tap: stores the opposite of what the cell shows. Returns false (nothing written) when turning it on asks first ([asksFirst]) and the person has not [confirmed]; the page then
     * opens the warning and calls again with [confirmed] true. Turning off never asks.
     */
    @JvmStatic fun tap(p: SharedPreferences, row: FieldShapes.Row, col: Col, confirmed: Boolean): Boolean {
        val to = !isOn(row, col, p)
        if (to && asksFirst(row, col) && !confirmed) return false
        p.edit().putBoolean(key(row, col), to).apply()
        return true
    }

    /** every key of the table */
    @JvmStatic fun allKeys(): List<String> = rows.flatMap { r -> Col.values().map { key(r, it) } }

    /** the switch below the table ("Move keys in address-bar searches", docs section 217): not a cell, but "Reset to defaults" on the page covers it */
    const val SEARCH_KEY = dev.vibeboard.engine.KeyPriors.URL_SEARCH_PREF

    /**
     * Reset to defaults: every cell, and the switch below the table, go back to their defaults, by REMOVING the stored keys (not by writing the defaults), so that a later change of a default applies again.
     */
    @JvmStatic fun resetAll(p: SharedPreferences) {
        val e = p.edit()
        for (k in allKeys()) e.remove(k)
        e.remove(SEARCH_KEY)
        e.apply()
    }

    /** whether nothing of the page is overridden (no cell and not the switch below the table stored) */
    @JvmStatic fun isUntouched(p: SharedPreferences): Boolean = allKeys().none { p.contains(it) } && !p.contains(SEARCH_KEY)
}
