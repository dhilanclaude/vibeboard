// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.engine.decode.MarkGuard

/**
 * What the mark guard ([MarkGuard], setting [KeyPriors.PREF_MARK_GUARD]) knows about the place a mark would be typed at, and the margins it learned: memory only, numbers and classes of characters, never text.
 * [set] is called by the input logic when the typing state changes (main thread, with the text before and after the cursor it already reads); the decision ([KeyPriors.decide]) and the shadow counters
 * ([dev.vibeboard.collect.MarkShadow]) read the values (any thread).
 */
object MarkContext {
    const val SLIP_PREFIX = "markslip."

    /** a plain holder read as one: the class and the numbers of one place */
    class Place(val ctx: MarkGuard.Ctx, val run: Int, val after: Int, val field: Boolean) {
        companion object { val NONE = Place(MarkGuard.Ctx.OTHER, 0, -1, false) }
    }

    @Volatile @JvmField var place: Place = Place.NONE

    /** the learned margins (nats) of the period and the comma, from the counters */
    @Volatile @JvmField var periodLearned = 0.0
    @Volatile @JvmField var commaLearned = 0.0

    /**
     * The place after [before] (text before the cursor, newest last; null: unknown), with [after] the text after the cursor, in a field whose kind the guard may act in ([fieldOk]: a general text field, not
     * a password, web-address or e-mail field). [autoSpace]: the space before the cursor is the keyboard's automatic one.
     */
    @JvmStatic fun set(before: CharSequence?, after: CharSequence?, autoSpace: Boolean, fieldOk: Boolean) {
        if (!fieldOk || before == null) { place = Place.NONE; return }
        val n = before.length
        val b1 = if (n >= 1) Character.codePointBefore(before, n) else -1
        val n1 = if (b1 >= 0) n - Character.charCount(b1) else 0
        val b2 = if (n1 >= 1) Character.codePointBefore(before, n1) else -1
        val a = if (after != null && after.isNotEmpty()) Character.codePointAt(after, 0) else -1
        place = Place(MarkGuard.classOf(b1, b2, a, autoSpace), MarkGuard.periodRun(before), a, true)
    }

    @JvmStatic fun clear() { place = Place.NONE }

    /** the margin of the period at [p] (nats): the context part and the learned part */
    @JvmStatic fun periodMargin(p: Place = place): Double = if (!p.field) 0.0 else MarkGuard.periodMargin(p.ctx, p.run, p.after, periodLearned)
    @JvmStatic fun commaMargin(p: Place = place): Double = if (!p.field) 0.0 else MarkGuard.commaMargin(commaLearned)

    /** the counters were read (off the main thread): the learned margins from here on */
    @JvmStatic fun load(sums: Map<String, Long>) {
        fun c(n: String) = sums[SLIP_PREFIX + n] ?: 0L
        periodLearned = MarkGuard.learnedNats(c("period.slip"), c("period.taps"))
        commaLearned = MarkGuard.learnedNats(c("comma.slip"), c("comma.taps"))
    }

    fun resetForTest() { place = Place.NONE; periodLearned = 0.0; commaLearned = 0.0 }
}
