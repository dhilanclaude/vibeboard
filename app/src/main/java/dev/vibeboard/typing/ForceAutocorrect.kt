// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

/**
 * The "Force autocorrect" toolbar key (docs/engine-decoder.md, "Force autocorrect"): autocorrection in fields where the keyboard does not correct by itself
 * (a single-line field that does not ask for it, an e-mail or web-address field, a field that asked for no suggestions), until the keyboard closes.
 *
 * It lifts only the field's restriction: the main "Autocorrect" setting still has to be on, and a password field is never corrected. A field that asked for no
 * suggestions gets them while it is on (as with "Always show suggestions": nothing is learned there). Memory only: nothing is stored, and the key is off whenever
 * the keyboard opens. LatinIME turns it off when the keyboard window is hidden ([reset]); it stays on while the keyboard moves from one field to the next.
 */
object ForceAutocorrect {
    @Volatile private var on = false

    @JvmStatic fun isOn(): Boolean = on

    /** the key was tapped: on becomes off and off on; returns the new state */
    @JvmStatic fun toggle(): Boolean { on = !on; return on }

    /** the keyboard closed: off; returns whether it was on (the settings of the field are then loaded again) */
    @JvmStatic fun reset(): Boolean { val was = on; on = false; return was }

    /** whether a field with these attributes is corrected because of the key (the field's own rules are applied besides) */
    @JvmStatic fun lifts(passwordField: Boolean): Boolean = on && !passwordField

    fun resetForTest() { on = false }
}
