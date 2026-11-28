// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.strip

/**
 * The suggestion strip is essentially never empty: wherever HeliBoard has nothing to offer in an ordinary text field with suggestions on (the neutral strip: nothing, or the punctuation
 * list) the keyboard asks its own next-word pipeline for words: the table's and the store's sentence starts, the n-gram's followers of the words before the cursor, the model where it
 * is allowed (dev.vibeboard.predict.PredictController, request flag "neutral"). This object holds the rules that decide WHEN, as plain functions so that they can be tested.
 *
 * Stays as it was: suggestions off by the setting or by the field (password, no-learning, e-mail and address fields: the usual gates of the pipeline), next-word predictions off,
 * the app supplying its own completions, a selection (the toolbar shows), an unknown cursor (the text before it cannot be read), a batch input being made, a slow input connection and
 * languages without spaces. The paste chip keeps its place: it is put on the neutral strip first and this fill comes after it.
 */
object NeverEmpty {
    /** at most one refresh of the strip per this many ms while Backspace is held (every step reads the text before the cursor, which is a call to the editor) */
    const val HELD_REFRESH_MS = 350L
    /** the same fill is not asked twice within this time (the strip update asks once after the neutral strip was set) */
    const val DUPLICATE_MS = 300L

    fun wanted(
        suggestionsOn: Boolean, nextWordOn: Boolean, appCompletions: Boolean, composing: Boolean, selection: Boolean, cursorKnown: Boolean,
        batchInput: Boolean, slowConnection: Boolean, languageHasSpaces: Boolean,
    ): Boolean = suggestionsOn && nextWordOn && !appCompletions && !composing && !selection && cursorKnown && !batchInput && !slowConnection && languageHasSpaces

    fun heldRefreshDue(now: Long, last: Long): Boolean = now - last >= HELD_REFRESH_MS

    /** a request for the same strip object at the same cursor position was made a moment ago */
    fun duplicate(sameStrip: Boolean, cursor: Int, lastCursor: Int, now: Long, last: Long): Boolean = sameStrip && cursor == lastCursor && now - last < DUPLICATE_MS
}
