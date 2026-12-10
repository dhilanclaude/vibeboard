// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

/**
 * "Tap in a word goes to its end" (setting `vb_tap_word_end`, off by default; docs/engine-decoder.md, "A tap in a word puts the cursor at its end"): when a tap
 * in the text puts the cursor inside a word, the keyboard moves it to the end of that word, where a word is usually continued or corrected. A second tap
 * in the same word, with the cursor already at its end, stays where it lands, so a letter inside a word can still be reached.
 *
 * Only the user's own moves count ([helium314.keyboard.latin.inputlogic.InputLogic.onUpdateSelection]: not the keyboard's echoes), and of those only what
 * looks like a tap: no selection before or after, a jump of more than one character (one step is an arrow key or a dragged handle), not right after
 * another move of the user's (the cursor handle being dragged gives a stream of them) and not right after the keyboard sent a key or wrote to the field
 * (arrow keys, Home and End, undo and the editor's reaction to a write move the cursor too, as news of the editor). The word is the keyboard's own
 * (letters and the connectors inside a word, as when suggestions resume on it); the cursor at its start or end, or outside any word, stays.
 */
object TapWordEnd {
    /** a move this soon after the keyboard sent a key or wrote to the field is the editor's, not a tap */
    const val AFTER_KEYBOARD_MS = 400L
    /** a move this soon after another move of the user's is part of a drag of the cursor handle, not a tap */
    const val DRAG_MS = 300L

    /**
     * Where the cursor goes after the user moved it from [oldStart]..[oldEnd] to [newStart]..[newEnd]: the end of the word it is in, or -1 to leave it.
     * [before] and [after]: the characters of the word before and after the new cursor; [sinceKeyboardMs]: time since the keyboard last sent a key or
     * wrote to the field; [sincePreviousMoveMs]: time since the user's previous cursor move.
     */
    @JvmStatic fun target(oldStart: Int, oldEnd: Int, newStart: Int, newEnd: Int, before: Int, after: Int, sinceKeyboardMs: Long, sincePreviousMoveMs: Long): Int {
        if (!looksLikeTap(oldStart, oldEnd, newStart, newEnd, sinceKeyboardMs, sincePreviousMoveMs)) return -1
        if (before <= 0 || after <= 0) return -1   // at the word's start or end, or outside a word
        val end = newStart + after
        return if (oldStart == end) -1 else end   // the cursor was at the end of this word: the tap goes where it lands
    }

    /** the checks that need no text (made before the text around the cursor is read) */
    @JvmStatic fun looksLikeTap(oldStart: Int, oldEnd: Int, newStart: Int, newEnd: Int, sinceKeyboardMs: Long, sincePreviousMoveMs: Long): Boolean =
        oldStart == oldEnd && newStart == newEnd && oldStart >= 0 && newStart >= 0 && Math.abs(newStart - oldStart) > 1
            && sinceKeyboardMs >= AFTER_KEYBOARD_MS && sincePreviousMoveMs >= DRAG_MS
}
