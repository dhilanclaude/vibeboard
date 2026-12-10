package dev.vibeboard.typing

/**
 * An address bar that completes what is typed (Firefox) shows the completion as highlighted text after the typed letters and restarts the input
 * connection when it does. The new connection reports the completion as ordinary text before the cursor and no selection, while the editor still
 * treats it as a completion: a letter that starts a new composition lands after it. Other keyboards replace it, as the user expects.
 *
 * The keyboard notes, at a restart of the same address bar while it was composing a word, the word and the cursor it believed. After the read of the
 * restarted field, [detect] finds out whether the text before the cursor is that word followed by more text and the cursor now at the end of it: that
 * tail is the completion. The first key after that either removes it (a letter, or a digit) or leaves all of it but one character for Backspace to take.
 */
class UrlCompletion {
    private var word: String? = null
    private var cursor = -1
    private var length = 0

    /** [word] is what was being composed and [cursor] the believed cursor, at a restart of the same field; null, or no composing, forgets */
    fun note(word: String?, cursor: Int) {
        this.word = if (word.isNullOrEmpty() || cursor < word.length) null else word
        this.cursor = cursor
        this.length = 0
    }

    fun clear() { word = null; length = 0 }

    /** true between the restart and the first key: a completion may be waiting to be found by [detect] */
    fun noted() = word != null

    /** the length of the completion found by [detect], 0 when none */
    fun length() = length

    /**
     * [before] is the text before the cursor as read from the restarted field (at least back to the start of the word), [selStart]/[selEnd] its selection.
     * @return the length of the completion (the text the editor added after the believed cursor), or 0
     */
    fun detect(before: CharSequence?, selStart: Int, selEnd: Int): Int {
        length = 0
        val w = word ?: return 0
        if (before == null || selStart != selEnd || selStart <= cursor || selStart - cursor > MAX_COMPLETION) return 0
        val wordStart = cursor - w.length
        val offset = selStart - before.length // the position of before[0]
        if (offset > wordStart || before.length < selStart - wordStart) return 0
        val typed = before.subSequence(wordStart - offset, cursor - offset)
        if (!typed.toString().equals(w, ignoreCase = true)) return 0
        length = selStart - cursor
        return length
    }

    companion object { const val MAX_COMPLETION = 255 }
}
