// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

enum class PosClass { FIRST, INNER, LAST }

/**
 * A tap with the key it was aiming at. The target is always the key the tap pressed, except for substituted taps
 * (target = the letter of the final word it was aligned to) and gold mid-word fixes (target = the key typed instead).
 */
class TapLabel(
    val tap: Tap,
    val target: Int,
    val pos: PosClass,
    /** number of letters of the final word */
    val wordLen: Int,
    /** tap was one of the two taps of a transposition */
    val swapped: Boolean,
)

/** Two consecutive taps of a labelled word; [swapped] if they were typed in the wrong order. */
class RacePair(val first: Tap, val second: Tap, val swapped: Boolean)

/** Outcome of labelling one word. [cls] is null if the word could not be labelled at all (counted as untracked). */
class LabelResult(
    val cls: AlignClass?,
    val tier: Tier?,
    val labels: List<TapLabel>,
    val racePairs: List<RacePair>,
    /** extra taps that were labelled as aimed at the space between two words of the final text */
    val missedSpaces: Int = 0,
) {
    companion object {
        val NONE = LabelResult(null, null, emptyList(), emptyList())
        fun rejected() = LabelResult(AlignClass.REJECTED, null, emptyList(), emptyList())
    }
}

/** Turns the taps of a finished word and the word that ended up in the text into labelled taps. Only letter taps count. */
object Labeller {
    /** Plain or autocorrected word: the taps of the composing word and the word committed in its place. */
    fun typed(taps: List<Tap>, finalWord: CharSequence, autocorrected: Boolean): LabelResult {
        val letters = Aligner.letters(finalWord)
        val t = taps.filter { Keys.isAlignable(it.code) }
        if (t.isEmpty() || letters.isEmpty()) return LabelResult.NONE
        val a = Aligner.align(t, letters)
        if (a.accepted && a.cost == 0) return fromAlignment(t, letters, a, Tier.PLAIN)
        // text differs from what was typed without an autocorrection: the text was changed by something else
        if (!autocorrected) return LabelResult.NONE
        return if (a.accepted) fromAlignment(t, letters, a, Tier.AUTO, Aligner.spaceBoundaries(finalWord)) else LabelResult.rejected()
    }

    /**
     * The user picked suggestion [pickedWord] while the taps were the composing text. If the taps align to a prefix of the
     * word (a completion) the taps are labelled from that prefix (tier pick); if they align to the whole word as a
     * correction the tier is gold (an explicit choice of the corrected word).
     */
    fun picked(taps: List<Tap>, pickedWord: CharSequence): LabelResult {
        val letters = Aligner.letters(pickedWord)
        val t = taps.filter { Keys.isAlignable(it.code) }
        if (t.isEmpty() || letters.isEmpty()) return LabelResult.NONE
        val whole = Aligner.align(t, letters)
        val spaces = Aligner.spaceBoundaries(pickedWord)
        if (whole.accepted && whole.cost == 0) return fromAlignment(t, letters, whole, Tier.PLAIN) // picked the word as typed
        // best accepted proper prefix (completion), nearest in length to the typed text
        var best: Alignment? = null; var bestLen = 0
        for (p in maxOf(1, t.size - 2)..minOf(letters.size - 1, t.size + 2)) {
            val a = Aligner.align(t, letters.copyOf(p))
            if (!a.accepted) continue
            val b = best
            if (b == null || a.cost < b.cost || (a.cost == b.cost && Math.abs(p - t.size) < Math.abs(bestLen - t.size))) { best = a; bestLen = p }
        }
        val b = best
        // prefer the whole-word reading when it is at least as cheap: the user chose a correction, not a completion
        if (b != null && (!whole.accepted || b.cost < whole.cost)) return fromAlignment(t, letters.copyOf(bestLen), b, Tier.PICK, spaces.filter { it < bestLen }.toSet())
        return if (whole.accepted) fromAlignment(t, letters, whole, Tier.GOLD, spaces) else LabelResult.rejected()
    }

    /** Gold (a): the user reverted an autocorrection, so the typed letters are what they meant. */
    fun undone(taps: List<Tap>): LabelResult {
        val t = taps.filter { Keys.isAlignable(it.code) }
        if (t.isEmpty()) return LabelResult.NONE
        val letters = IntArray(t.size) { t[it].code }
        return fromAlignment(t, letters, Aligner.align(t, letters), Tier.GOLD)
    }

