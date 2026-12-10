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

    /**
     * THE way the gate is set from a field ([VbCollect] calls it when a field starts and when the incognito switch changes): the row that decides is [effectiveClass]; the two switches are read
     * from [p] (a row's default when nothing is stored, or when there are no preferences), and [wordsExplicit] says whether the words switch is stored on. [keepsNothing] is the collector's: true in
     * the private classes (password, no-learning, incognito), where nothing general is kept.
     */
    @JvmStatic fun applyGate(fieldClass: FieldClass, suspended: Boolean, keepsNothing: Boolean, p: SharedPreferences?) {
        val cls = effectiveClass(fieldClass, suspended)
        val positions = if (p == null) cls == FieldClass.NORMAL else on(cls, Kind.POSITIONS, p)
        val words = if (p == null) defaultOf(cls, Kind.WORDS) else on(cls, Kind.WORDS, p)
        val stored = p != null && explicitOn(cls, Kind.WORDS, p)
        Keep.setField(keepsNothing, fieldClass == FieldClass.PASSWORD, positions, words, cls, stored)
    }

    @Volatile private var positions = true
    @Volatile private var words = true

    /** the open field's key positions teach the touch model (the ordinary field: true) */
    @JvmStatic fun positionsHere(): Boolean = positions
    /** the open field's words are learned (the ordinary field: true) */
    @JvmStatic fun wordsHere(): Boolean = words

    @Volatile private var explicit = false
    /** the open field's "learn words here" switch is stored and on (the key exists in the preferences and is true: the person turned it on; a default does not count): the stores that always refused address fields, the keyboard's own app and the lock screen lift that refusal only then */
    @JvmStatic fun wordsExplicit(): Boolean = explicit

    /** whether the switch of [kind] of [cls] is stored in [p] and on (an ordinary field: false, it has no row) */
    @JvmStatic fun explicitOn(cls: FieldClass, kind: Kind, p: SharedPreferences): Boolean = keyOf(cls, kind)?.let { p.contains(it) && p.getBoolean(it, false) } ?: false

    @Volatile private var cls = FieldClass.NORMAL

    /** the row that decides for the open field ([effectiveClass]; NORMAL until a field has set it): the stores that refuse the lock screen or the keyboard's own app unless that class's words switch is on ask it */
    @JvmStatic fun classHere(): FieldClass = cls

    /** [Keep.setField] only */
    internal fun set(positionsOn: Boolean, wordsOn: Boolean, effective: FieldClass = FieldClass.NORMAL, wordsStored: Boolean = false) { positions = positionsOn; words = wordsOn; cls = effective; explicit = wordsStored }
}
