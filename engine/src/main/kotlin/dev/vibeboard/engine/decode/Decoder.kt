// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/**
 * Per-character probabilities of the typing mistakes the channel allows besides a touch landing on the wrong key (which the touch model covers).
 * The defaults are generic round values for a typist with no data of their own: a few mistakes per thousand letters, a doubled letter
 * much more likely to be dropped than another letter, a spurious touch as likely to be a repeat or a neighbor as anything else.
 */
class MoveModel(
    /** a spurious touch before any intended letter */
    val pInsert: Double = 0.003,
    /** shares of spurious touches: a second tap of the previous key, a tap on a neighbor of it, anywhere else */
    val insRepeat: Double = 0.2, val insAdjacent: Double = 0.2, val insOther: Double = 0.6,
    /** an intended letter with no touch: when it repeats the previous letter, otherwise */
    val pOmitDouble: Double = 0.02, val pOmitOther: Double = 0.001,
    /** two adjacent letters touched in swapped order */
    val pSwap: Double = 0.001,
) {
    fun scaled(f: Double) = MoveModel(pInsert * f, insRepeat, insAdjacent, insOther, pOmitDouble * f, pOmitOther * f, pSwap * f)

    companion object {
        /**
         * Sets the rates from the export's word-class counters: spurious touches, missed letters and transpositions per labeled
         * word, converted to per-letter rates with the average word length [avgLetters] and the average number of doubled-letter
         * positions per word [avgDoubles] of ordinary text. Counts of missed letters are small, too few to measure the doubled-letter
         * effect, so a doubled letter is assumed [doubleFactor] times as likely to be missed as another letter.
         */
        fun fromCounters(c: (String) -> Double, avgLetters: Double, avgDoubles: Double, doubleFactor: Double = 8.0): MoveModel {
            val words = listOf("exact", "sub1", "several", "missed_double", "missed_other", "extra_repeat", "extra_adjacent", "extra_other",
                "transposition_same", "transposition_cross").sumOf { c("words.$it") }
            if (words < 50) return MoveModel()
            val extra = c("words.extra_repeat") + c("words.extra_adjacent") + c("words.extra_other")
            val miss = c("words.missed_double") + c("words.missed_other")
            val swap = c("words.transposition_same") + c("words.transposition_cross")
            val pIns = extra / words / avgLetters
            val pOther = miss / words / (avgLetters - avgDoubles)
            // shares of spurious touches, with add-one smoothing so that a share is never zero
            val sr = c("words.extra_repeat") + 1; val sa = c("words.extra_adjacent") + 1; val so = c("words.extra_other") + 1
            val st = sr + sa + so
            return MoveModel(pIns, sr / st, sa / st, so / st, minOf(0.2, pOther * doubleFactor), pOther, maxOf(swap / words / (avgLetters - 1), 3e-4))
        }
    }
}

class DecoderParams(
    /** combined score = log P_LM + alpha * log P(touches | w) */
    var alpha: Double = 1.0,
    /** a word replaces the literal string only if its score is better by this many nats */
    var margin: Double = 3.0,
    var beam: Int = 96,
    /** a letter is considered for a touch only within this many nats of the touch's best key */
    var pruneNats: Double = 9.0,
    var maxEdits: Int = 2,
    /** candidates handed to the language model: this many by touch + unigram, and the best few by touch alone */
    var topK: Int = 20, var touchTopK: Int = 8,
    /** weight of the best unigram log probability below a node in the beam ordering */
    var potentialWeight: Double = 1.0,
    /** the prior of a boundary that is a space tap landing on a letter: nats added per such boundary, on top of the space key's touch density at the tap (0: the density alone; kept apart from [pOmitSpace], the prior of a space never tapped) */
    var hiddenSpacePrior: Double = 0.0,
    /** only touches whose space density is within this many nats of their best letter are tried as a hidden space */
    var spaceGateNats: Double = 7.0,
    var moves: MoveModel = MoveModel(),
    var allowHiddenSpace: Boolean = true,
    /** margin for a replacement that differs from the literal only by apostrophes (dont / don't, its / it's): the touches are identical, so 0 lets the language model decide */
    var apostropheMargin: Double = 0.0,
    /** mistakes of spelling (null: none, as before) */
    var spelling: SpellingModel? = null,
    /**
     * mistakes of spelling as edits by letter and context ([SpellingChannel], docs/engine-decoder.md section "Spelling mistakes as edits of the channel"); when set it
     * is used instead of [spelling] (it carries its own letter-blind part, SpellingChannel.blind, by default the same flat model; null: [spelling] as before)
     */
    var channel: SpellingChannel? = null,
    /**
     * nats added to the language-model score of a literal that is not a lexicon word and has at most [shortUnknownMaxLen] letters: short unknown strings (abbreviations, interjections,
     * names) are more common among the words people type than the character model, trained on the lexicon's word types, makes them (see docs/engine-decoder.md section 14). 0: off.
     */
    var shortUnknownBonus: Double = 0.0,
    var shortUnknownMaxLen: Int = 4,
    /**
     * margin for replacing a literal that is not a lexicon word and that the caller does not know as a word (no literalLp); null: [margin]. A string outside
     * the lexicon and the typist's own dictionaries is more often a slip than a word meant as typed, so its replacement can need less evidence than the
     * replacement of a real word (docs/engine-decoder.md section 21). Apostrophe-only replacements keep [apostropheMargin].
     */
    var unknownMargin: Double? = null,
    /**
     * Rule version 42: a typed string that is a lexicon word of at least [realWordMinLp] is read with the spelling models OFF ([spelling], [channel]): a
     * speller's mistake turns a non-word into a word, so the channel must never propose another real word for a real one ("lake" is not "like" misspelled; real-word
     * confusions are for the context model, under the full word margin). The thumbs' own moves (a letter missed, an extra one, two swapped) still apply. true: the models
     * price every string alike, as up to rule version 41 (for comparisons).
     */
    var spellingOnRealWords: Boolean = false,
    /** a lexicon word counts as a real word for [spellingOnRealWords] when its unigram log probability is at least this (the lexicon's rare entries include typos of the corpus it was counted on) */
    var realWordMinLp: Double = -1000.0,
    /**
     * Segmentation (docs/engine-decoder.md, section "One to four words in one search"): the most words one token may be read as (1: one word only). A word
     * boundary inside the token is either a tap aimed at the space bar that landed on a letter (its touch term is the space key's density at the tap) or a
     * space that was never tapped (an omission, probability [pOmitSpace] per intended space). [allowHiddenSpace] false means one word only.
     */
    var maxWords: Int = 4,
    /**
     * probability that an intended space between two words gets no tap at all ("helloworld"): the channel's price of an omitted space, ln 0.001 = -6.9 nats per omitted
     * space (x alpha). Far below the price of a space tap that lands on a letter (its density, a few nats): a split by omissions alone needs strong evidence from the
     * language model. The public estimate of the rate is about 1% (0.3-3%, indirect); the user expects to miss a space by a wrong letter far more often than by
     * forgetting it, and in the simulation 0.001 has the fewest false splits of the values tried and the fewest words wrong where omissions are rare.
     */
    var pOmitSpace: Double = 0.001,
    /** beam states of multi-word readings, kept apart from (and never displacing) the one-word states, whose search is therefore exactly as before */
    var segBeam: Int = 8,
    /** word ends per layer that may open a boundary (best by touch + unigram of the words so far) */
    var segCutsPerLayer: Int = 2,
    /** multi-word readings scored by the language model (best by touch + unigram) */
    var segTopK: Int = 4,
    /** multi-word readings more than this many nats (touch x alpha + unigram) below the best one-word lexicon candidate are not scored */
    var segPrune: Double = 15.0,
    /** margin a multi-word reading needs over the literal; null: the literal's own class margin, like any other hypothesis */
    var splitMargin: Double? = null,
    /** the earlier two-word extension (one tap re-read as a space, two separate searches per gated tap) instead of the segmentation: for comparisons */
    var legacyHiddenSpace: Boolean = false,
    /**
     * Short words (docs/engine-decoder.md, section "Short words"): an extra margin for replacing a literal of few letters, [shortMargins][n] nats for a
     * literal of n letters (index 0 unused; longer literals: none), on top of the literal's class margin; apostrophe-only replacements keep
     * [apostropheMargin]. A one- or two-letter string the typist meant (a variable, an initial, "hm", "ty") is wrongly replaced at a far higher rate than a
     * longer one at the same margin, and such a replacement is very visible. Empty: none (the rule before rule version 8).
     */
    var shortMargins: DoubleArray = DoubleArray(0),
    /**
     * Run-together words (setting "Split run-together words", docs/engine-decoder.md section "Run-together words"): a typed string that is neither a lexicon word nor one of the
     * user's words, read as several words that are ALL common (each with a unigram log probability of at least [splitCommonMinLp]: "justate" as "just ate"), needs
     * this margin instead of the class margin (a negative value: such a reading may win while scoring below the typed string, which pays the unknown-word mass and
     * the omitted-space prior of ln [pOmitSpace]); only a reading whose letters are exactly the typed letters (a pure missed space: no letter dropped, added or replaced, apostrophes
     * aside) counts, so that "areonthe" is not turned into "aren't he". The reading is flagged [Hypothesis.commonSplit] so that the cascade's mixture can relax its own margin the same
     * way. null: off, the class margin as before.
     */
    var splitCommonMargin: Double? = null,
    var splitCommonMinLp: Double = -11.2,
    /**
     * The second, large vocabulary of the run-together rule (docs/engine-decoder.md section "A second, large dictionary for the run-together rule"): a typed string that is neither a lexicon
     * word nor one of the user's words, whose letters are exactly a joined string that [splitBlock] knows (a general word list: compounds, brands and jargon such as "upvote" or
     * "dataframe" that the keyboard's lexicon lacks), is not read as several words, by the relaxed margin or by any other, unless every word of the reading is at least
     * [splitBlockExemptLp] common (a run-together mistake of frequent words: "canbe", "doyou"). Active only with [splitCommonMargin] set. Such a reading is flagged [Hypothesis.blocked];
     * the cascade honors the flag. null: no second vocabulary.
     */
    var splitBlock: ((String) -> Boolean)? = null,
    var splitBlockExemptLp: Double = -8.5,
    /**
     * nats added to the language-model score of a literal that is one of [PhoneLexicon.CHAT_LETTERS] ("u" for you, "k" for ok), on top of
     * [shortUnknownBonus]: these letters are typed as words in chat far more often than other single letters, and "u" and "k" sit next to "i"
     * (section "Short words"). They are not lexicon words, so nothing is ever corrected to them. 0: off.
     */
    var chatLetterBonus: Double = 0.0,
    /**
     * Hyphens (docs/engine-decoder.md, section "Hyphens"): the probability that a hyphen of a hyphenated dictionary word was not typed ("wellknown" for
     * "well-known"). The hyphenated words ([Decoder.compounds]) are candidates of every one-word search with ln of this per hyphen added to their touch
     * term. 0: no hyphenated candidates (the rule before rule version 10).
     */
    var pOmitHyphen: Double = 0.0,
    /** the language-model score a side typed before a hyphen gets when it is one of [Compounds.PREFIXES] and no word (dictionary frequency, [UserWords] scale) */
    var prefixF: Int = UserWords.MIN_F,
    /**
     * Stray spaces (docs/engine-decoder.md, section "Stray spaces"): the probability that a tap registered as Space between two letters of one word was not
     * meant at all (a thumb brushing the bar). It is the prior of a spurious bar tap in [Decoder.decodeJoin], and of the hypothesis "this unknown string is
     * the start of a word that a stray Space interrupted", which [Decoder.decode] adds to the typed string's own probability (so that a fragment is less
     * readily corrected into another word). A bar tap meant as a letter needs no prior of its own: the touch model's density of that letter at the tap
     * weighs it. 0: off (no fragment term, no joins).
     */
    var pStraySpace: Double = 0.0,
    /** nats the best one-word reading of two tokens with the Space between them removed or read as a letter needs over their best reading as two words */
    var joinMargin: Double = 4.0,
    /** the join's one-word search also carries readings as several words (a Space tap that was the first word's last letter, the Space itself omitted) */
    var joinSplit: Boolean = true,
    /** a word's end followed by two Space taps: the prior that both were meant (the double-space period at a sentence end), against the first read as a letter */
    var pDoubleSpace: Double = 0.05,
    /** nats the word with its first Space tap read as a letter needs over the word and two Spaces ([Decoder.decodeLetterEnd]) */
    var endMargin: Double = 5.0,
    /**
     * A Backspace tap read as a missed letter (docs/engine-decoder.md, section "A Backspace tap read as a missed letter"): the prior that a qualifying
     * Backspace tap inside a word ([BkspTap]) was aimed at a letter. The reading "that tap was a letter" restores the letter it deleted and reads the tap as
     * a touch of a letter (that letter's density at the tap); the reading "the user meant to delete" keeps the composing word and prices the Backspace tap
     * with Backspace's own density, and the deleted tap with the density of the key it typed. The prior is counted once, like a language-model term.
     * 0: off (nothing is searched).
     */
    var pBkspLetter: Double = 0.0,
    /** the readings of [pBkspLetter] compete in the ranking and the decision; false: shadow (the ranking and the decision are those without them, [DecodeResult.bksp] says what they would have done) */
    var bkspLive: Boolean = false,
    /** a Backspace tap qualifies only within this many letter pitches of a letter key's cell (the reach of the key decision, TapFieldParams.reach) */
    var bkspReach: Double = 1.0,
    /**
     * The run pass (docs/engine-decoder.md, section "Runs of three to five words"): the most gaps (omitted spaces and space taps on letters) a token may be read with by the
     * second, wider search that runs only for a typed string that is not a word (no lexicon word, no word of the user's) of at least [runMinTaps] taps. 0: no run pass, the decoder
     * is exactly as before. The pass supplies readings of at least [runMinGaps] gaps; they compete with the other readings under the same decision rule.
     */
    var runGaps: Int = 0,
    /** the probability of an omitted space in the run pass (per gap); null: [pOmitSpace] */
    var runPOmit: Double? = null,
    var runMinGaps: Int = 2,
    var runMinTaps: Int = 8,
    /**
     * true: the run pass starts only when the typed letters, exactly as typed, can be cut into [runMinGaps] + 1 to [runGaps] + 1 common words (unigram log probability of at least
     * [splitCommonMinLp]): the reading the run-together rule needs. A typed string with a slipped letter is then left to the ordinary search. false: every typed string that is no word
     * of [runMinTaps] taps or more (for comparisons).
     */
    var runExact: Boolean = false,
    /** true: the run pass starts only when the ordinary search found a reading of two or more words for the typed string (within its prune) */
    var runNeedsMulti: Boolean = false,
    /** diagnostics: keep the readings only the run pass found even when they would not win the decision (they are dropped from the ranking otherwise) */
    var runKeepLosers: Boolean = false,
    /**
     * true: the run pass also cuts the typed letters, exactly as typed, into [runMinGaps] + 1 to [runGaps] + 1 common words by dynamic programming (the best cut for each number of words by the sum of
     * the words' unigram log probabilities): the beam search keeps too few states to find an exactly typed run of four or more words reliably, this finds it at once.
     */
    var runExactCuts: Boolean = true,
    /** readings of the run pass (beam and exact cuts) that are scored by the n-gram */
    var runTopK: Int = 8,
    /** tokens of up to this many taps are searched by the run pass (the ordinary search stops at 24; at most 32) */
    var runMaxTaps: Int = 32,
    /** the run pass's own beam: multi-word states kept per layer, word ends per layer that open a boundary, and the prune below the best one-word state (nats) */
    var runBeam: Int = 32,
    var runCuts: Int = 4,
    var runPrune: Double = 40.0,
    /** the run pass gives up (no reading from it) after this many milliseconds; 0: no limit */
    var runBudgetMs: Double = 25.0,
) {
    /** the extra margin of [shortMargins] for replacing [literal] (its letters and digits counted: a digit slip such as "5he" is a three-key word) */
    fun shortMarginFor(literal: String): Double {
        val n = literal.count { it in 'a'..'z' || it in '0'..'9' }
        return if (n >= 1 && n < shortMargins.size) shortMargins[n] else 0.0
    }
}

