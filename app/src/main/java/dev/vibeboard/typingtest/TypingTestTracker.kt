// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typingtest

/**
 * Counts, for ONE phrase of the typing test, what the keyboard did and what the person did to fix things, from the calls the keyboard makes on the test field's
 * input connection (the field passes them on as they come) and from the field's cursor. Text is only compared in memory against the words of the known target and
 * never kept: what leaves is counts.
 *
 *  - Backspace: a delete key event, a one-character delete before the cursor, or the composing word getting shorter; each is put in ONE class: it undid the
 *    keyboard's correction ([bksRevert]: the first backspace after a correction, before anything was typed), it deleted two or more characters at once, a word delete
 *    ([bksWord]), or it deleted the person's own fresh typing ([bksTypo], the rest). [backspaces] is their sum.
 *  - Correction: the keyboard put another word where the user's letters were: a commit whose word is not the composing word (autocorrection), or a commit that
 *    replaces text it first deleted (a repair of an earlier word). Judged against the target: FIXED (the new word is a target word, the old one was not),
 *    BROKE (the old word was a target word, the new one is not), OTHER (neither, or both). A [reverts] is a correction that puts back what the previous
 *    correction had replaced (the user undid it); it is not counted as a correction again.
 *  - What stood at commit ([committedText]): the text as the keyboard committed it, word by word, after its own correction and before any later edit by the person.
 *    A commit that only puts back a word the person re-opened (backspacing into it, or a re-opened composing region) or that is made while the cursor is in earlier
 *    text is an edit by the person and is not added; a repair the keyboard itself makes of an earlier word replaces it. A last word still being composed when the
 *    phrase is finished ([finish]) stands as it is.
 *  - Cursor: [cursorMoves] counts the times the cursor went from the end of the text into earlier text; [cursorWords] the distinct words (by place) that were edited
 *    while it was there. The caller reports the cursor with [onCursor].
 *  - Time: [activeMs] runs from the first call to the last (the press on "Next" does not count) MINUS the times the test screen was not in the foreground
 *    (another app, the notification shade, the screen off; see [onForeground]); [totalMs] is the whole span, away time included.
 */
class TypingTestTracker(target: String, private val now: () -> Long) {
    private val targetWords: Set<String> = TypingTestScore.words(target).toSet()
    private var composing = ""
    private var pendingDeleted: String? = null
    private var lastX = ""; private var lastW = ""
    private val committed = StringBuilder()
    private var rewound = false
    private var justCorrected = false
    private var away = false
    private var curWord = 0
    private val awayWords = HashSet<Int>()
    private var finished = false
    var bksRevert = 0; private set
    var bksTypo = 0; private set
    var bksWord = 0; private set
    val backspaces: Int get() = bksRevert + bksTypo + bksWord
    var corrections = 0; private set
    var fixed = 0; private set
    var broke = 0; private set
    var other = 0; private set
    var reverts = 0; private set
    var events = 0; private set
    var cursorMoves = 0; private set
    val cursorWords: Int get() = awayWords.size
    private var firstMs = -1L
    private var lastMs = -1L

    /** the times the screen was away, as start to end pairs ([awaySince] is the start of one that is still going on) */
    private val awaySpans = ArrayList<LongArray>()
    private var awaySince = -1L

    /** milliseconds from the first to the last call, away time included (0 when there was at most one) */
    val totalMs: Long get() = if (firstMs < 0) 0 else lastMs - firstMs

    /** [totalMs] without the time the screen was not in the foreground in between: this is the time the person spent typing (speed is computed from it) */
    val activeMs: Long get() {
        if (firstMs < 0) return 0
        var away = 0L
        for (s in awaySpans) away += overlap(s[0], s[1])
        if (awaySince >= 0) away += overlap(awaySince, lastMs)
        return (lastMs - firstMs - away).coerceAtLeast(0)
    }
    private fun overlap(a: Long, b: Long): Long = (minOf(b, lastMs) - maxOf(a, firstMs)).coerceAtLeast(0)

    /** the test screen left the foreground ([foreground] false: another app, the notification shade, the screen off) or came back; away time is not typing time */
    fun onForeground(foreground: Boolean) {
        val t = now()
        if (!foreground) { if (awaySince < 0) awaySince = t }
        else if (awaySince >= 0) { awaySpans.add(longArrayOf(awaySince, t)); awaySince = -1L }
    }

    /** the text as the keyboard committed it (see the class comment); complete after [finish] */
    fun committedText(): String = committed.toString()

    private fun touch() { val t = now(); if (firstMs < 0) firstMs = t; lastMs = t; events++ }

    private fun lastWord(s: String): String {
        val parts = TypingTestScore.clean(s).split(' ').filter { it.isNotEmpty() }
        return if (parts.isEmpty()) "" else TypingTestScore.wordKey(parts.last())
    }
    private fun firstWord(s: String): String {
        val parts = s.trim().split(' ').filter { it.isNotEmpty() }
        return if (parts.isEmpty()) "" else TypingTestScore.wordKey(parts.first())
    }

