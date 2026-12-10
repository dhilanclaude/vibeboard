package dev.vibeboard.engine

import android.content.SharedPreferences
import dev.vibeboard.collect.FieldClass

/**
 * "Key shapes by field type" (Settings > Typing accuracy): the two switches the keyboard keeps for each class of text field it tells apart.
 *  - shapes: "use learned key shapes" (the key centers and sizes learned from the user's taps, with no context: drawn, and deciding the tap);
 *  - shift:  "shift keys with what you type" (the prior with context: keys move with the letters typed so far).
 * The defaults are what the keyboard did before this page existed, so nothing changes until a switch is flipped:
 *  - the machinery classes (private fields, incognito) have both on; flipping one off turns that part off in such a field ([KeyPriors.classLearned], [KeyPriors.classMove]);
 *  - the other classes have both off, except the web-address row (its two switches keep their old stored keys and defaults: shapes on, shift off);
 *    flipping one on there makes the keyboard use learned shapes / context in that class, reading the typed text in memory only (nothing is kept, learned or logged there: [Keep]).
 * This page does not change where the keyboard LEARNS. Stored keys of the web-address row are the old ones and never renamed.
 */
object FieldShapes {
    enum class Row(val cls: FieldClass, val shapesKey: String, val shiftKey: String, val shapesDefault: Boolean, val shiftDefault: Boolean) {
        PASSWORD(FieldClass.PASSWORD, "vb_shapes_password", "vb_shift_password", false, false),
        EMAIL(FieldClass.EMAIL, "vb_shapes_email", "vb_shift_email", false, false),
        WEB(FieldClass.URI, KeyPriors.URL_PREF, KeyPriors.URL_MOVE_PREF, KeyPriors.URL_DEFAULT, KeyPriors.URL_MOVE_DEFAULT),
        PRIVATE(FieldClass.NO_LEARNING, "vb_shapes_private", "vb_shift_private", true, true),
        INCOGNITO(FieldClass.INCOGNITO, "vb_shapes_incognito", "vb_shift_incognito", true, true),
        OWN_APP(FieldClass.OWN_APP, "vb_shapes_own_app", "vb_shift_own_app", false, false),
        UNKNOWN(FieldClass.UNKNOWN, "vb_shapes_unknown", "vb_shift_unknown", false, false),
        LOCKED(FieldClass.LOCKED, "vb_shapes_locked", "vb_shift_locked", false, false);
    }

    @JvmField val rows: List<Row> = Row.values().toList()

    /** the row of a field class; null for an ordinary field (it has no switch: both are on) */
    @JvmStatic fun rowOf(cls: FieldClass): Row? = rows.firstOrNull { it.cls == cls }

    @JvmStatic fun shapesOn(cls: FieldClass, p: SharedPreferences): Boolean = rowOf(cls)?.let { p.getBoolean(it.shapesKey, it.shapesDefault) } ?: true
    @JvmStatic fun shiftOn(cls: FieldClass, p: SharedPreferences): Boolean = rowOf(cls)?.let { p.getBoolean(it.shiftKey, it.shiftDefault) } ?: true

    /** the setting values of every row, for the defaults table (key to default) */
    @JvmStatic fun defaults(): Map<String, Boolean> = rows.flatMap { listOf(it.shapesKey to it.shapesDefault, it.shiftKey to it.shiftDefault) }.toMap()
}