/**
 * A Backspace tap inside the word being typed that may have been aimed at a letter (docs/engine-decoder.md, section "A Backspace tap read as a missed letter").
 * The Backspace deleted the letter typed by the tap at ([dx], [dy]), which had typed [dCode]; that letter stood at index [pos] of the word's taps (the taps
 * before [pos] are the word's current taps before it, the taps from [pos] on were typed after the Backspace). ([bx], [by]): the Backspace tap.
 * Coordinates in keyboard px like the letter taps.
 */
class BkspTap(val pos: Int, val dx: Double, val dy: Double, val dCode: Int, val bx: Double, val by: Double) {
    companion object {
        /** the Backspace key's code in the keyboard's key table (the collector's Keys.BACKSPACE) */
        const val CODE = -1
        /** at most this many Backspace taps of one word are read as letters, each in a reading of its own (two in one word: far below one in a million words) */
        const val MAX = 2
    }
}

/**
 * What the Backspace readings did in one decode: [considered] qualifying taps given, [inReach] of them searched, [best] the best reading with a Backspace tap
 * as a letter (null: none), [lead] its score over the typed string's (nats; -infinity without one), [wouldOutput] the decision with those readings in the
 * ranking, and [wins] whether that decision is one of them.
 */
class BkspInfo(val considered: Int, val inReach: Int, val best: Hypothesis?, val lead: Double, val wouldOutput: String, val wins: Boolean)

private const val IDX_I = 'i' - 'a'
private const val IDX_E = 'e' - 'a'

/**
 * One reading of the taps. [lmLogProb] is the decoder's language-model score (the n-gram, the personal store's weight, the user words and the typed string's own
 * protection included); [lmBase] the same without anything learned from the user (the background model, with the short-unknown bonus of the typed string), so that
 * `lmLogProb - lmBase` is what the user's own words add ([CascadeRule.decide] weighs it separately); [userWord]: a word outside the lexicon that the user's
 * dictionaries or the personal store know (a word of the user-word trie, or the typed string the caller knows as a word).
 */
class Hypothesis(val text: String, val touchLogLik: Double, val lmLogProb: Double, val score: Double, val isLiteral: Boolean, val words: Int,
                 val lmBase: Double = lmLogProb, val userWord: Boolean = false,
                 /** one character per word boundary of a multi-word reading: [BOUNDARY_TAP] a tap aimed at the space bar that landed on a letter, [BOUNDARY_OMIT] a space never tapped */
                 val bounds: String = "",
                 /** a reading in which a Backspace tap inside the word was a letter ([BkspTap], [DecoderParams.pBkspLetter]): the letter it deleted is restored */
                 val bksp: Boolean = false) {
    /** a reading of several common words of a typed string that is no word ([DecoderParams.splitCommonMargin]); set by the decoder after the ranking */
    var commonSplit: Boolean = false
    /** a reading of several words of a typed string that the second vocabulary knows as one word ([DecoderParams.splitBlock]): never chosen; set by the decoder after the ranking */
    var blocked: Boolean = false
    companion object {
        const val BOUNDARY_TAP = 't'
        const val BOUNDARY_OMIT = 'o'
    }
}

/**
 * [Decoder.decodeJoin]: the best one-word reading of two tokens over the Space between them ([text], null: none; [kind]: the Space tap [REMOVED],
 * read as a [LETTER], [OTHER] (with other corrections), or [SPLIT] (several words: the tap a letter and a Space omitted)), its score, the best reading as two words ([pairScore]: [first], [second]), [lead] = the
 * difference and [join] = whether it passes [DecoderParams.joinMargin].
 */
class JoinResult(val text: String?, val kind: Char, val lead: Double, val score: Double, val pairScore: Double, val first: String, val second: String, val join: Boolean,
                 /** the first token's decision on its own without the fragment term (whether the term held it back: committed as typed, this another word) */
                 val firstAlone: String = "") {
    companion object { const val REMOVED = 'x'; const val LETTER = 'l'; const val OTHER = 'o'; const val SPLIT = 's' }
}

class DecodeResult(
    /** what the keyboard would type: the key under each touch */
    val literal: String,
    /** every hypothesis, best score first (the literal among them) */
    val ranked: List<Hypothesis>,
    /** what to commit */
    val output: String,
    /** a two-word hypothesis (a space hidden inside the token) was generated */
    val hiddenSpaceTried: Boolean = false,
    /** the literal is not a lexicon word and the caller did not give it a probability as a word (see [DecoderParams.unknownMargin]) */
    val literalUnknown: Boolean = false,
    /** what the Backspace readings did ([DecoderParams.pBkspLetter]); null: none was asked for or none qualified */
    val bksp: BkspInfo? = null,
) {
    val changed get() = output != literal
    fun top(k: Int): List<String> = ranked.take(k).map { it.text }
    /** the share of reading [text] in the softmax over all readings (scores read as log probabilities): about the chance that it is the word meant; 0 when it is no reading */
    fun share(text: String): Double {
        if (ranked.isEmpty()) return 0.0
        val top = ranked.maxOf { it.score }
        var z = 0.0; var o = 0.0
        for (h in ranked) { val e = Math.exp(h.score - top); z += e; if (h.text == text) o = maxOf(o, e) }
        return o / z
    }
    /** the best reading as two or more words (null: none was generated) */
    val bestMulti: Hypothesis? get() = ranked.firstOrNull { it.words > 1 }
    /** the best reading as one word that is not the literal */
    val bestOneOther: Hypothesis? get() = ranked.firstOrNull { it.words == 1 && !it.isLiteral && it.text != literal }
}

/**
 * Noisy-channel word decoder: ranks lexicon words (and one two-word split) by log P_LM(w | context) + alpha * log P(touches | w), with
 * P(touches | w) from a beam search over the lexicon trie. One instance per thread.
 */
class Decoder(val lex: Lexicon, val touch: TouchModel, val lm: LanguageModel, val params: DecoderParams = DecoderParams()) {
    private val pitch = touch.geometry.pitch
    private val letterIdx = IntArray(26) { touch.indexOf('a'.code + it) }
    private val spaceIdx = touch.indexOf(32)
    /** taps beyond which the ordinary search does not decode a token; the run pass raises it for its own search ([DecoderParams.runMaxTaps]) */
    private var maxTouches = 24
    private val touchCap = TOUCH_CAP
    /** the run pass's deadline (System.nanoTime), 0: none */
    private var deadlineNs = 0L
    /** runs of the run pass that gave up for the time budget (diagnostics) */
    @JvmField var runPassTimeouts = 0
    @JvmField var runPasses = 0
    private val maxDepth = 40
    private val sets = Array(touchCap + 3) { StateSet() }
    private val ll = DoubleArray(touchCap * 26)
    private val best = DoubleArray(touchCap)
    private val avg = DoubleArray(touchCap)
    private val adjMemo = DoubleArray(touchCap * 26)
    private val buckets = Array(maxDepth + 2) { IntList() }
    private val adj: Array<IntArray> = Array(26) { a ->
        val ka = touch.geometry.byCode['a'.code + a]!!
        (0 until 26).filter { b -> b != a && touch.geometry.byCode['a'.code + b]!!.let { kb ->
            Math.abs(kb.cx - ka.cx) < 1.6 * pitch && Math.abs(kb.cy - ka.cy) < 1.2 * ka.h } }.toIntArray()
    }
    private val bestByWord = DoubleArray(lex.size) { Double.NEGATIVE_INFINITY }
    private val touched = IntList()
    // search output
    private var candWords = IntArray(64); private var candLl = DoubleArray(64); private var candN = 0

    private var lMatchOther = 0.0; private var lMatchDouble = 0.0; private var lIns = 0.0; private var lOmitOther = 0.0; private var lOmitDouble = 0.0; private var lSwap = 0.0
    private var lInsRepeat = 0.0; private var lInsAdj = 0.0; private var lInsOther = 0.0
    private var spOn = false
    private var lSpSubV = 0.0; private var lSpSubO = 0.0; private var lSpOm = 0.0; private var lSpOmD = 0.0; private var lSpIns = 0.0; private var lSpInsD = 0.0; private var lSpSwap = 0.0; private var lSpSwapIe = 0.0
    private val bestKey = IntArray(touchCap)
    // the spelling channel (params.channel): log probabilities by letter, the first-letter factors, and per-tap memos of the sums over the tapped key
    private var chOn = false
    private var chOf: SpellingChannel? = null
    private val lChSub = DoubleArray(26 * 26); private val lChDel = DoubleArray(26); private val lChDelD = DoubleArray(26)
    private val lChIns = DoubleArray(26); private val lChInsD = DoubleArray(26); private var lChSwap = 0.0; private var lChSwapIe = 0.0
    private val lChFirst = DoubleArray(4); private var lChLastDel = 0.0
    // substitution factors by position class (SpellingChannel.posVV / posOther, ln); chM: the taps of the search or alignment in progress (the last tap is a class of its own)
    private val lPosVV = DoubleArray(4); private val lPosOth = DoubleArray(4); private var posOn = false; private var chM = 0
    // the channel's letter-blind component (SpellingChannel.blind) and the edits it prices
    private var bX = false; private var bS = false; private var bO = false; private var bW = false
    private var lBSubV = 0.0; private var lBSubO = 0.0; private var lBOm = 0.0; private var lBOmD = 0.0; private var lBIns = 0.0; private var lBInsD = 0.0; private var lBSwap = 0.0; private var lBSwapIe = 0.0
    private val subMemo = DoubleArray(touchCap * 26)
    private val insMemo = DoubleArray(touchCap * 27)
    private val isVowel = BooleanArray(27) { it == 0 || it == 4 || it == 8 || it == 14 || it == 20 }

    // segmentation: the words completed before the current one, as a chain of records (record 0: none); one table per search
    private var segOn = false
    private var segN = 1
    private var segParent = IntArray(256); private var segWord = IntArray(256); private var segType = ByteArray(256)
    private var segCount = IntArray(256); private var segLp = DoubleArray(256)
    private val segIndex = HashMap<Long, Int>()
    /** word ends of the current layer that may open a boundary: state index and ordering score */
    private var cutK = IntArray(64); private var cutPot = DoubleArray(64); private var cutN = 0
    private val late = IntList()
    private val spaceLl = DoubleArray(touchCap)
    private val spaceGate = BooleanArray(touchCap)
    private var lOmitSp = 0.0; private var lSpaceTap = 0.0
    /** [decodeJoin]: index (relative to the searched range) of the tap that registered as Space inside the joined taps, -1 none; its cost when read as spurious */
    private var strayRel = -1; private var strayIns = 0.0
    // per-search constants of the expansion
    private var omitThr0 = 0.0; private var omitThrS = 0.0
    /** the multi-word readings that end at the last layer of the latest search of the lexicon: (record, last word) -> touch log-likelihood */
    private val multiBest = HashMap<Long, Double>()
    private class Multi(val words: List<String>, val bounds: String, val ll: Double, val uni: Double)

    private fun newSeg(parent: Int, word: Int, type: Int, pos: Int): Int {
        val key = ((parent.toLong() * (lex.size + 1) + word) * 2 + type) * 64 + pos
        segIndex[key]?.let { return it }
        if (segN == segParent.size) {
            val n = segN * 2
            segParent = segParent.copyOf(n); segWord = segWord.copyOf(n); segType = segType.copyOf(n); segCount = segCount.copyOf(n); segLp = segLp.copyOf(n)
        }
        val g = segN++
        segParent[g] = parent; segWord[g] = word; segType[g] = type.toByte(); segCount[g] = segCount[parent] + 1; segLp[g] = segLp[parent] + lex.lp[word]
        segIndex[key] = g
        return g
    }

    // ---- incremental search (docs/engine-decoder.md, section "Incremental beam search") ----
    /**
     * true: a search of the lexicon over taps that begin with the taps of an earlier search of the same lexicon (a word growing letter by letter) continues from that
     * search's checkpoint instead of starting at the first layer; the result is bit for bit that of the full search. false: every search runs from the first layer.
     */
    @Volatile var incrementalSearch = true
    /** how many searches continued from a checkpoint (tests and the evaluation tools; not stored anywhere) */
    var resumedSearches = 0L; private set

    /** the n states of a layer (a copy; the layer's hash table is rebuilt by [StateSet.load]) */
    private class Snap {
        var n = 0; var node = IntArray(0); var e = IntArray(0); var score = DoubleArray(0); var g = IntArray(0)
        fun take(s: StateSet) {
            val c = s.n
            if (node.size < c) { node = IntArray(c * 2); e = IntArray(c * 2); score = DoubleArray(c * 2); g = IntArray(c * 2) }
            System.arraycopy(s.node, 0, node, 0, c); System.arraycopy(s.e, 0, e, 0, c); System.arraycopy(s.score, 0, score, 0, c); System.arraycopy(s.g, 0, g, 0, c)
            n = c
        }
    }

    /**
     * The state of a search of [lx] over [m] taps when its layer m-1 is about to start: layers 0..m-2 are final and layers m-1 and m hold what they received from
     * them. A search over more taps, the first [m] of which are these taps, runs layers 0..m-2 exactly as that search did (a layer i reads only taps i and i+1,
     * and what depends on the number of taps ([i] == m, [i] < m, i + 1 < m, i <= m - 2) is the same for every layer up to m-2 whatever the number is), so it may
     * start at layer m-1 from this. Everything else the search reads is in the key: the lexicon, the segmentation flag, the stray-space tap and its price, the
     * moves, the spelling channel and the parameters of the beam ([fingerprint]).
     */
    private class Ck {
        var lx: Lexicon? = null
        var m = 0; var seg = false; var chOf: SpellingChannel? = null; var strayRel = 0; var strayIns = 0.0
        var xs = DoubleArray(0); var ys = DoubleArray(0); var fp = DoubleArray(0)
        val a = Snap(); val b = Snap()
        var segN = 1
        var segParent = IntArray(0); var segWord = IntArray(0); var segType = ByteArray(0); var segCount = IntArray(0); var segLp = DoubleArray(0)
        var stamp = 0L
    }
    private val cks = ArrayList<Ck>()
    private var ckClock = 0L
    private val fpNow = DoubleArray(FP_SIZE)

    /** every value the search reads besides the taps, the lexicon and the stray-space tap (the parameters can be changed in place, so they are compared by value) */
    private fun fingerprint() {
        val p = params; val f = fpNow
        f[0] = p.beam.toDouble(); f[1] = p.segBeam.toDouble(); f[2] = p.segPrune; f[3] = p.pruneNats; f[4] = p.maxEdits.toDouble(); f[5] = p.potentialWeight
        f[6] = p.spaceGateNats; f[7] = p.maxWords.toDouble(); f[8] = (if (p.allowHiddenSpace) 1.0 else 0.0) + (if (p.legacyHiddenSpace) 2.0 else 0.0) + (if (spOn) 4.0 else 0.0) +
            (if (chOn) 8.0 else 0.0) + (if (bX) 16.0 else 0.0) + (if (bS) 32.0 else 0.0) + (if (bO) 64.0 else 0.0) + (if (bW) 128.0 else 0.0)
        f[9] = p.segCutsPerLayer.toDouble()
        f[10] = lMatchOther; f[11] = lMatchDouble; f[12] = lIns; f[13] = lOmitOther; f[14] = lOmitDouble; f[15] = lSwap; f[16] = lInsRepeat; f[17] = lInsAdj; f[18] = lInsOther
        f[19] = lOmitSp; f[20] = lSpaceTap
        f[21] = lSpSubV; f[22] = lSpSubO; f[23] = lSpOm; f[24] = lSpOmD; f[25] = lSpIns; f[26] = lSpInsD; f[27] = lSpSwap; f[28] = lSpSwapIe
        f[29] = lBSubV; f[30] = lBSubO; f[31] = lBOm; f[32] = lBOmD; f[33] = lBIns; f[34] = lBInsD; f[35] = lBSwap; f[36] = lBSwapIe
    }

    private fun sameBits(a: Double, b: Double) = java.lang.Double.doubleToRawLongBits(a) == java.lang.Double.doubleToRawLongBits(b)

    /** the checkpoint with the most taps that a search of [m] taps ([xs], [ys] from [from]) may continue from, or null */
    private fun findCk(lx: Lexicon, seg: Boolean, xs: DoubleArray, ys: DoubleArray, from: Int, m: Int): Ck? {
        val ch = if (chOn) chOf else null
        var best: Ck? = null
        for (c in cks) {
            if (c.lx !== lx || c.seg != seg || c.m > m || c.chOf !== ch || c.strayRel != strayRel || !sameBits(c.strayIns, strayIns)) continue
            if (best != null && best.m >= c.m) continue
            if (!java.util.Arrays.equals(c.fp, fpNow)) continue
            var ok = true
            for (t in 0 until c.m) if (!sameBits(c.xs[t], xs[from + t]) || !sameBits(c.ys[t], ys[from + t])) { ok = false; break }
            if (ok) best = c
        }
        return best
    }

