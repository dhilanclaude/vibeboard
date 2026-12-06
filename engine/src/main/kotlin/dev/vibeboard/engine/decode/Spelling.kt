// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/**
 * Mistakes of spelling rather than of the thumbs: the typist taps the keys they mean to tap, accurately, but the word they have in mind is spelled
 * differently ("recieve", "adress", "tommorow", "wierd"). Per-opportunity probabilities that do not depend on how far a key is from the right one.
 * Every probability is rate-share-over-opportunities: [rate] = probability that a word has a spelling mistake, the shares (per operation, summing to 1)
 * from a list of real misspellings, the opportunities = how often the operation can happen in an average word.
 */
class SpellingModel(
    /** a vowel typed for another vowel (the intended letter is replaced by one of the other four vowels) */
    val pVowelSub: Double,
    /** any other letter replaced by an arbitrary other letter */
    val pOtherSub: Double,
    val pOmit: Double, val pOmitDouble: Double,
    val pInsert: Double, val pInsertDouble: Double,
    val pSwap: Double,
    /** factor on the swap probability for the pair i/e ("recieve", "wierd", "freind"): see [DEFAULT_IE_EI] */
    val ieEiFactor: Double = 1.0,
) {
    companion object {
        /** the operations of [SpellingModel.fromShares], in the order of the shares */
        val OPS = listOf("sub_vowel", "sub_other", "omit_double", "omit_other", "insert_double", "insert_other", "swap")

        /**
         * Shares of the operations among real misspellings of the Wikipedia list "common misspellings" (4,310 entries, part A of a split in halves by
         * position; operations of misspellings that are at most two edits from the right word): see docs/engine-decoder.md section 10.
         */
        val DEFAULT_SHARES = doubleArrayOf(0.161, 0.118, 0.106, 0.269, 0.068, 0.142, 0.136)

        /** opportunities per word of ordinary English (4.3 letters): vowels, consonants, doubled letters, other letters, letters that can be doubled, places for an extra letter, adjacent pairs */
        private val OPPORTUNITIES = doubleArrayOf(1.7, 2.6, 0.3, 4.0, 4.3, 5.3, 3.3)

        /**
         * Swaps of i and e are far likelier than other swaps: in the Wikipedia list they are 13.6 % of the swaps (part A; 13.8 % in part B) but only 0.94 % (0.80 %) of
         * the adjacent letter pairs of the right words, so per opportunity a swap of i and e is 14.5 (17.2 in part B) times likelier than the average swap; part A's value is used.
         */
        const val DEFAULT_IE_EI = 14.5

        fun fromShares(rate: Double, shares: DoubleArray = DEFAULT_SHARES, ieEi: Double = DEFAULT_IE_EI): SpellingModel {
            fun p(i: Int) = rate * shares[i] / OPPORTUNITIES[i]
            return SpellingModel(p(0), p(1), p(3), p(2), p(5), p(4), p(6), ieEi)
        }

        fun default(rate: Double = 0.03, ieEi: Double = DEFAULT_IE_EI) = fromShares(rate, DEFAULT_SHARES, ieEi)
    }
}

/**
 * Spelling mistakes as edits of the channel (docs/engine-decoder.md, section "Spelling mistakes as edits of the channel"): per-opportunity probabilities of
 * the four single-letter edits, by letter and context, estimated from real misspellings ([SpellingCounts]) with shrinkage toward the letter class:
 *  - [sub] intended x typed as y (row x, column y; 26 x 26, the diagonal 0): vowels for vowels, c for s, and so on, whatever the keys' distance;
 *  - [del] / [delDbl] intended letter omitted, not next to the same letter / one of a doubled pair ("tomorow", "ocasion");
 *  - [ins] / [insDbl] an extra letter typed, per place, not doubling / doubling the letter before it ("tommorow");
 *  - [swap] / [swapIe] two adjacent letters in swapped order, any pair / i and e;
 *  - [first] factors on each kind at the first letter of a word (substitution, omission, insertion, swap): people rarely misspell the first letter;
 *  - [lastDel] factor on an omission of the last letter (after the last tap): rare too ("th" is seldom "the" misspelled).
 * Every value is a probability per opportunity given that the word is misspelled, times [rate]: [rate] is about the probability that a word of the
 * length of the list's words (8 to 9 letters) is misspelled; a 4-letter word is misspelled about half as often.
 * The touch term composes with it: an omitted letter has no tap; an extra or substituted letter's tap is evidence for the key that was tapped
 * (the sum over keys of the edit's probability times the tap's density under the key).
 *
 * The channel is a mixture, not a replacement of the letter-blind model of section 10 ([blind], operations [blindOps]): the tables above describe
 * a speller's mistakes, whose letters carry information (an extra "e" is common, an extra "k" is not), while a tap that was not meant as any letter
 * (a thumb brushing a key, two keys hit at once) lands on whatever key it lands on, so its price cannot depend on that key's letter. The edits of [blindOps] (by
 * default the extra letter) are priced by the sum of both components (docs/engine-decoder.md, section "The spelling channel as a mixture").
 */
