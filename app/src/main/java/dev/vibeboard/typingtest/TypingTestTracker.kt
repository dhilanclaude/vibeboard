// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typingtest

/**
 * Counts, for ONE phrase of the typing test, what the keyboard did, from the calls it makes on the test field's input connection (the field passes them on
 * as they come). Text is only compared in memory against the words of the known target and never kept: what leaves is counts.
 *
 *  - Backspace: a delete key event, a one-character delete before the cursor, or the composing word getting shorter. A delete of several characters that is not
 *    followed by a commit in the same batch counts as one backspace (a word delete).
 *  - Correction: the keyboard put another word where the user's letters were: a commit whose word is not the composing word (autocorrection), or a commit that
 *    replaces text it first deleted (a repair of an earlier word). Judged against the target: FIXED (the new word is a target word, the old one was not),
 *    BROKE (the old word was a target word, the new one is not), OTHER (neither, or both). A [reverts] is a correction that puts back what the previous
 *    correction had replaced (the user undid it); it is not counted as a correction again.
 *  - Time: from the first call to the last (the press on "Next" does not count).
 */
class TypingTestTracker(target: String, private val now: () -> Long) {
    private val targetWords: Set<String> = TypingTestScore.words(target).toSet()
    private var composing = ""
    private var pendingDeleted: String? = null
    private var lastX = ""; private var lastW = ""
    var backspaces = 0; private set
    var corrections = 0; private set
    var fixed = 0; private set
    var broke = 0; private set
    var other = 0; private set
    var reverts = 0; private set
    var events = 0; private set
    private var firstMs = -1L
    private var lastMs = -1L

    /** milliseconds from the first to the last call (0 when there was at most one) */
    val activeMs: Long get() = if (firstMs < 0) 0 else lastMs - firstMs

    private fun touch() { val t = now(); if (firstMs < 0) firstMs = t; lastMs = t; events++ }

    private fun lastWord(s: String): String {
        val parts = TypingTestScore.clean(s).split(' ').filter { it.isNotEmpty() }
        return if (parts.isEmpty()) "" else TypingTestScore.wordKey(parts.last())
    }
    private fun firstWord(s: String): String {
        val parts = s.trim().split(' ').filter { it.isNotEmpty() }
        return if (parts.isEmpty()) "" else TypingTestScore.wordKey(parts.first())
    }

    fun onKeyBackspace() { touch(); flush(); backspaces++ }

    fun onSetComposing(text: String) {
        touch()
        if (composing.isNotEmpty() && text.length < composing.length && composing.startsWith(text)) backspaces++
        composing = text
    }

    /** a delete around the cursor; [deleted] is the text that was before the cursor and is gone now (may be empty when unknown) */
    fun onDelete(before: Int, deleted: String) {
        touch()
        if (before <= 0) return
        flush()
        if (before == 1) { backspaces++; return }
        pendingDeleted = deleted
    }

    fun onCommit(text: String) {
        touch()
        val newWord = firstWord(text)
        val old = pendingDeleted?.let { lastWord(it) } ?: TypingTestScore.wordKey(composing)
        pendingDeleted = null
        composing = ""
        if (old.isNotEmpty() && newWord.isNotEmpty() && old != newWord) {
            if (old == lastW && newWord == lastX) { reverts++; lastX = ""; lastW = ""; return }
            corrections++
            val oldRight = old in targetWords; val newRight = newWord in targetWords
            when {
                newRight && !oldRight -> fixed++
                oldRight && !newRight -> broke++
                else -> other++
            }
            lastX = old; lastW = newWord
        }
    }

    /** the end of one batch of calls: a bigger delete that no commit followed was a word delete */
    fun onBatchEnd() = flush()

    private fun flush() { if (pendingDeleted != null) { backspaces++; pendingDeleted = null; composing = "" } }
}