    /** Gold (b): the original taps of a word the user later retyped as [newWord]. */
    fun fixRetype(originalTaps: List<Tap>, newWord: CharSequence): LabelResult {
        val letters = Aligner.letters(newWord)
        val t = originalTaps.filter { Keys.isAlignable(it.code) }
        if (t.isEmpty() || letters.isEmpty()) return LabelResult.NONE
        val a = Aligner.align(t, letters)
        return if (a.accepted) fromAlignment(t, letters, a, Tier.GOLD, Aligner.spaceBoundaries(newWord)) else LabelResult.rejected()
    }

    /** Gold (c): [deleted] was backspaced and [newKey], a neighbouring key, typed at the same position. */
    fun replacement(deleted: Tap, newKey: Int, wordLen: Int, pos: PosClass): TapLabel? {
        // a letter replaced by the space key: the user meant the space (the space bar is judged by its rectangle, not its centre)
        if (newKey == Keys.SPACE) return missedSpace(deleted, wordLen)
        // a space that was typed where the word has a letter: it was aimed at that letter
        if (!(Keys.isAlignable(deleted.code) || deleted.code == Keys.SPACE) || deleted.code == newKey) return null
        if (deleted.geometry.distanceInPitches(newKey, deleted.x, deleted.y) > Aligner.FAR_SUB_PITCHES) return null
        return TapLabel(deleted, newKey, pos, wordLen, false)
    }

    /** [tap] on a letter key aimed at the space bar: plausible only if it landed within [Aligner.FAR_SUB_PITCHES] P of the bar's rectangle. */
    fun missedSpace(tap: Tap, wordLen: Int): TapLabel? {
        if (!Keys.isAlignable(tap.code)) return null
        if (tap.geometry.distanceToCellInPitches(Keys.SPACE, tap.x, tap.y) > Aligner.FAR_SUB_PITCHES) return null
        return TapLabel(tap, Keys.SPACE, PosClass.INNER, wordLen, false)
    }

    private fun fromAlignment(taps: List<Tap>, letters: IntArray, a: Alignment, tier: Tier, spaces: Set<Int> = emptySet()): LabelResult {
        val targets = a.targetIndexPerTap(taps.size)
        val swapped = BooleanArray(taps.size)
        for (op in a.ops) if (op.kind == OpKind.TRANSPOSE) { swapped[op.tap] = true; swapped[op.tap + 1] = true }
        val labels = ArrayList<TapLabel>(taps.size)
        val labelIdx = IntArray(taps.size) { -1 }
        for (i in taps.indices) {
            val k = targets[i]
            if (k < 0) continue
            // a substituted tap is labelled with the letter it was aligned to; a transposed tap with the key it hit
            val target = if (swapped[i]) taps[i].code else letters[k]
            val pos = when { letters.size == 1 || k == 0 -> PosClass.FIRST; k == letters.size - 1 -> PosClass.LAST; else -> PosClass.INNER }
            labelIdx[i] = labels.size
            labels.add(TapLabel(taps[i], target, pos, letters.size, swapped[i]))
        }
        // an extra tap where the final text has a space between two words: a space the user meant that landed on a letter key
        var missed = 0
        if (spaces.isNotEmpty()) {
            val at = Aligner.letterIndexPerOp(a.ops)
            for ((k, op) in a.ops.withIndex()) {
                if (op.kind != OpKind.EXTRA || at[k] !in spaces) continue
                missedSpace(taps[op.tap], letters.size)?.let { labels.add(it); missed++ }
            }
        }
        val pairs = ArrayList<RacePair>()
        for (op in a.ops) if (op.kind == OpKind.TRANSPOSE) pairs.add(RacePair(taps[op.tap], taps[op.tap + 1], true))
        for (i in 0 until taps.size - 1) {
            if (targets[i] < 0 || targets[i + 1] < 0 || swapped[i] || swapped[i + 1]) continue
            if (targets[i + 1] == targets[i] + 1) pairs.add(RacePair(taps[i], taps[i + 1], false))
        }
        return LabelResult(a.cls, tier, labels, pairs, missed)
    }
}
