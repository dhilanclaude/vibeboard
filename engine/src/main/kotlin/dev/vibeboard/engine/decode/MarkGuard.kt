// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.ln

/**
 * "Guard against stray periods" (setting `vb_mark_guard`, off by default; docs/engine-decoder.md "The mark guard"): the numbers [TapField.decide] uses as the margin of the period and the comma
 * (nats the mark's touch score is lowered by, so it must beat the key beside it by that much more, else that key decides). Two parts, both pure functions of what is in front of the cursor and of
 * counts:
 *  - the context guard ([periodNats]): a period where the text makes one very unlikely (after a space that is not the automatic one, after another mark unless it is the start of an ellipsis, inside a
 *    word before a lowercase letter) needs a clearer tap; after a letter, a digit (decimals), an automatic space, a closing bracket or quote, at the start of a line or text it needs none;
 *  - the learned margin ([learnedNats]): a mark that was deleted at once and replaced by another key was a slip toward that key; the more of them against what a typist is expected to slip, the
 *    larger the margin, at most [LEARN_MAX] (the margin only ever grows from zero: a typist who does not slip keeps the touch decision as it is).
 * Never in a web-address, e-mail or password field, nor on a layout other than the letter layout (the callers); the guard's counters (`markshadow.*`, `markslip.*`) count what it would do while it is off.
 */
object MarkGuard {
    /** the class of the place a mark is typed at, by what is before and after the cursor */
    enum class Ctx(val id: String) { LETTER("letter"), DIGIT("digit"), SPACE("space"), MARK("mark"), MID("mid"), OTHER("other") }

    val CLASSES: List<Ctx> = Ctx.entries

    /** the margin (nats) of a period typed right after a space that is not an automatic one, or after a mark that does not start an ellipsis */
    const val SPACE_NATS = 1.5
    const val MARK_NATS = 1.5
    /** the margin of a period typed between a letter and a lowercase letter (inside a word, text after the cursor) */
    const val MID_NATS = 1.0

    /** the learned margin: pseudo-slips of the starting value, the slips a typist is expected to have per tap before anything is read from the counters, its largest value */
    const val LEARN_WEIGHT = 4.0
    const val LEARN_BASE_RATE = 0.05
    const val LEARN_MAX = 0.5
    /** the largest margin whatever the two parts say */
    const val TOTAL_MAX = 2.0

    private fun isLetter(c: Int) = c >= 0 && Character.isLetter(c)
    private fun isDigit(c: Int) = c >= 0 && Character.isDigit(c)
    private fun isSpace(c: Int) = c == ' '.code || c == 0xA0 || c == 0x202F
    private fun isNewline(c: Int) = c == '\n'.code || c == '\r'.code
    fun isMark(c: Int) = c == '.'.code || c == ','.code || c == ';'.code || c == ':'.code || c == '!'.code || c == '?'.code

    /**
     * The class of the place after [before] (the code point before the cursor, -1: none), [before2] (the one before it), with [after] the code point after the cursor (-1: none). [autoSpace]: the
     * space before the cursor is the keyboard's automatic one (a mark typed now takes its place: the usual end of a sentence after a pick or a swipe). A space after a line break or at the start of the text
     * is an indent, not a stray: [Ctx.OTHER].
     */
    fun classOf(before: Int, before2: Int, after: Int, autoSpace: Boolean): Ctx = when {
        before < 0 || isNewline(before) -> Ctx.OTHER
        isLetter(before) -> if (isLetter(after)) Ctx.MID else Ctx.LETTER
        isDigit(before) -> Ctx.DIGIT
        isSpace(before) -> if (autoSpace || before2 < 0 || isNewline(before2)) Ctx.OTHER else Ctx.SPACE
        isMark(before) -> Ctx.MARK
        else -> Ctx.OTHER
    }

    /**
     * The context margin of a period (nats) at a place of class [ctx]; [run]: how many periods stand directly before the cursor (an ellipsis is one or two before the period typed now); [after]: the code
     * point after the cursor (a lowercase letter makes [Ctx.MID]; any other letter is a name or an initial). 0 for every class but the three above.
     */
    fun periodNats(ctx: Ctx, run: Int, after: Int): Double = when (ctx) {
        Ctx.SPACE -> SPACE_NATS
        Ctx.MARK -> if (run in 1..2) 0.0 else MARK_NATS
        Ctx.MID -> if (after >= 0 && Character.isLowerCase(after)) MID_NATS else 0.0
        else -> 0.0
    }

    /** the learned margin (nats) of a mark of which [slips] of [taps] taps were deleted at once and replaced by another key */
    fun learnedNats(slips: Long, taps: Long): Double = ln((slips + LEARN_WEIGHT) / (maxOf(taps, 0L) * LEARN_BASE_RATE + LEARN_WEIGHT)).coerceIn(0.0, LEARN_MAX)

    /** the margin of the period: the context part and the learned part, at most [TOTAL_MAX] */
    fun periodMargin(ctx: Ctx, run: Int, after: Int, learned: Double): Double = (periodNats(ctx, run, after) + learned).coerceIn(0.0, TOTAL_MAX)

    /**
     * The margin of the comma: none. A margin on the comma lost three to four intended commas for every stray one it avoided on the public typists' replay (docs/engine-decoder.md section 199), so the
     * comma's slips are only counted (`markslip.comma.*`), not acted on; the function stays for the decision's interface and for a later look at the counters.
     */
    @Suppress("UNUSED_PARAMETER") fun commaMargin(learned: Double): Double = 0.0

    /** the number of periods directly before the cursor, from the text before it (newest last) */
    fun periodRun(before: CharSequence?): Int {
        if (before == null) return 0
        var i = before.length; var n = 0
        while (i > 0 && before[i - 1] == '.') { n++; i-- }
        return n
    }

    // ---- shadow bookkeeping (pure parts)

    /** which border a tap decided as a mark is nearest to: the space bar's, the letters' above it, the other mark's, a function key's or the outside */
    const val EDGE_BAR = "bar"; const val EDGE_LETTER = "letter"; const val EDGE_MARK = "mark"; const val EDGE_OTHER = "other"

    /** the bucket of a distance (key pitches) from the tap to the nearest border of the mark's printed cell: inside by more than a tenth of a pitch (`in`), on it within a tenth (`on`), outside up to a third (`out1`), farther (`out2`) */
    fun distBucket(pitchesInside: Double): String = when {
        pitchesInside > 0.1 -> "in"
        pitchesInside >= -0.1 -> "on"
        pitchesInside >= -0.35 -> "out1"
        else -> "out2"
    }

    /** the outcome words of a mark tap, in the counters' names */
    const val KEPT = "kept"; const val BACK_SPACE = "back_space"; const val BACK_LETTER = "back_letter"; const val BACK_MARK = "back_mark"; const val BACK_NONE = "back_none"

    /** the outcome of a mark that was deleted at once: by the key typed next ([nextIsSpace], [nextIsLetter], [nextIsMark]; none of them: nothing followed within the window) */
    fun backOutcome(nextIsSpace: Boolean, nextIsLetter: Boolean, nextIsMark: Boolean): String = when {
        nextIsSpace -> BACK_SPACE
        nextIsLetter -> BACK_LETTER
        nextIsMark -> BACK_MARK
        else -> BACK_NONE
    }

    /** whether an outcome is a slip toward another key: deleted at once and replaced by a space, a letter or the other mark (deleted and nothing typed next says nothing) */
    fun isSlip(outcome: String): Boolean = outcome == BACK_SPACE || outcome == BACK_LETTER || outcome == BACK_MARK
}