    /** puts the checkpoint's seg records and the layers m-1 and m into the working arrays; returns the layer to start at */
    private fun restoreCk(c: Ck, m: Int): Int {
        val need = c.segN
        if (segParent.size < need) {
            var n = segParent.size; while (n < need) n *= 2
            segParent = segParent.copyOf(n); segWord = segWord.copyOf(n); segType = segType.copyOf(n); segCount = segCount.copyOf(n); segLp = segLp.copyOf(n)
        }
        System.arraycopy(c.segParent, 0, segParent, 0, need); System.arraycopy(c.segWord, 0, segWord, 0, need); System.arraycopy(c.segType, 0, segType, 0, need)
        System.arraycopy(c.segCount, 0, segCount, 0, need); System.arraycopy(c.segLp, 0, segLp, 0, need)
        // the index of records is not kept: its key contains the layer a record was made in, so a record of a later layer never meets one of the layers before the checkpoint
        segN = need; segIndex.clear()
        val start = c.m - 1
        sets[start].load(c.a.n, c.a.node, c.a.e, c.a.score, c.a.g); sets[start + 1].load(c.b.n, c.b.node, c.b.e, c.b.score, c.b.g)
        for (i in start + 2..m + 1) sets[i].clear()
        return start
    }

    /** keeps the state at the start of layer m-1 of the search that is running ([c]: the checkpoint it continued from, rewritten in place; null: a new or the oldest one) */
    private fun saveCk(c0: Ck?, lx: Lexicon, seg: Boolean, xs: DoubleArray, ys: DoubleArray, from: Int, m: Int) {
        val c = c0 ?: if (cks.size < MAX_CK) Ck().also { cks += it } else cks.minByOrNull { it.stamp }!!
        c.lx = null
        c.a.take(sets[m - 1]); c.b.take(sets[m])
        val n = segN
        if (c.segParent.size < n) { c.segParent = IntArray(n * 2); c.segWord = IntArray(n * 2); c.segType = ByteArray(n * 2); c.segCount = IntArray(n * 2); c.segLp = DoubleArray(n * 2) }
        System.arraycopy(segParent, 0, c.segParent, 0, n); System.arraycopy(segWord, 0, c.segWord, 0, n); System.arraycopy(segType, 0, c.segType, 0, n)
        System.arraycopy(segCount, 0, c.segCount, 0, n); System.arraycopy(segLp, 0, c.segLp, 0, n)
        c.segN = n
        if (c.xs.size < m) { c.xs = DoubleArray(m); c.ys = DoubleArray(m) }
        System.arraycopy(xs, from, c.xs, 0, m); System.arraycopy(ys, from, c.ys, 0, m)
        c.fp = fpNow.copyOf()
        c.m = m; c.seg = seg; c.chOf = if (chOn) chOf else null; c.strayRel = strayRel; c.strayIns = strayIns
        c.stamp = ++ckClock
        c.lx = lx
    }

    private fun setMoves() {
        val m = params.moves
        lMatchOther = ln(1 - m.pOmitOther) + ln(1 - m.pInsert)
        lMatchDouble = ln(1 - m.pOmitDouble) + ln(1 - m.pInsert)
        lIns = ln(m.pInsert); lOmitOther = ln(m.pOmitOther); lOmitDouble = ln(m.pOmitDouble); lSwap = ln(m.pSwap)
        lInsRepeat = ln(m.insRepeat); lInsAdj = ln(m.insAdjacent); lInsOther = ln(m.insOther)
        lOmitSp = ln(params.pOmitSpace); lSpaceTap = ln(1 - params.pOmitSpace) + params.hiddenSpacePrior
        val sp = params.spelling
        spOn = sp != null
        if (sp != null) {
            lSpSubV = ln(sp.pVowelSub / 4); lSpSubO = ln(sp.pOtherSub / 25); lSpOm = ln(sp.pOmit); lSpOmD = ln(sp.pOmitDouble)
            lSpIns = ln(sp.pInsert); lSpInsD = ln(sp.pInsertDouble); lSpSwap = ln(sp.pSwap); lSpSwapIe = lSpSwap + ln(sp.ieEiFactor)
        }
        val ch = params.channel
        chOn = ch != null
        if (ch != null) {
            spOn = true
            if (ch !== chOf) {
                for (k in 0 until 26 * 26) lChSub[k] = ln(ch.sub[k])
                for (k in 0 until 26) { lChDel[k] = ln(ch.del[k]); lChDelD[k] = ln(ch.delDbl[k]); lChIns[k] = ln(ch.ins[k]); lChInsD[k] = ln(ch.insDbl[k]) }
                lChSwap = ln(ch.swap); lChSwapIe = ln(ch.swapIe)
                for (k in 0 until 4) lChFirst[k] = ln(ch.first[k])
                lChLastDel = ln(ch.lastDel)
                val pv = ch.posVV; val po = ch.posOther
                for (k in 0 until 4) { lPosVV[k] = if (pv != null) ln(pv[k]) else 0.0; lPosOth[k] = if (po != null) ln(po[k]) else 0.0 }
                chOf = ch
            }
            posOn = ch.posVV != null || ch.posOther != null
            val bl = ch.blind
            bX = bl != null && 'x' in ch.blindOps; bS = bl != null && 's' in ch.blindOps; bO = bl != null && 'o' in ch.blindOps; bW = bl != null && 'w' in ch.blindOps
            if (bl != null) {
                lBSubV = ln(bl.pVowelSub / 4); lBSubO = ln(bl.pOtherSub / 25); lBOm = ln(bl.pOmit); lBOmD = ln(bl.pOmitDouble)
                lBIns = ln(bl.pInsert); lBInsD = ln(bl.pInsertDouble); lBSwap = ln(bl.pSwap); lBSwapIe = lBSwap + ln(bl.ieEiFactor)
            }
        }
    }

    /** spelling channel: ln of the sum over the tapped key y of P(intended [x] typed as y) x the density of tap [t] under y (memo per tap) */
    private fun chSub(t: Int, x: Int): Double {
        val key = t * 26 + x
        var v = subMemo[key]
        if (v.isNaN()) {
            val b = best[t]; var s = 0.0
            val pc = if (posOn) SpellingChannel.posClass(t, chM) else -1
            if (pc < 0) { for (y in 0 until 26) if (y != x) s += exp(lChSub[x * 26 + y] + ll[t * 26 + y] - b) }
            else for (y in 0 until 26) if (y != x) s += exp(lChSub[x * 26 + y] + (if (isVowel[x] && isVowel[y]) lPosVV[pc] else lPosOth[pc]) + ll[t * 26 + y] - b)
            v = if (s > 0) b + ln(s) else Double.NEGATIVE_INFINITY; subMemo[key] = v
        }
        return v
    }

    /** spelling channel: ln of the sum over the tapped key y of P(an extra y after [prev]) x the density of tap [t] under y (memo per tap) */
    private fun chIns(t: Int, prev: Int): Double {
        val key = t * 27 + prev + 1
        var v = insMemo[key]
        if (v.isNaN()) {
            val b = best[t]; var s = 0.0
            for (y in 0 until 26) s += exp((if (y == prev) lChInsD[y] else lChIns[y]) + ll[t * 26 + y] - b)
            v = b + ln(s); insMemo[key] = v
        }
        return v
    }

    /** spelling channel: ln P(the intended letter [sym] omitted) after [last] (-1: the first letter); [atEnd]: after the last tap (the last letter) */
    private fun chDel(sym: Int, last: Int, atEnd: Boolean): Double = (if (sym == last) lChDelD[sym] else lChDel[sym]) + (if (last < 0) lChFirst[SpellingChannel.DEL] else 0.0) + (if (atEnd) lChLastDel else 0.0)
    private fun chSwap(a: Int, b: Int, last: Int): Double =
        (if ((a == IDX_I && b == IDX_E) || (a == IDX_E && b == IDX_I)) lChSwapIe else lChSwap) + (if (last < 0) lChFirst[SpellingChannel.SWAP] else 0.0)

    // the channel with its letter-blind component (SpellingChannel.blind): each price is the sum of the speller's tables and, for the edits in blindOps, the blind model
    /** ln P(an extra tap [t] after [last]) of the speller's tables (with the first-letter factor) */
    private fun chInsT(t: Int, last: Int): Double = chIns(t, last) + (if (last < 0) lChFirst[SpellingChannel.INS] else 0.0)
    /** ln P(an extra tap [t] after [last]) of the letter-blind component: a tap not meant as any letter, at its own key (or a repeat of [last]) */
    private fun chInsB(t: Int, last: Int): Double = if (!bX) Double.NEGATIVE_INFINITY else lse(lBIns + best[t], if (last >= 0) lBInsD + ll[t * 26 + last] else Double.NEGATIVE_INFINITY)
    /** the price of an extra tap [t] after [last] with the thumbs' own term [motor]: the sum of the thumbs' term, the tables and the letter-blind part */
    private fun chInsWith(t: Int, last: Int, motor: Double): Double = lse(motor, lse(chInsT(t, last), chInsB(t, last)))
    private fun chSubAll(t: Int, x: Int, last: Int): Double {
        val c = chSub(t, x) + (if (last < 0) lChFirst[SpellingChannel.SUB] else 0.0)
        return if (bS) lse(c, (if (isVowel[x] && isVowel[bestKey[t]]) lBSubV else lBSubO) + best[t]) else c
    }
    private fun chDelAll(sym: Int, last: Int, atEnd: Boolean): Double { val c = chDel(sym, last, atEnd); return if (bO) lse(c, if (sym == last) lBOmD else lBOm) else c }
    private fun chSwapAll(a: Int, b: Int, last: Int): Double {
        val c = chSwap(a, b, last); return if (bW) lse(c, if ((a == IDX_I && b == IDX_E) || (a == IDX_E && b == IDX_I)) lBSwapIe else lBSwap) else c
    }

    private fun lse(a: Double, b: Double): Double { val m = max(a, b); return if (m == Double.NEGATIVE_INFINITY) m else m + ln(exp(a - m) + exp(b - m)) }

    /** log density of a spurious touch at touch t given the previous letter (symbol or -1). */
    private fun insDensity(t: Int, prev: Int): Double {
        var r = lInsOther + avg[t]
        if (prev >= 0) {
            r = lse(r, lInsRepeat + ll[t * 26 + prev])
            val key = t * 26 + prev
            var a = adjMemo[key]
            if (a.isNaN()) {
                val ns = adj[prev]
                var s = Double.NEGATIVE_INFINITY
                for (x in ns) s = lse(s, ll[t * 26 + x])
                a = s - ln(ns.size.toDouble()); adjMemo[key] = a
            }
            r = lse(r, lInsAdj + a)
        }
        return r
    }

    /**
     * Beam search over touches [from, to): leaves candidates (word index, log P(touches | word)) in candWords/candLl, unsorted. With [segOn] (a decode of the
     * whole token in the main lexicon) the beam also carries multi-word readings: at a state where a word ends, a boundary goes back to the root of the trie,
     * either over the next tap read as a space (its density under the space key) or without a tap (an omitted space, [DecoderParams.pOmitSpace]). Those
     * states carry their record of completed words, compete for their own [DecoderParams.segBeam] slots and never take a slot of a one-word state, so the
     * one-word part of the search is the same as without them; the readings that end at the last layer are left in [multiBest].
     */
    private fun search(lx: Lexicon, bw: DoubleArray, xs: DoubleArray, ys: DoubleArray, from: Int, to: Int, inc: Boolean = false) {
        candN = 0
        multiBest.clear()   // also when the token is too long: the readings of an earlier search must never be read as these
        val m = to - from
        if (m <= 0 || m > maxTouches) return
        chM = m
        val p = params
        val seg = segOn && lx === lex && p.maxWords > 1 && p.allowHiddenSpace && !p.legacyHiddenSpace && spaceIdx >= 0 && m >= 3
        multiBest.clear()
        for (t in 0 until m) {
            val xp = xs[from + t] / pitch; val yp = ys[from + t] / pitch
            var b = Double.NEGATIVE_INFINITY; var s = Double.NEGATIVE_INFINITY; var bk = 0
            for (k in 0 until 26) {
                val v = touch.logDensityIdx(letterIdx[k], xp, yp)
                ll[t * 26 + k] = v; adjMemo[t * 26 + k] = Double.NaN
                if (v > b) { b = v; bk = k }
                s = lse(s, v)
            }
            if (chOn) { java.util.Arrays.fill(subMemo, t * 26, t * 26 + 26, Double.NaN); java.util.Arrays.fill(insMemo, t * 27, t * 27 + 27, Double.NaN) }
            best[t] = b; avg[t] = s - ln(26.0); bestKey[t] = bk
            if (seg) {
                val sv = touch.logDensityIdx(spaceIdx, xp, yp)
                spaceLl[t] = sv; spaceGate[t] = sv >= b - p.spaceGateNats
            }
        }
        // incremental: continue from the checkpoint of an earlier search over the first taps of these (see [Ck]); everything else starts at layer 0
        val useCk = inc && incrementalSearch && m >= 2
        var ck: Ck? = null
        if (useCk) { fingerprint(); ck = findCk(lx, seg, xs, ys, from, m) }
        val start: Int
        if (ck != null) { ck.stamp = ++ckClock; start = restoreCk(ck, m); resumedSearches++ }
        else {
            start = 0
            segN = 1; segIndex.clear()
            for (i in 0..m + 1) sets[i].clear()
            sets[0].add(0, 0, 0.0)
        }
        val beta = p.potentialWeight
        for (i in start..m) {
            if (deadlineNs != 0L && System.nanoTime() > deadlineNs) { multiBest.clear(); candN = 0; runPassTimeouts++; return }
            if (useCk && i == m - 1 && (ck == null || ck.m != m)) saveCk(ck, lx, seg, xs, ys, from, m)
            val s = sets[i]
            // beam: keep the best states by score + optimistic unigram bound (multi-word states: plus the unigram of their completed words), one-word and multi-word apart
            var thr0 = Double.NEGATIVE_INFINITY; var thrS = Double.NEGATIVE_INFINITY
            var bestPot0 = Double.NEGATIVE_INFINITY; var bestPotS = Double.NEGATIVE_INFINITY
            val n0 = s.n
            val pot = DoubleArray(n0)
            var nOne = 0
            for (k in 0 until n0) {
                val g = s.g[k]
                if (g == 0) { pot[k] = s.score[k] + beta * lx.maxLp[s.node[k]]; if (pot[k] > bestPot0) bestPot0 = pot[k]; nOne++ }
                else { pot[k] = s.score[k] + segLp[g] + beta * lx.maxLp[s.node[k]]; if (pot[k] > bestPotS) bestPotS = pot[k] }
            }
            if (nOne == n0) {
                if (n0 > p.beam) thr0 = Select.kthSmallest(pot.copyOf(), n0, n0 - p.beam)
            } else {
                if (nOne > p.beam) { val a = DoubleArray(nOne); var q = 0; for (k in 0 until n0) if (s.g[k] == 0) a[q++] = pot[k]; thr0 = Select.kthSmallest(a, nOne, nOne - p.beam) }
                val nS = n0 - nOne
                if (nS > p.segBeam) { val a = DoubleArray(nS); var q = 0; for (k in 0 until n0) if (s.g[k] != 0) a[q++] = pot[k]; thrS = Select.kthSmallest(a, nS, nS - p.segBeam) }
            }
            omitThr0 = bestPot0 - 14.0; omitThrS = bestPotS - 14.0
            // a multi-word state far below the best one-word state cannot win (its words would need [DecoderParams.segPrune] nats from the n-gram): out of the beam
            if (bestPot0 > Double.NEGATIVE_INFINITY) thrS = max(thrS, bestPot0 - p.segPrune)
            for (b in buckets) b.clear()
            for (k in 0 until n0) if (pot[k] >= (if (s.g[k] == 0) thr0 else thrS)) buckets[lx.depth[s.node[k]].coerceAtMost(maxDepth)].add(k)
            cutN = 0
            var d = 0
            while (d <= maxDepth) {
                val bk = buckets[d]; var q = 0
                while (q < bk.n) expand(lx, s, i, m, bk.a[q++], d, false, seg)
                d++
            }
            if (seg && cutN > 0) {
                // the best few word ends open a boundary: a tap read as a space (the next word starts after it) or an omitted space (it starts at this tap)
                val order = (0 until cutN).sortedByDescending { cutPot[it] }.take(p.segCutsPerLayer)
                late.clear()
                for (c in order) {
                    val k = cutK[c]
                    val node = s.node[k]; val e = s.e[k]; val sc = s.score[k]; val g = s.g[k]
                    val w = lx.wordOf[node]
                    if (i <= m - 2 && spaceGate[i]) sets[i + 1].add(0, e, sc + lSpaceTap + spaceLl[i], newSeg(g, w, 0, i))
                    val before = s.n
                    // an omitted space: its root is expanded in this layer, outside the beam, so it is held to the same bound here
                    if (sc + lOmitSp + segLp[g] + lx.lp[w] + beta * lx.maxLp[0] < bestPot0 - p.segPrune) continue
                    val idx = s.add(0, e, sc + lOmitSp, newSeg(g, w, 1, i))
                    if (idx >= before) late.add(idx)
                }
                // the root states of omitted spaces start their word at this very tap: expanded now (no further boundary from them in this layer); their letter
                // omissions are pruned like any multi-word state, against the best multi-word potential of the layer including them
                var bestLate = bestPotS
                for (q in 0 until late.n) { val k = late.a[q]; bestLate = max(bestLate, s.score[k] + segLp[s.g[k]] + beta * lx.maxLp[s.node[k]]) }
                omitThrS = bestLate - 14.0
                var q = 0
                while (q < late.n) expand(lx, s, i, m, late.a[q++], 0, true, seg)
            }
        }
        // collect words that end at the last layer
        val fin = sets[m]
        touched.clear()
        for (k in 0 until fin.n) {
            val w = lx.wordOf[fin.node[k]]
            if (w < 0) continue
            val g = fin.g[k]
            if (g != 0) {
                val key = g.toLong() * (lex.size + 1) + w
                val old = multiBest[key]
                if (old == null || fin.score[k] > old) multiBest[key] = fin.score[k]
                continue
            }
            if (bw[w] == Double.NEGATIVE_INFINITY) touched.add(w)
            if (fin.score[k] > bw[w]) bw[w] = fin.score[k]
        }
        if (candWords.size < touched.n) { candWords = IntArray(touched.n * 2); candLl = DoubleArray(touched.n * 2) }
        for (k in 0 until touched.n) { candWords[k] = touched.a[k]; candLl[k] = bw[touched.a[k]]; bw[touched.a[k]] = Double.NEGATIVE_INFINITY }
        candN = touched.n
    }

