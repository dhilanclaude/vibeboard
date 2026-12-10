// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

/**
 * The words of a password field, for its row's "learn words here" switch ([dev.vibeboard.collect.FieldLearn]). The keyboard does not compose words in a password field (no
 * suggestions, no word state), so with the switch on the typed characters go through this small recorder: letters and apostrophes between separators are a run; a separator
 * (a space or a mark) or the end of the field commits the run to [learn], which is the same path as any typed word (InputLogic.vbLearnWord and its gates). A run that holds
 * anything else (a digit, a symbol, an emoji) is no word and is dropped at its separator, so "Tr0ub4dor" teaches nothing. A run longer than [MAX_RUN] is dropped too.
 *
 * Memory only, one per InputLogic, main thread. What is held is the run being typed and nothing else; it is dropped at [reset] (a field change, a cursor jump, a deletion of
 * more than one character) and when it is committed. Nothing here reads the editor, writes a trace or a log, or counts anything.
 */
class PasswordWords(private val isSeparator: (Int) -> Boolean, private val learn: (String) -> Unit) {
    private val run = StringBuilder()
    private var poisoned = false

    /** whether a run is being held (tests, and the caller's cheap "nothing to do") */
    fun active(): Boolean = run.isNotEmpty() || poisoned

    /** the user typed [codePoint] */
    fun typed(codePoint: Int) {
        when {
            Character.isLetter(codePoint) || codePoint == '\''.code || codePoint == '’'.code -> {
                if (!poisoned) {
                    if (run.length >= MAX_RUN) { run.setLength(0); poisoned = true } else run.appendCodePoint(codePoint)
                }
            }
            isSeparator(codePoint) || Character.isWhitespace(codePoint) -> commit()
            else -> { run.setLength(0); poisoned = true }   // a digit or a symbol inside the run: no word until the next separator
        }
    }

    /** Backspace: the last letter of the run goes (nothing is known about a character before the run) */
    fun backspace() {
        if (poisoned) return
        if (run.isNotEmpty()) run.setLength(run.length - Character.charCount(run.codePointBefore(run.length)))
    }

    /** the field ends: the run being typed is a word */
    fun fieldEnded() = commit()

    /** the run is dropped, nothing is learned (a field change, the cursor moved, text was deleted or pasted) */
    fun reset() { run.setLength(0); poisoned = false }

    private fun commit() {
        val word = if (poisoned) null else run.toString().trim('\'', '’')
        run.setLength(0); poisoned = false
        if (word != null && word.length >= MIN_WORD && word.any { Character.isLetter(it) }) learn(word)
    }

    companion object {
        const val MAX_RUN = 40
        const val MIN_WORD = 2
    }
}
