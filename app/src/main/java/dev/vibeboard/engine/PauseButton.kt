// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import helium314.keyboard.latin.R

/**
 * How the strip's button that holds the key targets still looks and reads in each of its three states ([KeyPriors.PauseState]), like Shift's: the arrows
 * (the key targets move), the pause bars (still for the next key), the pause bars with a bar under them (still until tapped again).
 */
object PauseButton {
    @JvmStatic fun icon(s: KeyPriors.PauseState): Int = when (s) {
        KeyPriors.PauseState.OFF -> R.drawable.ic_vb_key_targets
        KeyPriors.PauseState.ONE_SHOT -> R.drawable.ic_vb_key_targets_once
        KeyPriors.PauseState.LOCKED -> R.drawable.ic_vb_key_targets_locked
    }

    /** the content description and the text shown by a long press */
    @JvmStatic fun text(s: KeyPriors.PauseState): Int = when (s) {
        KeyPriors.PauseState.OFF -> R.string.key_targets_hold_off
        KeyPriors.PauseState.ONE_SHOT -> R.string.key_targets_hold_once
        KeyPriors.PauseState.LOCKED -> R.string.key_targets_hold_locked
    }

    /** full color while the key targets are held still, dimmed while they move (like the toolbar's other toggles when off) */
    @JvmStatic fun bright(s: KeyPriors.PauseState): Boolean = s != KeyPriors.PauseState.OFF
}