    /**
     * The moves from state [k] of layer [i] (bucket depth [d]): apostrophes, omitted letters (same layer), touches aimed at letters, spelling mistakes, swaps
     * and spurious touches (next layers). [isLate]: a state added after the layer's buckets were run (the root of an omitted space): its same-layer successors
     * are queued in [late], and it opens no boundary. With [seg], a word end that may take another word is noted as a boundary candidate of the layer.
     */
    private fun expand(lx: Lexicon, s: StateSet, i: Int, m: Int, k: Int, d: Int, isLate: Boolean, seg: Boolean) {
        val p = params
        val e0 = p.maxEdits
        val beta = p.potentialWeight
        val node = s.node[k]; val e = s.e[k]; val sc = s.score[k]; val g = s.g[k]
        val off = if (g == 0) 0.0 else segLp[g]
        val omitThr = if (g == 0) omitThr0 else omitThrS
        val last = lx.lastLetter[node]
        val cs = lx.childStart[node]; val ce = lx.childStart[node + 1]
        // apostrophes cost nothing: the keyboard has no apostrophe key on the letter layer
        for (c in cs until ce) {
            val sym = lx.childSym[c].toInt()
            val child = lx.childNode[c]
            if (sym == Sym.APOS) {
                val before = s.n
                val idx = s.add(child, e, sc, g)
                if (idx >= before) { if (isLate) late.add(idx) else if (d + 1 <= maxDepth) buckets[d + 1].add(idx) }
                continue
            }
            // omission: an intended letter with no touch
            if (e < e0) {
                val motor = if (sym == last) lOmitDouble else lOmitOther
                val cost = if (chOn) lse(motor, chDelAll(sym, last, i == m)) else if (spOn) lse(motor, if (sym == last) lSpOmD else lSpOm) else motor
                if (sc + cost + off + beta * lx.maxLp[child] >= omitThr) {
                    val before = s.n
                    val idx = s.add(child, e + 1, sc + cost, g)
                    if (idx >= before) { if (isLate) late.add(idx) else if (d + 1 <= maxDepth) buckets[d + 1].add(idx) }
                }
            }
            if (i < m) {
                val v = ll[i * 26 + sym]
                if (v >= best[i] - p.pruneNats) {
                    sets[i + 1].add(child, e, sc + (if (sym == last) lMatchDouble else lMatchOther) + v, g)
                }
                if (spOn && e < e0 && bestKey[i] != sym && i != strayRel) {   // a spelling mistake: the key meant by the touch is another, whatever its distance
                    val cost = if (chOn) chSubAll(i, sym, last)
                        else (if (isVowel[sym] && isVowel[bestKey[i]]) lSpSubV else lSpSubO) + best[i]
                    sets[i + 1].add(child, e + 1, sc + lMatchOther + cost, g)
                }
                // swap: touch i aimed at the second letter, touch i+1 at the first
                if (e < e0 && i + 1 < m && i != strayRel && i + 1 != strayRel && ll[(i + 1) * 26 + sym] >= best[i + 1] - p.pruneNats) {
                    for (c2 in lx.childStart[child] until lx.childStart[child + 1]) {
                        val s2 = lx.childSym[c2].toInt()
                        if (s2 == Sym.APOS || s2 == sym) continue
                        val v2 = ll[i * 26 + s2]
                        if (v2 < best[i] - p.pruneNats) continue
                        sets[i + 2].add(lx.childNode[c2], e + 1, sc + (if (chOn) lse(lSwap, chSwapAll(sym, s2, last)) else if (spOn) lse(lSwap, if ((sym == IDX_I && s2 == IDX_E) || (sym == IDX_E && s2 == IDX_I)) lSpSwapIe else lSpSwap) else lSwap) + 2 * lMatchOther + v2 + ll[(i + 1) * 26 + sym], g)
                    }
                }
            }
        }
        if (i == strayRel) {
            // the tap that registered as Space inside a joined pair of tokens, read as not meant at all: its own prior and its density under the bar
            // (not an edit of the word: the word's edits are its letters' slips); read as a letter it is an ordinary tap of that letter (above)
            if (strayIns > Double.NEGATIVE_INFINITY) sets[i + 1].add(node, e, sc + strayIns, g)
        } else if (i < m && e < e0) {
            val motorIns = lIns + insDensity(i, last)
            val ins = if (chOn) chInsWith(i, last, motorIns) else if (!spOn) motorIns else lse(motorIns, lse(lSpIns + best[i], if (last >= 0) lSpInsD + ll[i * 26 + last] else Double.NEGATIVE_INFINITY))
            sets[i + 1].add(node, e + 1, sc + ins, g)
        }
        // a word ends here and another may follow: a boundary candidate of this layer (a word before it, a tap after it)
        if (seg && !isLate && i >= 1 && i < m) {
            val w = lx.wordOf[node]
            if (w >= 0 && segCount[g] + 2 <= p.maxWords) {
                if (cutN == cutK.size) { cutK = cutK.copyOf(cutN * 2); cutPot = cutPot.copyOf(cutN * 2) }
                cutK[cutN] = k; cutPot[cutN] = sc + off + lx.lp[w]; cutN++
            }
        }
    }

    /** The multi-word readings of the latest search of the lexicon (words, boundary kinds, touch log-likelihood, unigram of the words). */
    /**
     * The run pass: the same segmentation search with wider limits (more gaps, a wider beam, a longer token) and its own price of an omitted space, for a typed string that is not a word.
     * Called by [decode] only when [DecoderParams.runGaps] > 0. Restores every parameter it changes, also when the time budget ([DecoderParams.runBudgetMs]) ends it.
     */
    /** whether [s] (letters a-z only) can be cut into [minWords]..[maxWords] words of the lexicon, each of unigram log probability at least [minLp] (words of at most 14 letters) */
    private fun cuttable(s: String, minWords: Int, maxWords: Int, minLp: Double): Boolean {
        val n = s.length
        if (n < minWords * 2 || s.any { it !in 'a'..'z' }) return false
        // reach[i] bit k: the first i letters can be cut into k words
        val reach = IntArray(n + 1); reach[0] = 1
        for (i in 0 until n) {
            if (reach[i] == 0) continue
            for (j in i + 1..minOf(n, i + 14)) {
                val w = lex.indexOf(s.substring(i, j))
                if (w >= 0 && lex.lp[w] >= minLp) reach[j] = reach[j] or ((reach[i] shl 1) and ((1 shl (maxWords + 1)) - 1))
            }
        }
        for (k in minWords..maxWords) if (reach[n] and (1 shl k) != 0) return true
        return false
    }

    /**
     * The exact cuts of the run pass ([DecoderParams.runExactCuts]): [literal] (letters a-z only) cut into [DecoderParams.runMinGaps] + 1 .. [DecoderParams.runGaps] + 1 words of the lexicon, each of unigram
     * log probability at least [DecoderParams.splitCommonMinLp], the best cut (largest sum of unigram log probabilities) for each number of words. The touch term of a reading is the literal's own ([litLl]: the
     * letters are the typed ones) plus the price of its omitted spaces.
     */
    private fun exactCuts(literal: String, litLl: Double): List<Multi> {
        val p = params
        val n = literal.length
        val minW = p.runMinGaps + 1; val maxW = p.runGaps + 1
        if (n < minW * 1 || literal.any { it !in 'a'..'z' }) return emptyList()
        val neg = Double.NEGATIVE_INFINITY
        val best = Array(n + 1) { DoubleArray(maxW + 1) { neg } }; val back = Array(n + 1) { IntArray(maxW + 1) }
        best[0][0] = 0.0
        for (i in 0 until n) for (w in 0 until maxW) {
            val b = best[i][w]
            if (b == neg) continue
            for (j in i + 1..minOf(n, i + 14)) {
                val wi = lex.indexOf(literal.substring(i, j))
                if (wi < 0 || lex.lp[wi] < p.splitCommonMinLp) continue
                val v = b + lex.lp[wi]
                if (v > best[j][w + 1]) { best[j][w + 1] = v; back[j][w + 1] = j - i }
            }
        }
        val price = ln(p.runPOmit ?: p.pOmitSpace)
        val out = ArrayList<Multi>()
        for (w in minW..maxW) {
            if (best[n][w] == neg) continue
            val words = ArrayList<String>(); var j = n; var k = w
            while (k > 0) { val len = back[j][k]; words += literal.substring(j - len, j); j -= len; k-- }
            words.reverse()
            out += Multi(words, "o".repeat(w - 1), litLl + (w - 1) * price, best[n][w])
        }
        return out
    }

    private fun runPass(xs: DoubleArray, ys: DoubleArray, m: Int): List<Multi> {
        val p = params
        val sMax = p.maxWords; val sBeam = p.segBeam; val sCuts = p.segCutsPerLayer; val sPrune = p.segPrune; val sOmit = p.pOmitSpace; val sTouch = maxTouches
        runPasses++
        try {
            p.maxWords = p.runGaps + 1; p.segBeam = p.runBeam; p.segCutsPerLayer = p.runCuts; p.segPrune = p.runPrune
            p.pOmitSpace = p.runPOmit ?: sOmit
            maxTouches = minOf(p.runMaxTaps, touchCap)
            setMoves()
            deadlineNs = if (p.runBudgetMs > 0.0) System.nanoTime() + (p.runBudgetMs * 1e6).toLong() else 0L
            segOn = true
            search(lex, bestByWord, xs, ys, 0, m, false)
            return multiReadings().filter { it.words.size - 1 >= p.runMinGaps && it.words.size - 1 <= p.runGaps }
        } finally {
            segOn = false; deadlineNs = 0L
            p.maxWords = sMax; p.segBeam = sBeam; p.segCutsPerLayer = sCuts; p.segPrune = sPrune; p.pOmitSpace = sOmit; maxTouches = sTouch
            setMoves()
        }
    }

    private fun multiReadings(): List<Multi> {
        if (multiBest.isEmpty()) return emptyList()
        val out = ArrayList<Multi>(multiBest.size)
        for ((key, v) in multiBest) {
            val w = (key % (lex.size + 1)).toInt(); var g = (key / (lex.size + 1)).toInt()
            val words = ArrayList<String>(); val b = StringBuilder()
            words += lex.words[w]
            var uni = lex.lp[w]
            while (g != 0) {
                words += lex.words[segWord[g]]; uni += lex.lp[segWord[g]]
                b.append(if (segType[g].toInt() == 0) Hypothesis.BOUNDARY_TAP else Hypothesis.BOUNDARY_OMIT)
                g = segParent[g]
            }
            words.reverse()
            out += Multi(words, b.reverse().toString(), v, uni)
        }
        return out
    }

    /** Top candidates of the last search of [lx]: by touch + unigram, plus the best few by touch alone (word index in [lx], touch log-likelihood). */
    private fun shortlist(lx: Lexicon, k1: Int, k2: Int): List<Pair<Int, Double>> {
        if (candN == 0) return emptyList()
        // the first k of a stable sort by key, best first (what sortedByDescending(...).take(k) gave), without sorting every candidate
        val byBoth = DoubleArray(candN) { candLl[it] + lx.lp[candWords[it]] }
        val a = Select.topIndices(byBoth, candN, k1)
        val b = Select.topIndices(candLl, candN, k2)
        val out = ArrayList<Pair<Int, Double>>(a.size + b.size)
        val seen = HashSet<Int>()
        for (i in a) if (seen.add(i)) out += Pair(candWords[i], candLl[i])
        for (i in b) if (seen.add(i)) out += Pair(candWords[i], candLl[i])
        return out
    }

    /**
     * The words the user's own dictionaries know and the phone lexicon does not (see [UserWords]): a second, small trie searched like the main one.
     * Set by the caller between decodes (the live decision swaps it when the keyboard's user dictionaries have changed); null means none.
     */
    @Volatile var userWords: Lexicon? = null
    /**
     * Words the user imported (Import words): when the typed string is one of them ([holdWord] says so) it is the decision, whatever the other readings: an imported word is never
     * corrected away and never split (the other readings are still ranked, so a near miss of it can still offer it).
     * Set once by the factory; null means none.
     */
    @Volatile var holdWord: ((String) -> Boolean)? = null
    private var bestByUser = DoubleArray(0)

    /** Search of touches [from, to) in the main trie and in the user words; (string, touch log-likelihood) of the shortlists of both. */
    private fun candidates(xs: DoubleArray, ys: DoubleArray, from: Int, to: Int, k1: Int, k2: Int, u1: Int, u2: Int, segment: Boolean = false): List<Pair<String, Double>> {
        segOn = segment
        try { search(lex, bestByWord, xs, ys, from, to, true) } finally { segOn = false }
        multi = if (segment) multiReadings() else emptyList()
        val a = acc
        // the key prior of a decode that asked for it reads the same search (only the search of all the touches, never a part of them)
        if (a != null && from == 0) a.total += accumulate(lex, a.mass, xs, ys, to, a.ref, a.kp, false)
        val out = ArrayList<Pair<String, Double>>()
        for ((w, v) in shortlist(lex, k1, k2)) out += Pair(lex.words[w], v)
        val uw = userWords
        if (uw != null && uw.size > 0) {
            if (bestByUser.size < uw.size) bestByUser = DoubleArray(uw.size) { Double.NEGATIVE_INFINITY }
            search(uw, bestByUser, xs, ys, from, to, true)
            if (a != null && from == 0) a.total += accumulate(uw, userMassFor(uw), xs, ys, to, a.ref, a.kp, false)
            for ((w, v) in shortlist(uw, u1, u2)) out += Pair(uw.words[w], v)
        }
        // hyphenated dictionary words typed without their hyphens (section "Hyphens"): the search of all the touches only, never a side of a compound
        val cl = compounds
        if (compoundsOn && cl != null && from == 0) {
            if (bestByComp.size < cl.lex.size) bestByComp = DoubleArray(cl.lex.size) { Double.NEGATIVE_INFINITY }
            search(cl.lex, bestByComp, xs, ys, from, to, true)
            val lo = ln(params.pOmitHyphen)
            for ((w, v) in shortlist(cl.lex, 4, 2)) { val f = cl.formOf(w); out += Pair(f, v + lo * Compounds.hyphens(f)) }
        }
        return out
    }

