// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import helium314.keyboard.latin.R

/**
 * How the strip's button that holds the key targets still looks and reads in each of its three states ([KeyPriors.PauseState]). The icon never changes (the
 * diagonal arrows); like Shift the state is shown by the key's own look: dimmed while the key targets move, full color for the next key only, full color on a
 * highlighted background while they are held until tapped again. [look] gives the three at a glance.
 */
object PauseButton {
    /** the same icon in every state */
    @JvmStatic fun icon(@Suppress("UNUSED_PARAMETER") s: KeyPriors.PauseState): Int = R.drawable.ic_vb_key_targets

    /** the content description and the text shown by a long press */
    @JvmStatic fun text(s: KeyPriors.PauseState): Int = when (s) {
        KeyPriors.PauseState.OFF -> R.string.key_targets_hold_off
        KeyPriors.PauseState.ONE_SHOT -> R.string.key_targets_hold_once
        KeyPriors.PauseState.LOCKED -> R.string.key_targets_hold_locked
    }

    /** full color while the key targets are held still, dimmed while they move (like the toolbar's other toggles when off) */
    @JvmStatic fun bright(s: KeyPriors.PauseState): Boolean = s != KeyPriors.PauseState.OFF

    /** a filled background behind the icon while the hold lasts until the next tap (the Shift key's locked look); not for the one-shot */
    @JvmStatic fun highlighted(s: KeyPriors.PauseState): Boolean = s == KeyPriors.PauseState.LOCKED

    /** the key's look as (bright, highlighted): the three states differ in it, and in nothing else about the key */
    @JvmStatic fun look(s: KeyPriors.PauseState): Pair<Boolean, Boolean> = bright(s) to highlighted(s)

    /**
     * The "Lock" action of the button for TalkBack: locking needs a double tap within the system's double-tap time, and a TalkBack activation is itself the double tap that
     * clicks the button once, so the locked state was out of reach. The action holds the key targets still until the next tap, like the double tap does. Sighted use is unchanged
     * (one tap is the next key only, a double tap locks). Added once, when the button is made.
     */
    @JvmStatic fun addLockAction(view: android.view.View, label: CharSequence) {
        androidx.core.view.ViewCompat.addAccessibilityAction(view, label) { _, _ -> KeyPriors.setPauseState(KeyPriors.PauseState.LOCKED); true }
    }

    /** the alpha of the highlight over the key's own color (0 to 255) */
    const val HIGHLIGHT_ALPHA = 0x48
}
