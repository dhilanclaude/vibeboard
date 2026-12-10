// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.content.SharedPreferences
import dev.vibeboard.engine.FieldShapes

/**
 * The two per-field switches of "Key shapes by field type" (one pair per row of [FieldShapes.Row]):
 *  - [Kind.POSITIONS]: "Learn key positions here": the touch model only (where the user taps for each key: touch cells, tap-observation histograms, hit offsets);
 *  - [Kind.WORDS]: "Learn words here": the personal dictionary, the history, the previous-message memory, learned capitals and corrections, as in ordinary fields.
 * The defaults are today's behavior in every row ([FieldShapes.Row.posDefault], [FieldShapes.Row.wordsDefault]); the ordinary field has no row and has both on.
 *
 * This object only answers; what is kept is decided in one place, [Keep], which reads the state of the open field set here ([set], called by [Keep.setField], which
 * the collection runtime calls once when a field starts and whenever the gate is set again). Nothing in this file reads a field's text or taps.
 */
object FieldLearn {
    enum class Kind { POSITIONS, WORDS }

    /** the stored key of [kind] in the row of [cls]; null for the ordinary field (no row) */
    @JvmStatic fun keyOf(cls: FieldClass, kind: Kind): String? = FieldShapes.rowOf(cls)?.let { if (kind == Kind.POSITIONS) it.posKey else it.wordsKey }

    /** the default of [kind] in the row of [cls]; true for the ordinary field */
    @JvmStatic fun defaultOf(cls: FieldClass, kind: Kind): Boolean = FieldShapes.rowOf(cls)?.let { if (kind == Kind.POSITIONS) it.posDefault else it.wordsDefault } ?: true

    /** whether [kind] is on for fields of class [cls] with the preferences [p] (an ordinary field: always) */
    @JvmStatic fun on(cls: FieldClass, kind: Kind, p: SharedPreferences): Boolean =
        FieldShapes.rowOf(cls)?.let { if (kind == Kind.POSITIONS) p.getBoolean(it.posKey, it.posDefault) else p.getBoolean(it.wordsKey, it.wordsDefault) } ?: true

    /**
     * The row that decides for a field: a password field is the password row whatever else is on; otherwise the always-incognito switch ([incognito]) makes the field an
     * incognito one; otherwise its own class.
     */
    @JvmStatic fun effectiveClass(cls: FieldClass, incognito: Boolean): FieldClass = when {
        cls == FieldClass.PASSWORD -> cls
        incognito -> FieldClass.INCOGNITO
        else -> cls
    }

    /**
     * Whether setting [kind] of [row] to [turningOn] asks first (the strong warning of the page "Key shapes by field type"): only turning ON "Learn words here" in the password,
     * private and incognito rows, where learned words could show up as suggestions elsewhere, in the learned-words list and in backups and exports. Turning off never asks;
     * no other switch asks. The page and its test use this and nothing else to decide.
     */
    @JvmStatic fun needsWarning(row: FieldShapes.Row, kind: Kind, turningOn: Boolean): Boolean =
        turningOn && kind == Kind.WORDS && (row == FieldShapes.Row.PASSWORD || row == FieldShapes.Row.PRIVATE || row == FieldShapes.Row.INCOGNITO)

    /**
     * The page changes a switch: stores [turningOn] for [kind] of [row] unless it needs the warning ([needsWarning]) and the person has not [confirmed] it. Returns whether
     * the preference was written. Cancel (or leaving the dialog) is [confirmed] false: the switch stays as it was.
     */
    @JvmStatic fun change(p: SharedPreferences, row: FieldShapes.Row, kind: Kind, turningOn: Boolean, confirmed: Boolean): Boolean {
        if (needsWarning(row, kind, turningOn) && !confirmed) return false
        p.edit().putBoolean(if (kind == Kind.POSITIONS) row.posKey else row.wordsKey, turningOn).apply()
        return true
    }

    @Volatile private var positions = true
    @Volatile private var words = true

    /** the open field's key positions teach the touch model (the ordinary field: true) */
    @JvmStatic fun positionsHere(): Boolean = positions
    /** the open field's words are learned (the ordinary field: true) */
    @JvmStatic fun wordsHere(): Boolean = words

    @Volatile private var cls = FieldClass.NORMAL

    /** the row that decides for the open field ([effectiveClass]; NORMAL until a field has set it): the stores that refuse the lock screen or the keyboard's own app unless that class's words switch is on ask it */
    @JvmStatic fun classHere(): FieldClass = cls

    /** [Keep.setField] only */
    internal fun set(positionsOn: Boolean, wordsOn: Boolean, effective: FieldClass = FieldClass.NORMAL) { positions = positionsOn; words = wordsOn; cls = effective }
}