    /**
     * The hyphenated dictionary words ([CompoundLexicon], section "Hyphens"): a third small trie, searched like the user words when
     * [DecoderParams.pOmitHyphen] > 0. Set by the caller; null means none.
     */
    @Volatile var compounds: CompoundLexicon? = null
    private var bestByComp = DoubleArray(0)
    /** whether the current decode searches [compounds] (not for a side of a typed compound) */
    private var compoundsOn = false

    /** the multi-word readings of the latest [candidates] call with segmentation */
    private var multi: List<Multi> = emptyList()

    private class PriorAcc(val mass: SubtreeMass, val kp: KeyPriorParams, val ref: Double) { var total = 0.0 }
    private var acc: PriorAcc? = null

    /** The language model's score, raised to the stored frequency of a user word (a word of the phone lexicon keeps the model's own score). */
    private fun lmScore(context: List<String>, texts: List<String>): DoubleArray {
        val s = lm.score(context, texts)
        // the background's own scores (before the personal weight and the user words), for Hypothesis.lmBase
        val b = (lm as? dev.vibeboard.engine.personal.PersonalLm)?.lastBase?.takeIf { it.size == texts.size }?.copyOf() ?: s.copyOf()
        val u = BooleanArray(texts.size)
        val uw = userWords
        if (uw != null) for (i in texts.indices) { val j = uw.indexOf(texts[i]); if (j >= 0) { u[i] = true; if (uw.lp[j] > s[i]) s[i] = uw.lp[j] } }
        // a hyphenated dictionary word: the background knows no such token; its probability is the dictionary's frequency (like a user word's)
        val cl = compounds
        if (cl != null) for (i in texts.indices) if ('-' in texts[i]) { val lp = cl.lpOf(texts[i]) ?: continue; s[i] = lp; b[i] = lp }
        lastBase = b; lastUser = u
        return s
    }
    /** what the latest [lmScore] call gave without anything learned from the user, and which of its texts are user words (single-threaded like the decoder) */
    private var lastBase = DoubleArray(0)
    private var lastUser = BooleanArray(0)

    /** Key under each touch, restricted to letters and digits (what a plain keyboard would type). */
    fun literalOf(xs: DoubleArray, ys: DoubleArray): String {
        val sb = StringBuilder()
        for (t in xs.indices) sb.append(touch.geometry.printedAlnum(xs[t], ys[t]).code.toChar())
        return sb.toString()
    }

    private fun literalTouchLl(xs: DoubleArray, ys: DoubleArray): Double {
        val m = params.moves
        var s = 0.0
        for (t in xs.indices) {
            val key = touch.geometry.printedAlnum(xs[t], ys[t])
            val prev = if (t > 0) touch.geometry.printedAlnum(xs[t - 1], ys[t - 1]).code else -1
            s += touch.logDensity(key.code, xs[t], ys[t]) + (if (key.code == prev) lMatchDouble else lMatchOther)
        }
        return s
    }

    /** The literal's touch term when the literal is a given string (the keys the keyboard assigned to the touches), one letter or digit per touch; null if a character is not a key of the geometry. */
    private fun literalTouchLlOf(text: String, xs: DoubleArray, ys: DoubleArray): Double? {
        var s = 0.0
        for (t in xs.indices) {
            val code = text[t].code
            if (touch.indexOf(code) < 0) return null
            s += touch.logDensity(code, xs[t], ys[t]) + (if (t > 0 && text[t - 1] == text[t]) lMatchDouble else lMatchOther)
        }
        return s
    }

    private fun normAp(s: String) = s.replace("'", "")

    private val priorNext = DoubleArray(KeyPrior.CODES.size)
    private var userMass: UnigramMass? = null
    private var userMassOf: Lexicon? = null

    /**
     * P(next key | the taps [xs], [ys] of the word so far, [context]): the beam search over the taps (the same search [decode] runs) leaves the
     * prefix hypotheses (trie node, P(taps | prefix)); each spreads its weight over the letters that can follow it, by the language model's mass of
     * the words below each child ([mass]), and over the end of the word by the mass of the word that ends there. The user words take part with their
     * stored frequencies. A word outside the lexicon is one more hypothesis: P(unknown word with this prefix | context) times the taps' likelihood
     * under the keys that were typed ([literalText], else the printed keys); it spreads its weight flat ([KeyPriorParams]), and its share is at least
     * [KeyPriorParams.unknownFloor]. An earlier slip in the word does not distort the result: the slipped tap's hypotheses keep their weight.
     */
    fun keyPrior(xs: DoubleArray, ys: DoubleArray, context: List<String>, mass: SubtreeMass, kp: KeyPriorParams = KeyPriorParams(), literalText: String? = null): KeyPrior {
        setMoves()
        val m = xs.size
        if (m > maxTouches) return KeyPrior.flat(kp, m)
        val logUnk = priorStart(xs, ys, context, mass, literalText)
        var lexTotal = accumulate(lex, mass, xs, ys, m, logUnk, kp, true)
        val uw = userWords
        if (uw != null && uw.size > 0) {
            if (bestByUser.size < uw.size) bestByUser = DoubleArray(uw.size) { Double.NEGATIVE_INFINITY }
            lexTotal += accumulate(uw, userMassFor(uw), xs, ys, m, logUnk, kp, true)
        }
        return priorEnd(lexTotal, kp, m)
    }

    /**
     * The key prior of every tap of a word as that tap was about to be made: element i is what [keyPrior] gives for the first i taps (element 0: the word
     * start), with [literalText] the keys the keyboard assigned to all the taps. One search over all the taps gives them all: layer i of the beam after
     * the whole search is exactly the layer a search of the first i taps ends with (a layer is filled only from earlier layers and from the touches before
     * it), so the cost is about that of one [keyPrior] of the whole word instead of one per tap. For a shadow evaluation after the word is done.
     */
    fun keyPriorsOfPrefixes(xs: DoubleArray, ys: DoubleArray, context: List<String>, mass: SubtreeMass, kp: KeyPriorParams = KeyPriorParams(), literalText: String? = null): Array<KeyPrior> {
        val m = xs.size
        val lit = literalText?.takeIf { it.length == m }
        if (m == 0) return emptyArray()
        if (m > maxTouches) return Array(m) { i -> keyPrior(xs.copyOf(i), ys.copyOf(i), context, mass, kp, lit?.substring(0, i)) }
        setMoves()
        mass.prepare(context)
        val refs = DoubleArray(m) { i -> unknownRef(xs.copyOf(i), ys.copyOf(i), mass, lit?.substring(0, i)) }
        val next = Array(m) { DoubleArray(KeyPrior.CODES.size) }
        val totals = DoubleArray(m)
        search(lex, bestByWord, xs, ys, 0, m)
        for (i in 0 until m) totals[i] += accumulateLayer(lex, mass, i, refs[i], kp, next[i])
        val uw = userWords
        if (uw != null && uw.size > 0) {
            if (bestByUser.size < uw.size) bestByUser = DoubleArray(uw.size) { Double.NEGATIVE_INFINITY }
            search(uw, bestByUser, xs, ys, 0, m)
            val um = userMassFor(uw)
            for (i in 0 until m) totals[i] += accumulateLayer(uw, um, i, refs[i], kp, next[i])
        }
        return Array(m) { i -> priorEndOf(next[i], totals[i], kp, i) }
    }

    /**
     * The words the taps [xs], [ys] of a word in progress may be heading for, best first (docs/engine-decoder.md, section "Completions"): the intended word given the
     * taps so far is P(word | [context]) times the probability of the taps given the first letters of the word, summed over the prefix hypotheses the same beam search
     * as [keyPrior] leaves (so a slip, an omitted or an extra tap in the prefix costs what it costs there and does not hide the word). Only words with at least
     * [CompletionParams.minExtra] more letters than there are taps. P(word | context) is the language model's [mass] (the n-gram with the personal weight) times
     * [CompletionParams.lmWeight] in log, and, when the model's next-word table is there ([table]), reweighted by the model's view of the word: the n-gram's probability
     * times (1 - a) + a R, where R sums, over the prefixes of the word that are model tokens, the token's probability over the n-gram's mass of the words below
     * that prefix (a = [CompletionParams.modelWeight]); no model call is made. The user's own words ([userWords]) take part with their stored frequencies.
     * Candidates are taken best first from the subtrees below the prefix hypotheses (touch score plus the n-gram's mass), [CompletionParams.pool] of them, and
     * scored exactly. Cost: one beam search over the taps (the key prior's), plus about [CompletionParams.pool] pops of the trie.
     */
    fun completions(xs: DoubleArray, ys: DoubleArray, context: List<String>, mass: SubtreeMass, table: ModelLetterTable? = null, p: CompletionParams = CompletionParams()): List<Completion> {
        val m = xs.size
        if (m == 0 || m > maxTouches) return emptyList()
        setMoves()
        segOn = false
        mass.prepare(context)
        val found = HashMap<String, Completion>()
        search(lex, bestByWord, xs, ys, 0, m)
        completeFrom(lex, mass, m, table, p, false, found)
        val uw = userWords
        if (uw != null && uw.size > 0) {
            if (bestByUser.size < uw.size) bestByUser = DoubleArray(uw.size) { Double.NEGATIVE_INFINITY }
            search(uw, bestByUser, xs, ys, 0, m)
            completeFrom(uw, userMassFor(uw), m, table, p, true, found)
        }
        return found.values.sortedByDescending { it.score }.take(p.results)
    }

    private class CItem(val bound: Double, val node: Int, val touch: Double)
    private val eqScratch = DoubleArray(64)

    /** [completions] over one lexicon: the last layer of the search that has just run over [lx] */
    private fun completeFrom(lx: Lexicon, mass: SubtreeMass, m: Int, table: ModelLetterTable?, p: CompletionParams, user: Boolean, into: HashMap<String, Completion>) {
        val s = sets[m]
        val states = HashMap<Int, Double>()   // prefix node -> touch log-likelihood (states that differ in their edits only are summed)
        for (k in 0 until s.n) if (s.g[k] == 0) states.merge(s.node[k], s.score[k]) { a, b -> lse(a, b) }
        if (states.isEmpty()) return
        var best = Double.NEGATIVE_INFINITY
        for ((node, sc) in states) { val mm = mass.mass(node); if (mm > 0) best = max(best, sc + ln(mm)) }
        if (best == Double.NEGATIVE_INFINITY) return
        val queue = java.util.PriorityQueue<CItem>(32) { a, b -> b.bound.compareTo(a.bound) }
        val seen = HashSet<Int>()
        for ((node, sc) in states) { val mm = mass.mass(node); if (mm > 0 && sc + ln(mm) >= best - p.dropNats) { queue.add(CItem(sc + ln(mm), node, sc)); seen.add(node) } }
        val pool = ArrayList<Int>()
        var pops = 0
        while (queue.isNotEmpty() && pool.size < p.pool && pops < p.maxPops) {
            val it = queue.poll(); pops++
            val node = it.node
            if (lx.wordOf[node] >= 0 && mass.word(node) > 0) pool.add(node)
            for (c in lx.childStart[node] until lx.childStart[node + 1]) {
                val child = lx.childNode[c]
                if (!seen.add(child)) continue
                val mm = mass.mass(child)
                if (mm > 0) queue.add(CItem(it.touch + ln(mm), child, it.touch))
            }
        }
        for (v in pool) {
            val word = lx.wordAt(v)
            if (word.count { it != '\'' } < m + p.minExtra) continue
            var touch = Double.NEGATIVE_INFINITY
            var a = v
            while (a >= 0) { states[a]?.let { touch = lse(touch, it) }; a = lx.parent[a] }
            if (touch == Double.NEGATIVE_INFINITY) continue
            var lm = ln(mass.word(v))
            if (table != null && p.modelWeight > 0 && word.length < eqScratch.size) {
                table.eqAlong(word, eqScratch)
                var r = 0.0
                var node = 0
                for (i in word.indices) {
                    val sym = Sym.of(word[i]); node = if (sym < 0) -1 else lx.child(node, sym)
                    if (node < 0) break
                    val e = eqScratch[i + 1]
                    if (e > 0) { val mm = mass.mass(node); if (mm > 0) r += e / mm }
                }
                lm += ln(max(1e-6, 1 - p.modelWeight + p.modelWeight * r))
            }
            val score = touch + p.lmWeight * lm
            val old = into[word]
            if (old == null || score > old.score) into[word] = Completion(word, score, touch, lm, user)
        }
    }

    /** Asks [decode] for the key prior of the next tap as well, read from the search it runs anyway (see [keyPrior]); [result] is set by the decode. */
    class PriorRequest(val mass: SubtreeMass, val kp: KeyPriorParams = KeyPriorParams()) { var result: KeyPrior? = null }

    /** the reference for exp(): the unknown hypothesis' log weight (always finite); clears the accumulator */
    private fun priorStart(xs: DoubleArray, ys: DoubleArray, context: List<String>, mass: SubtreeMass, literalText: String?): Double {
        mass.prepare(context)
        java.util.Arrays.fill(priorNext, 0.0)
        return unknownRef(xs, ys, mass, literalText)
    }

    /** the unknown hypothesis' log weight for the touches [xs], [ys] ([mass] prepared for the context) */
    private fun unknownRef(xs: DoubleArray, ys: DoubleArray, mass: SubtreeMass, literalText: String?): Double {
        val m = xs.size
        val given = literalText?.takeIf { it.length == m && it.all { c -> c in 'a'..'z' || c in '0'..'9' } }
        val litLl = if (m == 0) 0.0 else (given?.let { literalTouchLlOf(it, xs, ys) } ?: literalTouchLl(xs, ys))
        val literal = if (m == 0) "" else given ?: literalOf(xs, ys)
        return mass.unknownPrefixLog(literal) + litLl
    }

    private fun priorEnd(lexTotal: Double, kp: KeyPriorParams, m: Int): KeyPrior = priorEndOf(priorNext, lexTotal, kp, m)

    private fun priorEndOf(next: DoubleArray, lexTotal: Double, kp: KeyPriorParams, m: Int): KeyPrior {
        val share = if (lexTotal > 0) 1.0 / (1.0 + lexTotal) else 1.0   // the unknown hypothesis has weight exp(0) = 1 on this scale
        return KeyPrior.mix(next, lexTotal, max(share, kp.unknownFloor), kp, m)
    }

    private fun userMassFor(uw: Lexicon): UnigramMass = if (userMassOf === uw) userMass!! else UnigramMass(uw, null).also { userMass = it; userMassOf = uw }

    /** adds the next-letter and end-of-word weights of the prefix hypotheses of [lx] to [priorNext] (scale: exp(score - [ref])); returns their total. [doSearch] false: the search of [lx] over the m touches has just run. */
    private fun accumulate(lx: Lexicon, mass: SubtreeMass, xs: DoubleArray, ys: DoubleArray, m: Int, ref: Double, kp: KeyPriorParams, doSearch: Boolean): Double {
        if (m > maxTouches) return 0.0
        if (m > 0 && doSearch) search(lx, if (lx === lex) bestByWord else bestByUser, xs, ys, 0, m)
        return accumulateLayer(lx, mass, m, ref, kp, priorNext)
    }