class SpellingChannel(val rate: Double, val sub: DoubleArray, val del: DoubleArray, val delDbl: DoubleArray, val ins: DoubleArray, val insDbl: DoubleArray,
                      val swap: Double, val swapIe: Double, val first: DoubleArray, val lastDel: Double = 1.0,
                      /** the letter-blind component (null: none, the channel alone as in rule version 22/23) */
                      val blind: SpellingModel? = null,
                      /** which edits [blind] prices besides the tables: [SpellEdit] kinds, 'x' extra letter, 's' letter for another, 'o' left out, 'w' swap */
                      val blindOps: String = BLIND_OPS,
                      /**
                       * factors on a substitution by the position of its tap and which kind it is (null: flat, as in rule version 41 and before): [posVV] vowel for vowel,
                       * [posOther] every other letter for another, indexed by position class = 0 the last tap, 1 the second, 2 the third, 3 a later one that is not the last
                       * (the first has [first]); from [SpellingCounts.SUB_POS_VV] and the like. The pair tables [sub] are pooled over positions, so these average about 1.
                       * Only the position counted from the start and the last tap are used, so that the price of an edit at an earlier tap does not depend on how many taps follow
                       * (the decoder's incremental search relies on it).
                       */
                      val posVV: DoubleArray? = null, val posOther: DoubleArray? = null) {
    companion object {
        /** the position class of tap [i] of [m] taps for [posVV] / [posOther] (the first tap, class -1, has the factor [first]) */
        fun posClass(i: Int, m: Int): Int = if (i <= 0) -1 else if (i == m - 1) 0 else minOf(i, 3)

        const val SUB = 0; const val DEL = 1; const val INS = 2; const val SWAP = 3
        /** pseudo-events of the shrinkage toward the letter class (per cell of [sub]; per letter of the other tables) */
        const val PRIOR_SUB = 1.0; const val PRIOR_LETTER = 2.0
        private fun vowel(c: Int) = c == 0 || c == 4 || c == 8 || c == 14 || c == 20

        /** the channel at [rate] from the counts of [SpellingCounts] (public data) */
        /** the factors of a substitution in the four position classes for one kind: its rate there over its pooled rate, shrunk toward 1 by [PRIOR_LETTER] pseudo-events */
        private fun posFactors(c: IntArray, o: IntArray): DoubleArray {
            val avg = c.sum().toDouble() / o.sum()
            return DoubleArray(4) { ((c[it] + PRIOR_LETTER) / (o[it] + PRIOR_LETTER / avg)) / avg }
        }

        /** [posMode]: 0 no position factors; 1 both kinds, as counted; 2 vowel for vowel only; 3 vowel for vowel only, no factor below [POS_FLOOR] */
        fun fromCounts(rate: Double, blindRate: Double = BLIND_RATE, blindOps: String = BLIND_OPS, posMode: Int = DEFAULT_POS_MODE): SpellingChannel {
            val C = SpellingCounts
            val opp = C.OPP.map { it.toDouble() }; val oppD = C.OPP_DBL.map { it.toDouble() }
            fun shrink(c: Double, o: Double, classRate: Double, prior: Double) = if (classRate <= 0) 0.0 else (c + prior) / (o + prior / classRate)
            // substitutions: class rate per opportunity of the intended letter and per possible typed letter of the class
            val cnt = DoubleArray(26 * 26)
            for (e in C.SUB.split(' ')) { val x = e[0] - 'a'; val y = e[1] - 'a'; cnt[x * 26 + y] = e.substringAfter(':').toDouble() }
            val clsC = DoubleArray(4); val clsO = DoubleArray(4)
            fun cls(x: Int, y: Int) = (if (vowel(x)) 2 else 0) + (if (vowel(y)) 1 else 0)
            for (x in 0 until 26) for (y in 0 until 26) if (x != y) { val k = cls(x, y); clsC[k] += cnt[x * 26 + y]; clsO[k] += opp[x] }
            val sub = DoubleArray(26 * 26)
            for (x in 0 until 26) for (y in 0 until 26) if (x != y) {
                val k = cls(x, y); sub[x * 26 + y] = rate * shrink(cnt[x * 26 + y], opp[x], clsC[k] / clsO[k], PRIOR_SUB)
            }
            // omissions and insertions: class rate (vowels, consonants; doubled letters together)
            fun table(c: IntArray, o: (Int) -> Double): DoubleArray {
                var cv = 0.0; var ov = 0.0; var cc = 0.0; var oc = 0.0
                for (x in 0 until 26) if (vowel(x)) { cv += c[x]; ov += o(x) } else { cc += c[x]; oc += o(x) }
                return DoubleArray(26) { x -> rate * shrink(c[x].toDouble(), o(x), if (vowel(x)) cv / ov else cc / oc, PRIOR_LETTER) }
            }
            fun tableAll(c: IntArray, o: (Int) -> Double): DoubleArray {
                val r = c.sum() / (0 until 26).sumOf { o(it) }
                return DoubleArray(26) { x -> rate * shrink(c[x].toDouble(), o(x), r, PRIOR_LETTER) }
            }
            val del = table(C.DEL) { opp[it] - oppD[it] }
            val delDbl = tableAll(C.DEL_DBL) { oppD[it] }
            val ins = table(C.INS) { C.GAPS.toDouble() }
            val insDbl = tableAll(C.INS_DBL) { opp[it] }
            val swap = rate * C.SWAP / (C.ADJ_PAIRS - C.ADJ_PAIRS_IE).toDouble()
            val swapIe = rate * (C.SWAP_IE + 1.0) / (C.ADJ_PAIRS_IE + 1.0)
            val letters = opp.sum()
            val allOpp = doubleArrayOf(letters, letters, C.GAPS.toDouble(), C.ADJ_PAIRS.toDouble())
            val first = DoubleArray(4) { k -> minOf(1.0, ((C.AT_FIRST[k] + 1.0) / C.FIRSTS) / ((C.AT_ALL[k] + 1.0) / allOpp[k])) }
            val lastDel = minOf(1.0, ((C.AT_LAST_DEL + 1.0) / C.FIRSTS) / ((C.AT_ALL[DEL] + 1.0) / letters))
            return SpellingChannel(rate, sub, del, delDbl, ins, insDbl, swap, swapIe, first, lastDel,
                if (blindRate > 0) SpellingModel.default(blindRate) else null, blindOps,
                if (posMode > 0) posFactors(C.SUB_POS_VV, C.OPP_POS_V).let { f -> if (posMode == 3) DoubleArray(4) { maxOf(f[it], POS_FLOOR) } else f } else null,
                if (posMode == 1) posFactors(C.SUB_POS_OTHER, C.OPP_POS_ALL) else null)
        }

        /** substitutions priced by position and letter pair (rule version 42, see [posVV]); false: the pair tables alone, as before */
        const val DEFAULT_POS_MODE = 3
        /** the lowest position factor: the list holds spelling mistakes, and the thumbs' own far slips (which no list has) are not rarer at the ends of a word */
        const val POS_FLOOR = 0.5

        /** the shipped rate (docs/engine-decoder.md, section "Spelling mistakes as edits of the channel") */
        const val DEFAULT_RATE = 0.2
        /** the rate of the letter-blind component: the flat model of section 10 at its shipped rate (Wikipedia shares, public) */
        const val BLIND_RATE = 0.03
        /** the edits the letter-blind component prices (see [blindOps]): the extra letter only, the one edit that is also a touch event (a stray tap at any key); the
         *  flat model of the other edits is a letter-blind copy of the speller tables (chosen on the train split, docs section "The spelling channel as a mixture") */
        const val BLIND_OPS = "x"
        val DEFAULT: SpellingChannel by lazy { fromCounts(DEFAULT_RATE) }
    }
}

/**
 * One edit of a reading ([Decoder.editsOf]): [kind] [SUB], [OMIT], [EXTRA] or [SWAP] at letter [pos] of the word; [x] the intended letter and [y] the typed one
 * (symbols, -1 none; a swap typed [y] then [x]); [spelling]: the spelling channel explains it better than the thumbs; [cost] its log price.
 */
class SpellEdit(val kind: Char, val pos: Int, val x: Int, val y: Int, val spelling: Boolean, val cost: Double) {
    fun describe(): String = when (kind) {
        SUB -> "${Sym.char(y)} for ${Sym.char(x)}"
        OMIT -> "${Sym.char(x)} left out"
        EXTRA -> "extra ${Sym.char(y)}"
        else -> "${Sym.char(y)}${Sym.char(x)} for ${Sym.char(x)}${Sym.char(y)}"
    } + if (spelling) " (spelling)" else " (thumb)"
    companion object { const val SUB = 's'; const val OMIT = 'o'; const val EXTRA = 'x'; const val SWAP = 'w' }
}