    /** one deletion by the person (a key event or a one-character delete) */
    private fun userBackspace() {
        if (composing.isEmpty() && committed.isNotEmpty() && !away) rewound = true
        if (away) awayWords.add(curWord)
        if (justCorrected) { bksRevert++; justCorrected = false } else bksTypo++
    }

    fun onKeyBackspace() { touch(); flush(); userBackspace() }

    fun onSetComposing(text: String) {
        touch()
        if (composing.isNotEmpty() && text.length < composing.length && composing.startsWith(text)) {
            if (away) awayWords.add(curWord)
            if (composing.length - text.length >= 2) bksWord++ else if (justCorrected) { bksRevert++; justCorrected = false } else bksTypo++
        } else if (text.length > composing.length) {
            justCorrected = false
            if (away) awayWords.add(curWord)
        }
        composing = text
    }

    /** the keyboard re-opens text as the composing word (a word the person backspaced into): a commit that follows puts it back, it is not a new word */
    fun onSetComposingRegion(start: Int, end: Int) {
        touch()
        if (end <= start || committed.isEmpty() || away) return
        rewound = true
        val last = committed.toString().trimEnd().substringAfterLast(' ')   // the re-opened word is the last committed one: the next shorter composing text is a backspace
        if (last.length == end - start) composing = last
    }

    /** a delete around the cursor; [deleted] is the text that was before the cursor and is gone now (may be empty when unknown) */
    fun onDelete(before: Int, deleted: String) {
        touch()
        if (before <= 0) return
        flush()
        if (before == 1) { userBackspace(); return }
        pendingDeleted = deleted
    }

    /** the cursor is at [pos] in a text of [length] characters, in the word with the number [wordIndex] (spaces before it); called before every edit and when the selection changes */
    fun onCursor(pos: Int, length: Int, wordIndex: Int) {
        val nowAway = pos < length
        if (nowAway && !away) { touch(); cursorMoves++; if (composing.isNotEmpty() && !rewound) committed.append(composing); composing = "" }   // moving the cursor away ends the composing word
        away = nowAway
        curWord = wordIndex
    }

    fun onCommit(text: String) {
        touch()
        val newWord = firstWord(text)
        val pend = pendingDeleted
        val old = pend?.let { lastWord(it) } ?: TypingTestScore.wordKey(composing)
        val composingBefore = composing
        pendingDeleted = null
        composing = ""
        // A Backspace the keyboard answers with a commit, not with a key event: (1) after a word and its space, it deletes both and commits the word again without the
        // space (which re-opens it; the word may differ from what stood, as after a correction: that is the person undoing the correction); (2) with a single composing
        // character left it commits an empty text. Seen on a device (typing test, real keyboard): neither was counted before.
        val reopened = pend != null && pend.isNotEmpty() && pend.last().isWhitespace() && text.isNotEmpty() && !text.last().isWhitespace()
        val emptied = pend == null && text.isEmpty() && composingBefore.isNotEmpty()
        if (reopened || emptied) {
            if (away) awayWords.add(curWord)
            if (emptied && composingBefore.length >= 2) bksWord++
            else if (justCorrected || (reopened && pend!!.trimEnd() != text)) { bksRevert++; justCorrected = false } else bksTypo++
        }
        // what stood at commit
        if (away) awayWords.add(curWord)
        else if (pend != null) {   // the keyboard repaired earlier text: its repair stands in place of what it replaced
            if (pend.isNotEmpty() && committed.endsWith(pend)) committed.setLength(committed.length - pend.length)
            committed.append(text)
        } else if (rewound) {
            val mark = text.isNotEmpty() && text.none { it.isLetterOrDigit() || it == ' ' }
            if (mark) { if (committed.endsWith(" ")) committed.setLength(committed.length - 1); committed.append(text) }
            rewound = false
        } else committed.append(text)
        // the keyboard's change of a word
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
            justCorrected = true
        }
    }

    /** the field was made again with the text typed so far (the phone was turned): the word that was being composed is part of that text now, and no edit is half done */
    fun onFieldRestarted() {
        flush()
        if (composing.isNotEmpty() && !rewound && !away) committed.append(composing)
        composing = ""; rewound = false; away = false
    }

    /** the end of one batch of calls: a bigger delete that no commit followed was a word delete */
    fun onBatchEnd() = flush()

    /** the phrase is finished: a last word that is still being composed stands as it is (once) */
    fun finish() {
        if (finished) return
        finished = true
        flush()
        if (composing.isNotEmpty() && !rewound && !away) committed.append(composing)
    }

    private fun flush() { if (pendingDeleted != null) { bksWord++; if (away) awayWords.add(curWord); pendingDeleted = null; composing = "" } }
}