    /** [accumulate] of layer [i] of the search that has just run over [lx] (layer 0: the root alone, the word start), into [into] */
    private fun accumulateLayer(lx: Lexicon, mass: SubtreeMass, i: Int, ref: Double, kp: KeyPriorParams, into: DoubleArray): Double {
        val nodes: IntArray; val scores: DoubleArray; val n: Int
        if (i == 0) { nodes = intArrayOf(0); scores = doubleArrayOf(0.0); n = 1 }
        else { val s = sets[i]; n = s.n; nodes = s.node; scores = s.score }
        // only one-word states: the key prior is that of the word being typed (multi-word states of a decode are not part of it)
        val gs = if (i == 0) null else sets[i].g
        var best = Double.NEGATIVE_INFINITY
        val w = DoubleArray(n)
        for (k in 0 until n) {
            if (gs != null && gs[k] != 0) { w[k] = Double.NEGATIVE_INFINITY; continue }
            val mm = mass.mass(nodes[k]); w[k] = if (mm > 0) scores[k] + ln(mm) else Double.NEGATIVE_INFINITY; if (w[k] > best) best = w[k]
        }
        if (best == Double.NEGATIVE_INFINITY) return 0.0
        val floor = best - kp.dropNats
        var total = 0.0
        val end = KeyPrior.indexOf(KeyPrior.SPACE)
        for (k in 0 until n) {
            if (w[k] < floor) continue
            val node = nodes[k]
            val f = exp(scores[k] - ref)
            if (f == 0.0) continue
            val we = mass.word(node)
            if (we > 0) { into[end] += f * we; total += f * we }
            for (c in lx.childStart[node] until lx.childStart[node + 1]) {
                val sym = lx.childSym[c].toInt(); val child = lx.childNode[c]
                if (sym == Sym.APOS) {   // the apostrophe has no key: the letter after it is the next tap
                    for (c2 in lx.childStart[child] until lx.childStart[child + 1]) {
                        val s2 = lx.childSym[c2].toInt(); if (s2 == Sym.APOS) continue
                        val v = f * mass.mass(lx.childNode[c2]); into[s2] += v; total += v
                    }
                    val wa = mass.word(child); if (wa > 0) { into[end] += f * wa; total += f * wa }
                    continue
                }
                val v = f * mass.mass(child); into[sym] += v; total += v
            }
        }
        return total
    }

    /**
     * Decodes one token. [xs], [ys]: touch points in keyboard px, in order. [literalText]: the string the keyboard actually typed for these touches
     * (lower case, one letter or digit per touch: the key each touch was assigned to, which can differ from the printed key under it where the keyboard shifts
     * its hit regions); the literal hypothesis, the one a replacement has to beat, is then that string. Without it (the simulator) the literal is the printed key under each touch.
     * [extra]: a candidate the caller adds with a prior (a learned correction of the typed string): its language-model score gets extra.second nats on top.
     * It is added if the search did not find it and it is the literal with apostrophes or has one letter per touch; otherwise it changes nothing.
     */
    fun decode(xs: DoubleArray, ys: DoubleArray, context: List<String>, literalLp: Double? = null, literalText: String? = null, prior: PriorRequest? = null,
               extra: Pair<String, Double>? = null,
               /** a side of a typed compound ([decodeCompound]): one word only, no segmentation and no hyphenated candidates */
               oneWord: Boolean = false,
               /** the fragment term of [DecoderParams.pStraySpace] (off by default: in the simulation it moved more ordinary words than it saved split ones, section "Stray spaces") */
               fragment: Boolean = false,
               /** qualifying Backspace taps inside this word, oldest first ([BkspTap], [DecoderParams.pBkspLetter]); only the last [BkspTap.MAX] are read */
               bksp: List<BkspTap> = emptyList()): DecodeResult {
        setMoves()
        prior?.result = null
        val m = xs.size
        val p = params
        val given = literalText?.takeIf { it.length == m && it.all { c -> c in 'a'..'z' || c in '0'..'9' } }
        val litGiven = if (given != null) literalTouchLlOf(given, xs, ys) else null
        val literal = if (litGiven != null) given!! else literalOf(xs, ys)
        if (m == 0) return DecodeResult("", emptyList(), "")
        gateSpelling(literal, literalLp)
        val litLl = litGiven ?: literalTouchLl(xs, ys)
        // candidate strings and their touch log-likelihoods
        val texts = ArrayList<String>(); val tl = ArrayList<Double>(); val nw = ArrayList<Int>()
        val pa = if (prior != null && m <= maxTouches) PriorAcc(prior.mass, prior.kp, priorStart(xs, ys, context, prior.mass, literalText)) else null
        acc = pa
        val segment = p.allowHiddenSpace && !p.legacyHiddenSpace && p.maxWords > 1 && !oneWord
        var multiR: List<Multi> = emptyList()
        compoundsOn = !oneWord && p.pOmitHyphen > 0.0 && compounds != null
        try {
            for ((t, v) in candidates(xs, ys, 0, m, p.topK, p.touchTopK, p.topK, p.touchTopK, segment)) { texts += t; tl += v; nw += 1 }
            multiR = multi; multi = emptyList()
        } finally { acc = null; compoundsOn = false }
        if (prior != null) prior.result = if (pa != null) priorEnd(pa.total, prior.kp, m) else KeyPrior.flat(prior.kp, m)
        // the run pass: a typed string that is not a word, long enough to hold three or more words, read by a wider search (readings of many words are scored below)
        var runR: List<Multi> = emptyList()
        val runOnly = HashSet<String>()   // the readings only the run pass found
        if (p.runGaps > 0 && segment && m >= p.runMinTaps && m <= p.runMaxTaps && literalLp == null && lex.indexOf(literal) < 0 && spaceIdx >= 0 && (!p.runExact || cuttable(literal, p.runMinGaps + 1, p.runGaps + 1, p.splitCommonMinLp)) && (!p.runNeedsMulti || multiR.isNotEmpty())) {
            runR = runPass(xs, ys, m)
            if (p.runExactCuts) runR = runR + exactCuts(literal, litLl)
        }
        val li = texts.indexOf(literal)
        if (li >= 0) { tl[li] = max(tl[li], litLl) } else { texts += literal; tl += litLl; nw += 1 }
        val literalIdx = texts.indexOf(literal)
        // a learned correction of the typed string: one more candidate, with its prior (see [extra])
        var extraIdx = -1
        if (extra != null) {
            val e = extra.first.lowercase()
            extraIdx = texts.indexOf(e)
            if (extraIdx < 0) {
                val ll = if (normAp(e) == literal) litLl else if (e.length == m) literalTouchLlOf(e, xs, ys) else null
                if (ll != null) { texts += e; tl += ll; nw += 1; extraIdx = texts.size - 1 }
            }
        }
        // a space hidden inside the token: touch j was aimed at the space bar
        val pairs = ArrayList<Triple<String, String, Double>>()
        if (p.legacyHiddenSpace && p.allowHiddenSpace && m >= 3 && spaceIdx >= 0 && m <= maxTouches) {
            val gate = ArrayList<Int>()
            for (j in 1 until m - 1) {
                val xp = xs[j] / pitch; val yp = ys[j] / pitch
                var bl = Double.NEGATIVE_INFINITY
                for (k in 0 until 26) bl = max(bl, touch.logDensityIdx(letterIdx[k], xp, yp))
                if (touch.logDensityIdx(spaceIdx, xp, yp) >= bl - p.spaceGateNats) gate += j
            }
            for (j in gate) {
                val sp = touch.logDensity(32, xs[j], ys[j]) + p.hiddenSpacePrior
                val a = candidates(xs, ys, 0, j, 4, 2, 4, 2)
                val b = candidates(xs, ys, j + 1, m, 4, 2, 4, 2)
                for ((wa, la) in a) for ((wb, lb) in b) pairs += Triple(wa, wb, la + lb + sp)
            }
        }
        // language model scores
        val lmOne = lmScore(context, texts)
        val baseOne = lastBase; val userOne = lastUser
        val shortUnknown = p.shortUnknownBonus != 0.0 && literal.length <= p.shortUnknownMaxLen && lex.indexOf(literal) < 0
        // a one-letter chat abbreviation typed as such ("u" for you): its own bonus on top (see [DecoderParams.chatLetterBonus])
        val chatLetter = p.chatLetterBonus != 0.0 && literal.length == 1 && literal in PhoneLexicon.CHAT_LETTERS && lex.indexOf(literal) < 0
        val bonus = (if (shortUnknown) p.shortUnknownBonus else 0.0) + (if (chatLetter) p.chatLetterBonus else 0.0)
        // the caller knows the typed string as a word (a user dictionary): its probability is at least the stored one
        if (literalLp != null && literalLp > lmOne[literalIdx]) lmOne[literalIdx] = literalLp
        else if (shortUnknown || chatLetter) lmOne[literalIdx] += bonus
        // without the user's words the typed string would have had the short-unknown bonus
        if (shortUnknown || chatLetter) baseOne[literalIdx] += bonus
        // an unknown string that begins words may be the first part of a word cut by a stray Space ([DecoderParams.pStraySpace]): that hypothesis keeps
        // the typed string (the join at the next boundary repairs it), so its probability is added to the typed string's own
        if (fragment && p.pStraySpace > 0.0 && literalLp == null && literal.length >= 2 && lex.indexOf(literal) < 0) {
            val f = fragmentLp(literal)
            if (f > Double.NEGATIVE_INFINITY) { lmOne[literalIdx] = lse(lmOne[literalIdx], f); baseOne[literalIdx] = lse(baseOne[literalIdx], f) }
        }
        if (literalLp != null) userOne[literalIdx] = true
        if (extraIdx >= 0 && extraIdx != literalIdx) { lmOne[extraIdx] += extra!!.second; baseOne[extraIdx] += extra.second }
        val hyps = ArrayList<Hypothesis>()
        for (i in texts.indices) hyps += Hypothesis(texts[i], tl[i], lmOne[i], lmOne[i] + p.alpha * tl[i], i == literalIdx, nw[i], baseOne[i], userOne[i])
        if (pairs.isNotEmpty()) {
            val top = pairs.sortedByDescending { it.third }.take(12)
            val lmA = lmScore(context, top.map { it.first })
            val baseA = lastBase
            for ((i, t) in top.withIndex()) {
                val lmB = lmScore(context + t.first, listOf(t.second))[0]
                val lmp = lmA[i] + lmB
                hyps += Hypothesis(t.first + " " + t.second, t.third, lmp, lmp + p.alpha * t.third, false, 2, baseA[i] + lastBase[0], false, "${Hypothesis.BOUNDARY_TAP}")
            }
        }
        // multi-word readings: the language model over the word sequence (the n-gram chain, each word after the real previous words and the words before it in the token)
        if (multiR.isNotEmpty() || runR.isNotEmpty()) {
            // only readings that can compete: by touch + unigram within [DecoderParams.segPrune] nats of the best one-word lexicon candidate (the n-gram rarely moves a word sequence that far)
            var bestOne = Double.NEGATIVE_INFINITY
            for (i in texts.indices) { val j = lex.indexOf(texts[i]); if (j >= 0) bestOne = max(bestOne, p.alpha * tl[i] + lex.lp[j]) }
            var top = multiR.filter { bestOne == Double.NEGATIVE_INFINITY || p.alpha * it.ll + it.uni >= bestOne - p.segPrune }.sortedByDescending { p.alpha * it.ll + it.uni }.take(p.segTopK)
            if (runR.isNotEmpty()) {   // the run pass's readings: a reading both passes found counts once, with the better of its two touch scores
                val byWords = HashMap<List<String>, Multi>()
                for (r in top) byWords[r.words] = r
                for (r in runR.sortedByDescending { p.alpha * it.ll + it.uni }.take(p.runTopK)) {
                    val o = byWords[r.words]
                    if (o == null) runOnly += r.words.joinToString(" ")
                    if (o == null || r.ll > o.ll) byWords[r.words] = r
                }
                top = byWords.values.sortedByDescending { p.alpha * it.ll + it.uni }
            }
            for (r in top) {
                var lmS = 0.0; var lmB = 0.0
                val ctx = ArrayList<String>(context.size + r.words.size); ctx.addAll(context)
                for (w in r.words) { lmS += lmScore(ctx, listOf(w))[0]; lmB += lastBase[0]; ctx += w }
                hyps += Hypothesis(r.words.joinToString(" "), r.ll, lmS, lmS + p.alpha * r.ll, false, r.words.size, lmB, false, r.bounds)
            }
        }
        hyps.sortByDescending { it.score }
        val unknown = literalLp == null && lex.indexOf(literal) < 0
        // decision: one rule for every reading, one word or several
        if (p.splitCommonMargin != null && unknown) {
            val known = p.splitBlock?.invoke(literal) == true   // the second vocabulary knows the typed string as one word
            for (h in hyps) {
                if (h.words < 2 || h.isLiteral || normAp(h.text.replace(" ", "")) != literal) continue
                val ws = h.text.split(' ')
                fun allAtLeast(lp: Double) = ws.all { w -> val j = lex.indexOf(w); j >= 0 && lex.lp[j] >= lp }
                if (known && !allAtLeast(p.splitBlockExemptLp)) h.blocked = true else h.commonSplit = allAtLeast(p.splitCommonMinLp)
            }
        }
        // a reading only the run pass found stays in the ranking only when it would win the decision (it is then the decoder's own choice, as a two-word split is); a loser would take a place among
        // the few readings the model is asked about, away from the one-word corrections the model would have chosen
        if (runOnly.isNotEmpty() && !p.runKeepLosers) {
            val lit0 = hyps.first { it.isLiteral }
            hyps.removeAll { h ->
                h.text in runOnly && (h.blocked || h.score - lit0.score <= (if (h.commonSplit) p.splitCommonMargin!! else if (p.splitMargin != null) p.splitMargin!! else if (unknown) (p.unknownMargin ?: p.margin) else p.margin) + p.shortMarginFor(literal))
            }
        }
        val held = holdWord?.let { try { it(literal) } catch (_: Throwable) { false } } == true
        fun decideOut(hs: List<Hypothesis>): String {
            val lit = hs.first { it.isLiteral }
            if (held) return literal   // an imported word is the user's own: not replaced by a correction, not split
            val bestOther = hs.firstOrNull { !it.isLiteral && it.text != literal } ?: return literal
            if (bestOther.blocked) return literal
            val onlyApostrophes = normAp(bestOther.text) == normAp(literal)
            val need = (if (onlyApostrophes) p.apostropheMargin else if (bestOther.commonSplit) p.splitCommonMargin!! else if (bestOther.words > 1 && p.splitMargin != null) p.splitMargin!!
                else if (unknown) (p.unknownMargin ?: p.margin) else p.margin) + (if (onlyApostrophes) 0.0 else p.shortMarginFor(literal))
            return if (bestOther.score - lit.score > need) bestOther.text else literal
        }
        val out = decideOut(hyps)
        // a Backspace tap inside the word read as a missed letter: its readings join the ranking (live) or only say what they would have done (shadow)
        if (bksp.isNotEmpty() && p.pBkspLetter > 0.0 && touch.covers(BkspTap.CODE)) {
            val bh = bkspReadings(bksp, xs, ys, m, context, literal)
            val merged = ArrayList<Hypothesis>(hyps.size + bh.second.size)
            val byText = HashMap<String, Int>()
            for (h in hyps) { byText[h.text] = merged.size; merged += h }
            for (h in bh.second) {
                val j = byText[h.text]
                if (j == null) { byText[h.text] = merged.size; merged += h } else if (!merged[j].isLiteral && h.score > merged[j].score) merged[j] = h
            }
            merged.sortByDescending { it.score }
            val would = decideOut(merged)
            val bestB = bh.second.maxByOrNull { it.score }
            val litScore = hyps.first { it.isLiteral }.score
            val info = BkspInfo(bh.first.first, bh.first.second, bestB, if (bestB == null) Double.NEGATIVE_INFINITY else bestB.score - litScore, would,
                would != literal && merged.first { it.text == would }.bksp)
            return if (p.bkspLive) DecodeResult(literal, merged, would, pairs.isNotEmpty() || multiR.isNotEmpty() || runR.isNotEmpty(), unknown, info)
                else DecodeResult(literal, hyps, out, pairs.isNotEmpty() || multiR.isNotEmpty() || runR.isNotEmpty(), unknown, info)
        }
        return DecodeResult(literal, hyps, out, pairs.isNotEmpty() || multiR.isNotEmpty() || runR.isNotEmpty(), unknown)
    }

    /**
     * Rule version 42 ([DecoderParams.spellingOnRealWords]): called right after [setMoves] of a decode of the typed string [literal]; when that is a lexicon word of at least
     * [DecoderParams.realWordMinLp] the spelling models are switched off for the searches that follow (the next [setMoves] switches them on again). A word of the user's
     * own ([literalLp]) is not gated: its probability and the margin protect it, and a typo the user keeps typing must stay correctable.
     */
    private fun gateSpelling(literal: String, literalLp: Double?) {
        if (params.spellingOnRealWords || !spOn) return
        val j = lex.indexOf(literal)
        if (j >= 0 && lex.lp[j] >= params.realWordMinLp) { spOn = false; chOn = false }   // a user's own word ([literalLp]) is protected by its probability and the margin, as before
    }

