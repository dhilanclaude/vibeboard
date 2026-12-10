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
    /**
     * [posKey] / [wordsKey]: "learn key positions here" (the touch model only) and "learn words here" (the personal dictionary, the history, the previous-message memory,
     * learned capitals and corrections), see [dev.vibeboard.collect.FieldLearn]. Positions are off in every row; words are on in the e-mail row and the unlabeled row (as in 0.4.0; the web-address, own-app and lock-screen rows are OFF since 0.4.1: URL fragments and settings searches are noise in the history; a stored explicit choice stays),
     * and off in the private classes (password, private, incognito). The stores that always refused an address field, the own app
     * or the lock screen keep refusing there unless the switch is stored explicitly on ([dev.vibeboard.collect.FieldLearn.wordsExplicit]). The ordinary field has no row: both are on.
     */
    enum class Row(val cls: FieldClass, val shapesKey: String, val shiftKey: String, val shapesDefault: Boolean, val shiftDefault: Boolean,
                   val posKey: String, val wordsKey: String, val posDefault: Boolean = false, val wordsDefault: Boolean = false) {
        PASSWORD(FieldClass.PASSWORD, "vb_shapes_password", "vb_shift_password", false, false, "vb_learn_pos_password", "vb_learn_words_password"),
        EMAIL(FieldClass.EMAIL, "vb_shapes_email", "vb_shift_email", false, false, "vb_learn_pos_email", "vb_learn_words_email", wordsDefault = true),
        WEB(FieldClass.URI, KeyPriors.URL_PREF, KeyPriors.URL_MOVE_PREF, KeyPriors.URL_DEFAULT, KeyPriors.URL_MOVE_DEFAULT, "vb_learn_pos_web", "vb_learn_words_web"),
        PRIVATE(FieldClass.NO_LEARNING, "vb_shapes_private", "vb_shift_private", true, true, "vb_learn_pos_private", "vb_learn_words_private"),
        INCOGNITO(FieldClass.INCOGNITO, "vb_shapes_incognito", "vb_shift_incognito", true, true, "vb_learn_pos_incognito", "vb_learn_words_incognito"),
        OWN_APP(FieldClass.OWN_APP, "vb_shapes_own_app", "vb_shift_own_app", false, false, "vb_learn_pos_own_app", "vb_learn_words_own_app"),
        UNKNOWN(FieldClass.UNKNOWN, "vb_shapes_unknown", "vb_shift_unknown", false, false, "vb_learn_pos_unknown", "vb_learn_words_unknown", wordsDefault = true),
        LOCKED(FieldClass.LOCKED, "vb_shapes_locked", "vb_shift_locked", false, false, "vb_learn_pos_locked", "vb_learn_words_locked");
    }

    @JvmField val rows: List<Row> = Row.values().toList()

    /** the row of a field class; null for an ordinary field (it has no switch: both are on) */
    @JvmStatic fun rowOf(cls: FieldClass): Row? = rows.firstOrNull { it.cls == cls }

    @JvmStatic fun shapesOn(cls: FieldClass, p: SharedPreferences): Boolean = rowOf(cls)?.let { p.getBoolean(it.shapesKey, it.shapesDefault) } ?: true
    @JvmStatic fun shiftOn(cls: FieldClass, p: SharedPreferences): Boolean = rowOf(cls)?.let { p.getBoolean(it.shiftKey, it.shiftDefault) } ?: true

    /** the setting values of every row, for the defaults table (key to default) */
    @JvmStatic fun defaults(): Map<String, Boolean> = rows.flatMap { listOf(it.shapesKey to it.shapesDefault, it.shiftKey to it.shiftDefault, it.posKey to it.posDefault, it.wordsKey to it.wordsDefault) }.toMap()
}
