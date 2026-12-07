// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.fixmsg

import dev.vibeboard.engine.decode.Lexicon

/**
 * Scores strings with the language model, in the context of the text before them: [score] returns, for every string, log P(string | left) (the whole string and
 * then a word end), -infinity where the model cannot score it; null = no answer (the request was dropped). Blocking; never called on the main thread.
 */
fun interface WindowScorer {
    fun score(left: String, strings: List<String>): DoubleArray?
}

/** What the fixer proposes for one place of the message. [start] until [end] index the text the fixer was given (the replaced span; for a join, from the first word to the end of the second). */
class Proposal(
    val kind: Int, val group: Int, val typed: String, val proposed: String, val start: Int, val end: Int, val score: Double,
    /** the words around it, for the preview */
    val before: String, val after: String,
) {
    /** the same proposal for text that starts [by] characters later in the field */
    fun shifted(by: Int) = Proposal(kind, group, typed, proposed, start + by, end + by, score, before, after)

    companion object { const val APOSTROPHE = 0; const val SPELLING = 1; const val SPACE = 2; val GROUP_NAMES = arrayOf("apostrophe", "spelling", "space") }
}

class FixParams(
    /** weight of the language-model difference (log P of the string with the change minus without it) */
    val lambda: Double = 1.0,
    /** a change is proposed when lambda x difference - typing price > tau */
    val tau: Double = 2.0,
    /** the first word of the message may be a name: its threshold is higher by this */
    val firstWordExtra: Double = 2.0,
    /** the threshold for a known misspelling ([KnownMisspellings]): applied when lambda x difference - its price is above this (the model need only not clearly prefer the typed string) */
    val knownTau: Double = 0.0,
    /** words after the changed one that are scored with it (the right context; three keep almost all of what the whole rest of the message gives) */
    val rightWords: Int = 3,
    /** characters of text before the changed word that are given to the model */
    val leftChars: Int = 600,
    val cap: Int = 10,
    val prices: FixPrices = FixPrices(),
) {
    companion object {
        /** tt38m: the setting measured on the offline study (lambda 1, tau 2: fixes 8.9, new errors 0.36 per 1,000 words) */
        fun tt38m() = FixParams()

        /** distilgpt2: lambda 1.5, tau 4 (fixes 9.6, new errors 0.58 per 1,000 words on the same data); its differences are smaller, hence the larger weight */
        fun distilgpt2() = FixParams(lambda = 1.5, tau = 4.0)

        /**
         * Any other model: fewer and surer fixes, picked so that the new errors stay at or below tt38m's even if the model's scale of differences is up to 1.5 times wider than
         * those two (the spread between them: lambda 1 and 1.5). On the study data lambda 1, tau 8 gives 4.8 fixes and 0.03 new errors per 1,000 words for tt38m (6.4 and 0.00
         * for distilgpt2), and at a 1.5 times wider scale (lambda 1.5 on their scale) 0.26 for tt38m and 0.17 for distilgpt2, against 0.36 for tt38m's own setting. A known
         * misspelling needs a clear (2 nats) preference instead of "not against".
         */
        fun cautious() = FixParams(lambda = 1.0, tau = 8.0, knownTau = 2.0)
    }
}

/** What a run did, in numbers only. */
class FixStats { var words = 0; var scored = 0; var unanswered = 0 }

/**
 * The fix-this-message rule. For every word it may look at ([FixWords.tokenize]: plain words, not capitalized names, not numbers or addresses, not words the caller
 * [isProtected]), the candidates ([FixCandidates]) are scored together with the next few words after them; a candidate is proposed when
 * lambda x (log P(candidate and the words after it) - log P(typed word and the words after it)) - the typing price of the candidate is above tau. Per place the best one wins;
 * overlapping proposals (a join and a change of one of its words) keep the better. No joint search: each place is decided on the text as typed.
 */
object MessageFixer {
    class Result(val proposals: List<Proposal>, val stats: FixStats, val cancelled: Boolean)

    /** about [n] characters before [pos], starting at a word (single line) */
    fun snippetBefore(s: String, pos: Int, n: Int): String {
        var a = maxOf(0, pos - n)
        if (a > 0) { val sp = s.indexOf(' ', a); if (sp in 0 until pos) a = sp + 1 }
        return s.substring(a, pos).replace('\n', ' ').trimStart()
    }

    /** about [n] characters after [pos], ending at a word (single line) */
    fun snippetAfter(s: String, pos: Int, n: Int): String {
        var b = minOf(s.length, pos + n)
        if (b < s.length) { val sp = s.lastIndexOf(' ', b); if (sp > pos) b = sp }
        return s.substring(pos, b).replace('\n', ' ').trimEnd()
    }

    private fun fragment(t: MsgToken) = MsgToken(t.start, t.end, t.lead, t.core, t.trail, false, t.sentenceStart)