    /** whether a tap at ([x], [y]) px lies within [DecoderParams.bkspReach] letter pitches of some letter key's cell */
    fun bkspInReach(x: Double, y: Double): Boolean {
        val r = params.bkspReach * pitch
        for (k in 0 until 26) {
            val key = touch.geometry.byCode['a'.code + k] ?: continue
            val dx = max(0.0, abs(x - key.cx) - key.w / 2); val dy = max(0.0, abs(y - key.cy) - key.h / 2)
            if (dx * dx + dy * dy <= r * r) return true
        }
        return false
    }

    /**
     * The readings of [decode] in which one of the last [BkspTap.MAX] qualifying Backspace taps was a letter: for each, the taps of the word with the deleted
     * letter's tap put back at [BkspTap.pos] and the Backspace tap after it, searched as one word in which the Backspace tap is a tap of a letter (no
     * insertion, no spelling edit on it: a missed letter, priced by the touch model alone). The touch term is relative to the typed reading's: minus the
     * deleted tap's density under the key it typed and the Backspace tap's under Backspace, plus ln p - ln(1 - p) of [DecoderParams.pBkspLetter] over alpha,
     * so that the score compares with the typed reading's on the same taps. Returns ((given, searched), readings); the typed string itself is never one.
     */
    private fun bkspReadings(bksp: List<BkspTap>, xs: DoubleArray, ys: DoubleArray, m: Int, context: List<String>, literal: String): Pair<Pair<Int, Int>, List<Hypothesis>> {
        val p = params
        val use = bksp.takeLast(BkspTap.MAX)
        var searched = 0
        val texts = ArrayList<String>(); val tl = ArrayList<Double>()
        val prior = (ln(p.pBkspLetter) - ln(1 - p.pBkspLetter)) / p.alpha
        for (b in use) {
            if (b.pos < 1 || b.pos > m || m + 2 > maxTouches || !touch.covers(b.dCode) || !bkspInReach(b.bx, b.by)) continue
            searched++
            val n = m + 2
            val x2 = DoubleArray(n); val y2 = DoubleArray(n)
            System.arraycopy(xs, 0, x2, 0, b.pos); System.arraycopy(ys, 0, y2, 0, b.pos)
            x2[b.pos] = b.dx; y2[b.pos] = b.dy; x2[b.pos + 1] = b.bx; y2[b.pos + 1] = b.by
            System.arraycopy(xs, b.pos, x2, b.pos + 2, m - b.pos); System.arraycopy(ys, b.pos, y2, b.pos + 2, m - b.pos)
            val typedTerm = touch.logDensity(b.dCode, b.dx, b.dy) + touch.logDensity(BkspTap.CODE, b.bx, b.by)
            setMoves()
            gateSpelling(literal, null)
            strayRel = b.pos + 1; strayIns = Double.NEGATIVE_INFINITY
            try {
                for ((t, v) in candidates(x2, y2, 0, n, p.topK, p.touchTopK, p.topK, p.touchTopK, false)) {
                    if (normAp(t) == normAp(literal)) continue
                    val rel = v - typedTerm + prior
                    val i = texts.indexOf(t); if (i < 0) { texts += t; tl += rel } else tl[i] = max(tl[i], rel)
                }
            } finally { strayRel = -1 }
        }
        if (texts.isEmpty()) return Pair(Pair(use.size, searched), emptyList())
        val lmB = lmScore(context, texts)
        val base = lastBase; val user = lastUser
        val out = ArrayList<Hypothesis>(texts.size)
        for (i in texts.indices) out += Hypothesis(texts[i], tl[i], lmB[i], lmB[i] + p.alpha * tl[i], false, 1, base[i], user[i], bksp = true)
        return Pair(Pair(use.size, searched), out)
    }

    /** ln P(a word that begins with [prefix] | a stray Space cut it after the prefix): [DecoderParams.pStraySpace] times the best unigram below the prefix's trie node (-inf: no word begins so) */
    fun fragmentLp(prefix: String): Double {
        var n = 0
        for (c in prefix) { val s = Sym.of(c); if (s < 0) return Double.NEGATIVE_INFINITY; n = lex.child(n, s); if (n < 0) return Double.NEGATIVE_INFINITY }
        val best = lex.maxLp[n]
        return if (best == Double.NEGATIVE_INFINITY || params.pStraySpace <= 0.0) Double.NEGATIVE_INFINITY else ln(params.pStraySpace) + best
    }


    /**
     * The edits of the best alignment of the taps [xs], [ys] to the one word [word] (apostrophes ignored), with the moves and prices of the search: which letters
     * were omitted, extra, swapped or typed for another letter, and whether the spelling channel or the thumbs explain each better (counters, decision inspector).
     * Null when the word cannot be aligned within the edit limit. A small dynamic program over one word; not on the typing path's search.
     */
    fun editsOf(xs: DoubleArray, ys: DoubleArray, word: String): List<SpellEdit>? {
        setMoves()
        val w = word.lowercase().filter { it != '\'' }.map { Sym.of(it) }
        val m = xs.size; val n = w.size; val E = params.maxEdits
        if (m == 0 || m > maxTouches || n == 0 || n > maxDepth || w.any { it < 0 }) return null
        chM = m
        for (t in 0 until m) {
            val xp = xs[t] / pitch; val yp = ys[t] / pitch
            var b = Double.NEGATIVE_INFINITY; var s = Double.NEGATIVE_INFINITY; var bk = 0
            for (k in 0 until 26) { val v = touch.logDensityIdx(letterIdx[k], xp, yp); ll[t * 26 + k] = v; adjMemo[t * 26 + k] = Double.NaN; if (v > b) { b = v; bk = k }; s = lse(s, v) }
            best[t] = b; avg[t] = s - ln(26.0); bestKey[t] = bk
            java.util.Arrays.fill(subMemo, t * 26, t * 26 + 26, Double.NaN); java.util.Arrays.fill(insMemo, t * 27, t * 27 + 27, Double.NaN)
        }
        val NEG = Double.NEGATIVE_INFINITY
        fun ix(j: Int, i: Int, e: Int) = (j * (m + 1) + i) * (E + 1) + e
        val sc = DoubleArray((n + 1) * (m + 1) * (E + 1)) { NEG }
        val from = IntArray(sc.size) { -1 }; val how = arrayOfNulls<SpellEdit>(sc.size)
        sc[ix(0, 0, 0)] = 0.0
        fun relax(a: Int, b: Int, v: Double, ed: SpellEdit?) { if (v > sc[b]) { sc[b] = v; from[b] = a; how[b] = ed } }
        for (j in 0..n) for (i in 0..m) for (e in 0..E) {
            val a = ix(j, i, e); val v = sc[a]
            if (v == NEG) continue
            val last = if (j > 0) w[j - 1] else -1
            if (j < n && i < m) {
                val x = w[j]
                relax(a, ix(j + 1, i + 1, e), v + (if (x == last) lMatchDouble else lMatchOther) + ll[i * 26 + x], null)
                if (spOn && e < E && bestKey[i] != x) {
                    val c = if (chOn) chSubAll(i, x, last)
                        else (if (isVowel[x] && isVowel[bestKey[i]]) lSpSubV else lSpSubO) + best[i]
                    relax(a, ix(j + 1, i + 1, e + 1), v + lMatchOther + c, SpellEdit(SpellEdit.SUB, j, x, bestKey[i], true, c - ll[i * 26 + bestKey[i]]))
                }
            }
            if (e >= E) continue
            if (j < n) {
                val x = w[j]
                val motor = if (x == last) lOmitDouble else lOmitOther
                val sp = if (chOn) chDelAll(x, last, i == m) else if (spOn) (if (x == last) lSpOmD else lSpOm) else NEG
                relax(a, ix(j + 1, i, e + 1), v + lse(motor, sp), SpellEdit(SpellEdit.OMIT, j, x, -1, sp > motor, lse(motor, sp)))
            }
            if (i < m) {
                // the channel's letter-blind part is a tap not meant as any letter: the thumbs' side when deciding which explains the edit better
                val motor = if (chOn) lse(lIns + insDensity(i, last), chInsB(i, last)) else lIns + insDensity(i, last)
                val sp = if (chOn) chInsT(i, last)
                    else if (spOn) lse(lSpIns + best[i], if (last >= 0) lSpInsD + ll[i * 26 + last] else NEG) else NEG
                val c = if (chOn) chInsWith(i, last, lIns + insDensity(i, last)) else lse(motor, sp)
                relax(a, ix(j, i + 1, e + 1), v + c, SpellEdit(SpellEdit.EXTRA, j, -1, bestKey[i], sp > motor, c - best[i]))
            }
            if (j + 1 < n && i + 1 < m && w[j] != w[j + 1]) {
                val sp = if (chOn) chSwapAll(w[j], w[j + 1], last) else if (spOn) (if ((w[j] == IDX_I && w[j + 1] == IDX_E) || (w[j] == IDX_E && w[j + 1] == IDX_I)) lSpSwapIe else lSpSwap) else NEG
                val c = lse(lSwap, sp)
                relax(a, ix(j + 2, i + 2, e + 1), v + c + 2 * lMatchOther + ll[i * 26 + w[j + 1]] + ll[(i + 1) * 26 + w[j]], SpellEdit(SpellEdit.SWAP, j, w[j], w[j + 1], sp > lSwap, c))
            }
        }
        var bi = -1
        for (e in 0..E) { val k = ix(n, m, e); if (sc[k] > NEG && (bi < 0 || sc[k] > sc[bi])) bi = k }
        if (bi < 0) return null
        val out = ArrayList<SpellEdit>()
        var k = bi
        while (k > 0 && from[k] >= 0) { how[k]?.let { out += it }; k = from[k] }
        out.reverse()
        return out
    }

    /**
     * Decision inspector (docs/engine-decoder.md, section "The decision inspector"): the touch log-likelihood of the taps [xs], [ys] given a reading of one to
     * [DecoderParams.maxWords] [words], by the decoder's own search (the search of [search] over a lexicon holding just that word: the same omission, insertion, swap
     * and spelling moves, the same edit limit), the words laid end to end over the taps with a boundary either a tap read as a space (its density under the space key)
     * or a space never tapped, as the segmentation of [decode] prices them. Returns (log-likelihood, boundary kinds: [Hypothesis.BOUNDARY_TAP] / [Hypothesis.BOUNDARY_OMIT]
     * per boundary) or null when no alignment exists within the edit limit. Single-threaded like the decoder; costs a few small searches, never run on the typing path.
     */
    fun alignTouch(xs: DoubleArray, ys: DoubleArray, words: List<String>): Pair<Double, String>? {
        setMoves()
        val m = xs.size
        val k = words.size
        if (m == 0 || m > maxTouches || k == 0 || k > params.maxWords) return null
        if (words.any { w -> w.isEmpty() || w.length > 38 || w.any { c -> Sym.of(c) < 0 } }) return null
        val lexes = words.map { Lexicon.of(it to 1L) }
        val bw = doubleArrayOf(Double.NEGATIVE_INFINITY)
        fun one(wi: Int, a: Int, b: Int): Double? {
            if (b - a < 1) return null
            search(lexes[wi], bw, xs, ys, a, b)
            return if (candN > 0) candLl[0] else null
        }
        // start[i][a]: best score of the words before i with word i starting at tap a (and the boundary kinds so far)
        val NEG = Double.NEGATIVE_INFINITY
        var cur = DoubleArray(m + 1) { NEG }; var curB = Array(m + 1) { "" }
        cur[0] = 0.0
        for (wi in 0 until k) {
            val end = DoubleArray(m + 1) { NEG }; val endB = Array(m + 1) { "" }
            for (a in 0 until m) {
                if (cur[a] == NEG) continue
                for (b in a + 1..m) {
                    val v = one(wi, a, b) ?: continue
                    if (cur[a] + v > end[b]) { end[b] = cur[a] + v; endB[b] = curB[a] }
                }
            }
            if (wi == k - 1) return if (end[m] == NEG) null else Pair(end[m], endB[m])
            val next = DoubleArray(m + 1) { NEG }; val nextB = Array(m + 1) { "" }
            for (b in 1 until m) {
                if (end[b] == NEG) continue
                // a space never tapped: the next word starts at this tap
                val o = end[b] + ln(params.pOmitSpace)
                if (o > next[b]) { next[b] = o; nextB[b] = endB[b] + Hypothesis.BOUNDARY_OMIT }
                // a tap aimed at the space bar: the next word starts after it
                if (spaceIdx >= 0 && b + 1 < m) {
                    val t = end[b] + ln(1 - params.pOmitSpace) + params.hiddenSpacePrior + touch.logDensityIdx(spaceIdx, xs[b] / pitch, ys[b] / pitch)
                    if (t > next[b + 1]) { next[b + 1] = t; nextB[b + 1] = endB[b] + Hypothesis.BOUNDARY_TAP }
                }
            }
            cur = next; curB = nextB
        }
        return null
    }

    /**
     * [WordEval] for [text] (lower case; words separated by one space) against the taps of a decision with the same [context] and, for the typed string
     * [literalText], the caller's knowledge of it ([literalLp]); the user's words are [userWords] at the time of the decision. The language model's score is the one
     * [decode] gives a candidate (a reading of several words: each word after the real words before it and the words before it in the token).
     */
    fun evaluateWord(xs: DoubleArray, ys: DoubleArray, context: List<String>, text: String): WordEval {
        val ws = text.trim().split(' ').filter { it.isNotEmpty() }
        val t = text.trim().lowercase().replace(Regex(" +"), " ")
        if (ws.isEmpty()) return WordEval(t, 0, null, "nothing to evaluate", "", Double.NaN, Double.NaN, false, userWords)
        val al = alignTouch(xs, ys, ws)
        val why = if (al != null) null else when {
            ws.size > params.maxWords -> "more than ${params.maxWords} words"
            ws.any { w -> w.any { c -> Sym.of(c) < 0 } } -> "contains characters the letter keys do not type"
            xs.size > maxTouches -> "too many taps (more than $maxTouches)"
            else -> "the taps cannot be aligned to it: it is more than ${params.maxEdits} edits (omitted, extra or swapped taps) away from what was tapped"
        }
        var lmS = 0.0; var lmB = 0.0
        val ctx = ArrayList<String>(context.size + ws.size); ctx.addAll(context)
        for (w in ws) { lmS += lmScore(ctx, listOf(w))[0]; lmB += lastBase[0]; ctx += w }
        return WordEval(ws.joinToString(" "), ws.size, al?.first, why, al?.second ?: "", lmS, lmB, ws.all { lex.indexOf(it) >= 0 }, userWords)
    }
    /**
     * The decode of the first token of a stray-space pair as [decodeJoin] and [decodeLetterEnd] take it (one word, no fragment term). The first token does not
     * change while the word after it is typed, so a caller that knows nothing it depends on changed (the user words, the personal store, this decoder) may
     * decode it once and hand the result back as `first` to every call for the same token: the same answers, a search less per call.
     */
    fun decodeToken(xs1: DoubleArray, ys1: DoubleArray, context: List<String>, literalLp1: Double?, lit1: String?): DecodeResult =
        decode(xs1, ys1, context, literalLp1, lit1, oneWord = true, fragment = false)

