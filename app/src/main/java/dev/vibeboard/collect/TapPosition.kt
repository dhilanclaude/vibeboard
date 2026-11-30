// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.engine.KeyPriors

/**
 * Where a tap was made and which kind of key it was, for the counters `kpos.POSITION.WHO.GROUP.WHAT` (numbers only; schema 48, docs/vibeboard-collect-schema.md).
 * The counters answer one question about real typing: how often the key targets (the context) change the key at a field start, at the first letter of a word and later in a word,
 * for which keys, and how often the final text says the change was wrong. They are made where the labels of the key-target shadow are made ([KeyTargetTally.countPositions]), so they
 * follow the same measurement rules: only fields that are collected from (never a password or any other private field), only words whose final text is known, only taps made with
 * key targets in play, and nothing stored that is text: names are fixed identifiers, values are counts.
 *
 *  - POSITION: [FIELD] the first tap after a field started (or the keyboard was shown); [WORD] the first tap of any other word; [LATER] every later tap of a word.
 *  - WHO: [DECIDED] the key the keyboard decided (what was typed); [PRINTED] the key printed under the touch point (the stock detection's key).
 *  - GROUP of that key: digit, the top, home and bottom letter rows (rare letters excepted), the rare letters q z x j, space, other (punctuation, other letters, unknown).
 *  - WHAT: `taps` (taps made with key targets in play), `ready` (the context was ready for the tap), `changed` (the context changed the key from the one the plain rule gave),
 *    and of the changed taps `wrong` (the final text says the decided key was not the intended one: the labeling of the existing key counters, `keyshadow.*`), `harm` (the plain
 *    rule's key was the intended one and the decided key was not) and `help` (the decided key was the intended one and the plain rule's was not).
 */
object TapPosition {
    const val FIELD = "field"
    const val WORD = "word"
    const val LATER = "later"
    val POSITIONS = listOf(FIELD, WORD, LATER)

    const val DECIDED = "dec"
    const val PRINTED = "prt"
    val WHO = listOf(DECIDED, PRINTED)

    const val DIGIT = "digit"
    const val TOP = "top"
    const val HOME = "home"
    const val BOTTOM = "bottom"
    const val RARE = "rare"
    const val SPACE = "space"
    const val OTHER = "other"
    val GROUPS = listOf(DIGIT, TOP, HOME, BOTTOM, RARE, SPACE, OTHER)
    /** the rare letters (English: low in frequency and at the corners of the rows) */
    const val RARE_LETTERS = "qzxj"

    const val TAPS = "taps"
    const val READY = "ready"
    const val CHANGED = "changed"
    const val WRONG = "wrong"
    const val HARM = "harm"
    const val HELP = "help"
    val WHATS = listOf(TAPS, READY, CHANGED, WRONG, HARM, HELP)

    fun name(position: String, who: String, group: String, what: String) = "kpos.$position.$who.$group.$what"

    /** the position of a tap made with key targets in play (the caller leaves out the others): a word start is known to the touch only then */
    fun position(t: Tap): String = when {
        !t.priorWordStart -> LATER
        t.priorCause == KeyPriors.CAUSE_FIELD -> FIELD
        else -> WORD
    }

    /** the key group of [code] on [geometry] (rows from the layout: the top letter row is the top row, with or without a number row above it) */
    fun group(code: Int, geometry: KeyGeometry?): String {
        if (code == Tap.NO_CODE) return OTHER
        if (Keys.isDigit(code)) return DIGIT
        if (code == Keys.SPACE) return SPACE
        if (!Keys.isLetter(code)) return OTHER
        if (code < 128 && RARE_LETTERS.indexOf(code.toChar()) >= 0) return RARE
        val row = geometry?.rowOf(code) ?: -1
        if (row < 0) return OTHER
        return when (row - topLetterRow(geometry!!)) {
            0 -> TOP
            1 -> HOME
            2 -> BOTTOM
            else -> OTHER
        }
    }

    /** the row index of the top letter row: the smallest row of a-z (the rows count from the top of the layout, so a number row shown above it has a smaller one and is not a letter row) */
    private fun topLetterRow(g: KeyGeometry): Int { var m = Int.MAX_VALUE; for (c in 'a'..'z') { val r = g.rowOf(c.code); if (r in 0 until m) m = r }; return m }

    /** export header fields (schema 48): the vocabulary of the counters, so that a reader can parse them without the source */
    @JvmStatic fun exportMeta(out: MutableMap<String, String>) {
        out["kpos_positions"] = POSITIONS.joinToString(",")
        out["kpos_who"] = WHO.joinToString(",")
        out["kpos_groups"] = GROUPS.joinToString(",")
        out["kpos_whats"] = WHATS.joinToString(",")
        out["kpos_rare"] = RARE_LETTERS
    }
}
