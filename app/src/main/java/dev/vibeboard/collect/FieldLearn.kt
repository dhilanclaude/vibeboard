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

    /** what the "Learn words here" switch of a row shows: [PARTIAL] is shown as off with its own subtitle (0.4.0 learned capitals and history there, not the personal dictionary) */
    enum class WordsState { OFF, PARTIAL, ON }

    /**
     * The rows where 0.4.0 learned only PART of the words by default: the old general gate was open (capitals, history, previous-message memory), but the personal store refused the
     * class ([VbPersonal.allowed], [VbPersonal.addressAllowed], learnBase): web-address fields, the keyboard's own fields and the lock screen. They lift only on a stored ON
     * ([wordsExplicit]). The e-mail row learned whole addresses (all its switch can add), the unlabeled row learned everything the store can, the private rows nothing: plain on/off.
     */
    @JvmStatic fun partialWordsRow(row: FieldShapes.Row): Boolean = row == FieldShapes.Row.WEB || row == FieldShapes.Row.OWN_APP || row == FieldShapes.Row.LOCKED

    /**
     * THE state the page shows for the "Learn words here" switch of [row]: a stored value is ON (true) or OFF (false) and stays so; with the key absent a partial row is [WordsState.PARTIAL]
     * (the untouched 0.4.0 behavior; the switch shows off), any other row its default. Only the page and the tests read the state; the learning itself reads [on] and [wordsExplicit].
     */
    @JvmStatic fun wordsState(row: FieldShapes.Row, p: SharedPreferences): WordsState = when {
        p.contains(row.wordsKey) -> if (p.getBoolean(row.wordsKey, row.wordsDefault)) WordsState.ON else WordsState.OFF
        partialWordsRow(row) -> WordsState.PARTIAL
        row.wordsDefault -> WordsState.ON
        else -> WordsState.OFF
    }

    /** the tap on the switch: everything on (partial or off), and from there fully off; a stored state never returns to partial */
    @JvmStatic fun nextWords(state: WordsState): WordsState = if (state == WordsState.ON) WordsState.OFF else WordsState.ON

    /** whether the switch is drawn on: only when everything is learned */
    @JvmStatic fun shownOn(state: WordsState): Boolean = state == WordsState.ON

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