    fun propose(
        text: String, lex: Lexicon, scorer: WindowScorer, isProtected: (String) -> Boolean = { false },
        p: FixParams = FixParams(), cancelled: () -> Boolean = { false }, isBlocked: (String, String) -> Boolean = { _, _ -> false },
        cutStart: Boolean = false, cutEnd: Boolean = false,
        /** whether [text] begins a sentence (false for a selection in the middle of one: its first capitalized word is then a name) */
        startsSentence: Boolean = true,
        /** the apostrophe a proposed word gets: null = the one the text itself uses ([FixWords.apostropheOf], else the straight one the keyboard types) */
        apostrophe: Char? = null,
    ): Result {
        val stats = FixStats()
        val apos = apostrophe ?: FixWords.apostropheOf(text)
        val toks = FixWords.tokenize(text, startsSentence).toMutableList()
        // a selection that cuts a word: the piece at that edge is a fragment, never fixed
        if (cutStart && toks.isNotEmpty() && toks[0].start == 0) toks[0] = fragment(toks[0])
        if (cutEnd && toks.isNotEmpty() && toks.last().end == text.length) toks[toks.size - 1] = fragment(toks.last())
        val straight = FixWords.straighten(text)
        val best = ArrayList<Pair<Proposal, IntArray>>()    // proposal and the token indices it uses
        for ((i, t) in toks.withIndex()) {
            if (cancelled()) return Result(emptyList(), stats, true)
            if (!t.editable) continue
            stats.words++
            val typed = FixWords.key(t.core)
            if (isProtected(typed)) continue
            val nextTok = toks.getOrNull(i + 1)
            val next = if (nextTok != null && nextTok.editable && t.trail.isEmpty() && nextTok.lead.isEmpty() && straight.substring(t.end, nextTok.start).all { it == ' ' }) FixWords.key(nextTok.core) else null
            val nextKey = nextTok?.let { FixWords.key(it.core) }
            // the pairs the user blocked are dropped before scoring, so the next best candidate can still win
            val cands = FixCandidates.generate(lex, typed, next, p.prices, p.cap).filter { c -> !isBlocked(if (c.kind == FixCandidate.JOIN) typed + " " + nextKey else typed, c.text) }
            if (cands.isEmpty()) continue
            // the strings: the word (typed, then each candidate) followed by the original text up to the end of the right-context window
            val last = toks[minOf(toks.size - 1, i + p.rightWords)]
            val tail = straight.substring(t.coreEnd, last.end)
            val joinTail = { c: FixCandidate -> if (c.kind == FixCandidate.JOIN) straight.substring(nextTok!!.coreEnd, maxOf(last.end, nextTok.coreEnd)) else tail }
            val strings = ArrayList<String>(cands.size + 1)
            strings.add(straight.substring(t.start, t.coreStart) + straight.substring(t.coreStart, t.coreEnd) + tail)
            for (c in cands) strings.add(straight.substring(t.start, t.coreStart) + c.text + joinTail(c))
            var leftStart = maxOf(0, t.start - p.leftChars)
            if (leftStart > 0) { val sp = straight.indexOf(' ', leftStart); if (sp in 0 until t.start) leftStart = sp + 1 }
            val left = straight.substring(leftStart, t.start).trimEnd().replace('\n', ' ')
            // the word's own leading punctuation is part of the strings, so the context ends before it
            val lp = scorer.score(left, strings)
            stats.scored++
            if (lp == null || lp.size != strings.size) { stats.unanswered++; continue }
            val base = lp[0]
            if (!base.isFinite()) continue
            val threshold = p.tau + (if (i == 0) p.firstWordExtra else 0.0)
            var bi = -1; var bs = 0.0; var bm = Double.NEGATIVE_INFINITY      // the score of the best and its margin over its own threshold
            for ((k, c) in cands.withIndex()) {
                val v = lp[k + 1]
                if (!v.isFinite()) continue
                val s = p.lambda * (v - base) - c.price
                val margin = s - (if (c.known) p.knownTau else threshold)
                if (margin > 0 && margin > bm) { bm = margin; bs = s; bi = k }
            }
            if (bi < 0) continue
            val c = cands[bi]
            val used: IntArray; val start: Int; val end: Int; val typedShown: String; val proposed: String
            when (c.kind) {
                FixCandidate.JOIN -> {
                    used = intArrayOf(i, i + 1); start = t.coreStart; end = nextTok!!.coreEnd
                    typedShown = straight.substring(t.coreStart, t.coreEnd) + " " + straight.substring(nextTok.coreStart, nextTok.coreEnd)
                    proposed = FixWords.applyCase(t.core, c.text)
                }
                FixCandidate.SPLIT -> {
                    used = intArrayOf(i); start = t.coreStart; end = t.coreEnd; typedShown = t.core
                    val sp = c.text.indexOf(' ')
                    proposed = FixWords.applyCase(t.core, c.text.substring(0, sp)) + " " + c.text.substring(sp + 1)
                }
                else -> { used = intArrayOf(i); start = t.coreStart; end = t.coreEnd; typedShown = t.core; proposed = FixWords.applyCase(t.core, c.text) }
            }
            val group = when {
                c.kind != FixCandidate.SUB -> Proposal.SPACE
                c.text.replace("'", "") == typed.replace("'", "") -> Proposal.APOSTROPHE
                else -> Proposal.SPELLING
            }
            val shownProposed = if (apos != '\'') proposed.replace('\'', apos) else proposed       // the scoring used the straight one; the text gets the typography of the text
            best.add(Proposal(c.kind, group, typedShown, shownProposed, start, end, bs, snippetBefore(straight, start, 24), snippetAfter(straight, end, 24)) to used)
        }
        // overlapping proposals (a join and a change of one of its words): the better one stays
        val taken = HashSet<Int>()
        val kept = ArrayList<Proposal>()
        for ((pr, used) in best.sortedByDescending { it.first.score }) {
            if (used.any { it in taken }) continue
            used.forEach { taken.add(it) }
            kept.add(pr)
        }
        kept.sortBy { it.start }
        return Result(kept, stats, false)
    }
}