    /**
     * Stray spaces (docs/engine-decoder.md, section "Stray spaces"): the two tokens before the cursor, [xs1]/[ys1] (committed as [committed1]) and
     * [xs2]/[ys2] (decided as [decided2]), separated by one tap that registered as Space at ([sx], [sy]). The same score as every decision (language model
     * + alpha x touch) compares their best reading as two words (each token decoded on its own, one word, without the fragment term: its best few
     * readings, the committed and decided strings among them; the second after the first) with their best reading as ONE word over all the taps, in
     * which the Space tap is either a tap of a letter (that letter's density at the tap) or not meant at all ([DecoderParams.pStraySpace] and the bar's
     * density, the prior counted once like a language-model term). [lit1]/[lit2]: the strings the keyboard typed (null: the printed keys);
     * [literalLp1]/[literalLp2]: a typed string the caller knows as a word (as [decode]). Null when off, or the taps are too many or none.
     */
    fun decodeJoin(xs1: DoubleArray, ys1: DoubleArray, lit1: String?, committed1: String, sx: Double, sy: Double,
                   xs2: DoubleArray, ys2: DoubleArray, lit2: String?, decided2: String, context: List<String>,
                   literalLp1: Double? = null, literalLp2: Double? = null, first: DecodeResult? = null): JoinResult? {
        val p = params
        val m1 = xs1.size; val m2 = xs2.size; val m = m1 + 1 + m2
        if (p.pStraySpace <= 0.0 || m1 == 0 || m2 == 0 || m > maxTouches || spaceIdx < 0) return null
        val c1 = committed1.lowercase(); val d2 = decided2.lowercase()
        // the reading as two words
        val r1 = first ?: decodeToken(xs1, ys1, context, literalLp1, lit1)
        val r2 = decode(xs2, ys2, context + c1, literalLp2, lit2, oneWord = true, fragment = false)
        fun pick(r: DecodeResult, keep: String): List<Hypothesis> {
            val one = r.ranked.filter { it.words == 1 }
            return (one.take(3) + one.filter { it.isLiteral || it.text == keep }).distinct()
        }
        val a = pick(r1, c1); val b = pick(r2, d2)
        val bt = b.map { it.text }
        val lmAfterC1 = lmScore(context + c1, bt)
        val spaceTerm = p.alpha * touch.logDensity(32, sx, sy) + ln(1 - p.pStraySpace)
        var pairBest = Double.NEGATIVE_INFINITY; var pa = c1; var pb = d2
        for (h1 in a) {
            val lmAfter = if (h1.text == c1) lmAfterC1 else lmScore(context + h1.text, bt)
            for ((j, h2) in b.withIndex()) {
                val s = h1.score + spaceTerm + h2.score + (lmAfter[j] - lmAfterC1[j])
                if (s > pairBest) { pairBest = s; pa = h1.text; pb = h2.text }
            }
        }
        // the reading as one word: every tap, the Space tap read as a letter or as not meant
        val xs = DoubleArray(m); val ys = DoubleArray(m)
        System.arraycopy(xs1, 0, xs, 0, m1); System.arraycopy(ys1, 0, ys, 0, m1); xs[m1] = sx; ys[m1] = sy
        System.arraycopy(xs2, 0, xs, m1 + 1, m2); System.arraycopy(ys2, 0, ys, m1 + 1, m2)
        setMoves()
        val texts = ArrayList<String>(); val tl = ArrayList<Double>()
        strayRel = m1; strayIns = ln(p.pStraySpace) / p.alpha + touch.logDensity(32, sx, sy)
        // [DecoderParams.joinSplit]: the search also carries readings as several words (the segmentation), so that a Space tap that was the first word's
        // last letter, with the Space itself never tapped ("whe" + n on the bar + "you"), is read as "when you": the tap as a letter and an omitted space
        var multiJ: List<Multi> = emptyList()
        try {
            for ((t, v) in candidates(xs, ys, 0, m, p.topK, p.touchTopK, p.topK, p.touchTopK, p.joinSplit)) { val i = texts.indexOf(t); if (i < 0) { texts += t; tl += v } else tl[i] = max(tl[i], v) }
            multiJ = multi; multi = emptyList()
        } finally { strayRel = -1 }
        val l1 = r1.literal; val l2 = r2.literal
        if (texts.isEmpty() && multiJ.isEmpty()) return JoinResult(null, ' ', Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, pairBest, pa, pb, false, r1.output)
        val lmJ = lmScore(context, texts)
        var jt = ""; var bs = Double.NEGATIVE_INFINITY
        for (i in texts.indices) { val s = lmJ[i] + p.alpha * tl[i]; if (s > bs) { bs = s; jt = texts[i] } }
        if (multiJ.isNotEmpty()) {
            var bestOne = Double.NEGATIVE_INFINITY
            for (i in texts.indices) { val j = lex.indexOf(texts[i]); if (j >= 0) bestOne = max(bestOne, p.alpha * tl[i] + lex.lp[j]) }
            for (r in multiJ.filter { bestOne == Double.NEGATIVE_INFINITY || p.alpha * it.ll + it.uni >= bestOne - p.segPrune }.sortedByDescending { p.alpha * it.ll + it.uni }.take(p.segTopK)) {
                var s = 0.0
                val ctx = ArrayList<String>(context.size + r.words.size); ctx.addAll(context)
                for (w in r.words) { s += lmScore(ctx, listOf(w))[0]; ctx += w }
                s += p.alpha * r.ll
                if (s > bs) { bs = s; jt = r.words.joinToString(" ") }
            }
        }
        val plain = normAp(jt)
        val kind = if (jt.contains(' ')) JoinResult.SPLIT else if (plain == l1 + l2) JoinResult.REMOVED
            else if (plain.length == l1.length + l2.length + 1 && plain.startsWith(l1) && plain.endsWith(l2)) JoinResult.LETTER else JoinResult.OTHER
        val lead = bs - pairBest
        return JoinResult(jt, kind, lead, bs, pairBest, pa, pb, lead > p.joinMargin, r1.output)
    }

    /**
     * Stray spaces at a word's end (docs/engine-decoder.md, section "Stray spaces"): the token [xs1]/[ys1] (committed as [committed1]) was ended by a tap
     * that registered as Space at ([sx], [sy]), and a second Space follows at once. Compared with the same score: the token as committed followed by two
     * Spaces meant as such (the bar's density at the first, [DecoderParams.pDoubleSpace]) against ONE word over the token's taps and the first Space tap
     * read as a letter (that letter's touch density), followed by one Space. The second Space tap is in both readings and cancels. [JoinResult.join]:
     * the lead passes [DecoderParams.endMargin]. Null when off or the taps are too many.
     */
    fun decodeLetterEnd(xs1: DoubleArray, ys1: DoubleArray, lit1: String?, committed1: String, sx: Double, sy: Double, context: List<String>,
                        literalLp1: Double? = null, first: DecodeResult? = null): JoinResult? {
        val p = params
        val m1 = xs1.size; val m = m1 + 1
        if (p.pStraySpace <= 0.0 || m1 == 0 || m > maxTouches || spaceIdx < 0) return null
        val c1 = committed1.lowercase()
        val r1 = first ?: decodeToken(xs1, ys1, context, literalLp1, lit1)
        val one = r1.ranked.filter { it.words == 1 }
        val a = (one.take(3) + one.filter { it.isLiteral || it.text == c1 }).distinct()
        val spaceTerm = p.alpha * touch.logDensity(32, sx, sy) + ln(p.pDoubleSpace)
        var pairBest = Double.NEGATIVE_INFINITY; var pa = c1
        for (h in a) { val s = h.score + spaceTerm; if (s > pairBest) { pairBest = s; pa = h.text } }
        val xs = xs1.copyOf(m); val ys = ys1.copyOf(m); xs[m1] = sx; ys[m1] = sy
        setMoves()
        val texts = ArrayList<String>(); val tl = ArrayList<Double>()
        // the Space tap read as a letter only: read as not meant, the word would be the first token itself
        strayRel = m1; strayIns = Double.NEGATIVE_INFINITY
        try { for ((t, v) in candidates(xs, ys, 0, m, p.topK, p.touchTopK, p.topK, p.touchTopK, false)) { val i = texts.indexOf(t); if (i < 0) { texts += t; tl += v } else tl[i] = max(tl[i], v) } }
        finally { strayRel = -1 }
        if (texts.isEmpty()) return JoinResult(null, ' ', Double.NEGATIVE_INFINITY, Double.NEGATIVE_INFINITY, pairBest, pa, "", false, r1.output)
        val lmJ = lmScore(context, texts)
        var jt = ""; var bs = Double.NEGATIVE_INFINITY
        for (i in texts.indices) { val s = lmJ[i] + p.alpha * tl[i]; if (s > bs) { bs = s; jt = texts[i] } }
        val l1 = r1.literal; val plain = normAp(jt)
        val kind = if (plain.length == l1.length + 1 && plain.startsWith(l1)) JoinResult.LETTER else JoinResult.OTHER
        val lead = bs - pairBest
        return JoinResult(jt, kind, lead, bs, pairBest, pa, "", lead > p.endMargin, r1.output)
    }

    /**
     * A compound typed with hyphens (section "Hyphens"): [sides] are its sides in lower case as [Compounds.parts] gives them (an empty last side: a trailing
     * hyphen), [xs]/[ys] the taps of their letters in order (the hyphens are not taps of the letter layout). Each side is a word of its own: decoded with its
     * own taps, one word only, after [context] and the sides before it as they were decided; [sideLp] gives the probability of a side the caller knows as a
     * word (a user word: index, side; null if none), and a side typed before a hyphen that is one of [Compounds.PREFIXES] is known with
     * [DecoderParams.prefixF]. A side of one letter stays as typed ("x-ray", "e-mail"). When every side is known ([allKnown]) nothing is decoded: the
     * compound stays as typed. The hyphens are never moved or removed: the output is the decided sides joined by them.
     *
     * The result reads like a one-word result for the caller: [DecodeResult.literal] is the typed compound, the ranked hypotheses are those of the last
     * decoded side, each written with the decided sides before it (scores summed over the sides, so they compare), the literal compound among them.
     */
    fun decodeCompound(xs: DoubleArray, ys: DoubleArray, sides: List<String>, context: List<String>, sideLp: (Int, String) -> Double? = { _, _ -> null },
                       allKnown: Boolean = false): DecodeResult {
        val literalAll = sides.joinToString("-")
        val n = sides.sumOf { normAp(it).length }
        if (n != xs.size || n == 0) return DecodeResult(literalAll, listOf(Hypothesis(literalAll, 0.0, 0.0, 0.0, true, 1)), literalAll)
        val out = ArrayList<String>(sides.size)
        var fixedTouch = 0.0; var fixedLm = 0.0; var litTouch = 0.0; var litLm = 0.0
        var lastR: DecodeResult? = null
        var lastPrefix = ""
        var at = 0
        val ctx = ArrayList<String>(context)
        val lastSide = sides.indexOfLast { it.isNotEmpty() }
        for ((i, s) in sides.withIndex()) {
            if (s.isEmpty()) { out += s; continue }
            val len = normAp(s).length
            val sx = xs.copyOfRange(at, at + len); val sy = ys.copyOfRange(at, at + len)
            at += len
            val known = sideLp(i, s) ?: if (i < sides.size - 1 && s in Compounds.PREFIXES && lex.indexOf(s) < 0) UserWords.lpOf(lex, params.prefixF) else null
            if (allKnown || len < 2) {
                out += s
                if (i == lastSide) lastPrefix = out.dropLast(1).joinToString("-")
                ctx += s
                continue
            }
            val r = decode(sx, sy, ctx, known, s.replace("'", "").takeIf { it.length == len }, oneWord = true)
            val chosen = r.ranked.firstOrNull { it.text == r.output } ?: r.ranked.first { it.isLiteral }
            val lit = r.ranked.first { it.isLiteral }
            // the side's own spelling with apostrophes where the decoder kept the literal ("don't" typed as such)
            val word = if (r.output == r.literal && normAp(s) == r.literal) s else r.output
            if (i == lastSide) { lastR = r; lastPrefix = out.joinToString("-") }
            else { fixedTouch += chosen.touchLogLik; fixedLm += chosen.lmLogProb }
            litTouch += lit.touchLogLik; litLm += lit.lmLogProb
            out += word
            ctx += word
        }
        val output = out.joinToString("-")
        val r = lastR ?: return DecodeResult(literalAll, listOf(Hypothesis(literalAll, litTouch, litLm, litLm + params.alpha * litTouch, true, 1)), output)
        val tail = if (sides.last().isEmpty()) "-" else ""
        fun lifted(t: String) = (if (lastPrefix.isEmpty()) t else "$lastPrefix-$t") + tail
        val hyps = ArrayList<Hypothesis>(r.ranked.size + 1)
        var haveLiteral = false
        for (h in r.ranked) {
            if (h.words != 1) continue
            val text = if (h.isLiteral && h.text == normAp(sides[lastSide])) lifted(sides[lastSide]) else lifted(h.text)
            val isLit = text == literalAll
            haveLiteral = haveLiteral || isLit
            val t = h.touchLogLik + fixedTouch; val l = h.lmLogProb + fixedLm
            hyps += Hypothesis(text, t, l, l + params.alpha * t, isLit, 1, h.lmBase + fixedLm, h.userWord)
        }
        if (!haveLiteral) hyps += Hypothesis(literalAll, litTouch, litLm, litLm + params.alpha * litTouch, true, 1)
        hyps.sortByDescending { it.score }
        return DecodeResult(literalAll, hyps, output, false, r.literalUnknown)
    }
}

fun KeyboardGeometry.printedAlnum(x: Double, y: Double): Key {
    val k = printedKey(x, y)
    return if (k.isLetter || k.isDigit) k else nearest(x, y) { it.isLetter || it.isDigit }
}

class IntList { var a = IntArray(64); var n = 0
    fun add(v: Int) { if (n == a.size) a = a.copyOf(n * 2); a[n++] = v }
    fun clear() { n = 0 } }

private const val FP_SIZE = 37
/** the arrays of the search hold this many taps: the ordinary search decodes up to 24, the run pass up to DecoderParams.runMaxTaps (at most this) */
private const val TOUCH_CAP = 32
private const val MAX_CK = 8

/** Hash set of beam states (trie node, edits used, record of the words completed before the current one; 0: none) with the best score per state. */
class StateSet(cap: Int = 1024) {
    var n = 0
    var node = IntArray(cap); var e = IntArray(cap); var score = DoubleArray(cap); var g = IntArray(cap)
    private var table = IntArray(cap * 2)
    fun clear() { if (n > 0) java.util.Arrays.fill(table, 0); n = 0 }
    private fun hash(nd: Int, ee: Int, gg: Int) = ((nd * 4 + ee + gg * 1000003) * -1640531535) ushr 7
    /** Adds the state or keeps the better score; returns the state's index (a value >= the previous n means it is new). */
    fun add(nd: Int, ee: Int, sc: Double, gg: Int = 0): Int {
        val mask = table.size - 1
        var h = hash(nd, ee, gg) and mask
        while (true) {
            val t = table[h]
            if (t == 0) break
            val i = t - 1
            if (node[i] == nd && e[i] == ee && g[i] == gg) { if (sc > score[i]) score[i] = sc; return i }
            h = (h + 1) and mask
        }
        if (n == node.size) {
            node = node.copyOf(n * 2); e = e.copyOf(n * 2); score = score.copyOf(n * 2); g = g.copyOf(n * 2)
        }
        node[n] = nd; e[n] = ee; score[n] = sc; g[n] = gg; table[h] = n + 1; n++
        if (n * 2 > table.size) rehash()
        return n - 1
    }
    /** Replaces the content by [cnt] states (as [add] built them, in order): the same indices and scores; the table is rebuilt. */
    fun load(cnt: Int, nd: IntArray, ee: IntArray, sc: DoubleArray, gg: IntArray) {
        if (node.size < cnt) { var c = node.size; while (c < cnt) c *= 2; node = IntArray(c); e = IntArray(c); score = DoubleArray(c); g = IntArray(c) }
        System.arraycopy(nd, 0, node, 0, cnt); System.arraycopy(ee, 0, e, 0, cnt); System.arraycopy(sc, 0, score, 0, cnt); System.arraycopy(gg, 0, g, 0, cnt)
        if (table.size < cnt * 2) { var t = table.size; while (t < cnt * 2) t *= 2; table = IntArray(t) } else if (n > 0) java.util.Arrays.fill(table, 0)
        n = cnt
        val mask = table.size - 1
        for (i in 0 until n) { var h = hash(node[i], e[i], g[i]) and mask; while (table[h] != 0) h = (h + 1) and mask; table[h] = i + 1 }
    }
    private fun rehash() {
        table = IntArray(table.size * 2)
        val mask = table.size - 1
        for (i in 0 until n) { var h = hash(node[i], e[i], g[i]) and mask; while (table[h] != 0) h = (h + 1) and mask; table[h] = i + 1 }
    }
}

/** The decoder works on lower case; the caller gives the replacement the case pattern of what was typed. */
object CaseUtil {
    fun apply(typed: String, word: String): String = when {
        typed.length >= 2 && typed.all { !it.isLetter() || it.isUpperCase() } && typed.any { it.isLetter() } -> word.uppercase()
        typed.isNotEmpty() && typed[0].isUpperCase() -> word.replaceFirstChar { it.uppercaseChar() }
        else -> word
    }
}
