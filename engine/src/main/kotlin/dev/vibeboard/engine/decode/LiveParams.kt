// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/**
 * The live operating point of the word decoder: the one place that holds the options the keyboard decodes with. The app's decoder (dev.vibeboard.shadow.LiveDecoder)
 * builds its [DecoderParams] from [decoderParams], and every evaluator of :engine-eval that claims to measure "the live decoder" does the same, so a number measured offline
 * is a number of the phone's rule and the two cannot drift apart. A change of a value here changes what the keyboard decides: bump the app's rule version with it
 * (LiveDecoder.RULE_VERSION).
 *
 * What depends on the keyboard's switches is passed in: whether the bundled n-gram is the language model ([decoderParams]'s `ngram`), the touch model's moves, the spelling
 * channel (setting vb_spelling_channel), the Backspace reading (setting vb_bksp_missed_letter). An evaluator that varies one more option sets it on the result.
 */
object LiveParams {
    const val ALPHA = 1.6
    /** with the unigram model (no asset) / with the n-gram: the language model of the n-gram is sharper, its false corrections are bought back by a larger margin */
    const val MARGIN = 3.0
    const val MARGIN_NGRAM = 3.5
    const val APOSTROPHE_MARGIN = 2.0
    /** with the n-gram: the margin for replacing a typed string that is neither a lexicon word nor one of the user's words (DecoderParams.unknownMargin); the unigram fallback keeps [MARGIN] for every literal */
    const val UNKNOWN_MARGIN_NGRAM = 2.0
    const val BEAM = 32
    /** probability that a word has a mistake of spelling (not of the thumbs), see SpellingModel */
    const val SPELLING_RATE = 0.03
    /** nats added to the language-model score of an out-of-lexicon literal of at most [SHORT_UNKNOWN_MAX_LEN] letters (DecoderParams.shortUnknownBonus) */
    const val SHORT_UNKNOWN_BONUS = 2.5
    const val SHORT_UNKNOWN_MAX_LEN = 3
    /** extra margin (decoder nats) for replacing a typed string of 1 / 2 letters (index = letters; DecoderParams.shortMargins) */
    val SHORT_MARGINS = doubleArrayOf(0.0, 2.5, 1.0)
    /** nats added to the language-model score of a typed one-letter chat abbreviation (DecoderParams.chatLetterBonus) */
    const val CHAT_LETTER_BONUS = 4.0
    /** probability that the hyphen of a hyphenated dictionary word was not typed (DecoderParams.pOmitHyphen) */
    const val P_OMIT_HYPHEN = 0.2
    /** stray spaces: the prior of a Space tap inside a word that was not meant at all, and the margin a join needs (4 nats since rule version 31: public
     * typists of How We Type, docs/engine-decoder.md "The constants against public typists": on held-out typists sentences with a stray space have 0.2
     * points fewer words wrong than with 5, clean sentences none more) */
    const val P_STRAY_SPACE = 0.001
    const val JOIN_MARGIN = 4.0
    /** a word's end and two Space taps both meant (the double-space period): the prior against the first tap read as the word's last letter, and the margin that reading needs */
    const val P_DOUBLE_SPACE = 0.0005
    const val END_MARGIN = 4.0
    /**
     * Run-together words (setting vb_eager_split, "Split run-together words", docs/engine-decoder.md section "Run-together words"): a typed string that is no word and no word of
     * the user's, read as two or more common words with no space between them ("justate" = "just ate"), needs EAGER_SPLIT_MARGIN decoder nats instead of the unknown-string
     * margin (UNKNOWN_MARGIN_NGRAM, 2.0): the omitted-space prior ln 0.001 x 1.6 = -11.05 nats is what keeps such splits out otherwise. A word is common when its unigram log
     * probability is at least EAGER_SPLIT_MIN_LP. The cascade's mixture (touch weight 1) gets the same relief in its own units: EAGER_SPLIT_MIX_RELIEF touch nats off its margin.
     */
    const val EAGER_SPLIT_MARGIN = -8.0
    const val EAGER_SPLIT_MIN_LP = -11.2
    /**
     * Rule version 42 (DecoderParams.spellingOnRealWords): a typed lexicon word whose unigram log probability is at least this is read without the spelling models. Below it the
     * lexicon's entries are the rare ones, among which are the typos of whatever text the counts came from (on the evaluation's lexicon, protecting every word cost the
     * flat model 0.011 J per 100 tokens, from -13 up 0.007, from -12 up 0.003, from -10 up nothing; a clean dictionary has fewer such entries).
     */
    const val REAL_WORD_MIN_LP = -12.0
    const val EAGER_SPLIT_MIX_RELIEF = (UNKNOWN_MARGIN_NGRAM - EAGER_SPLIT_MARGIN) / ALPHA
    /**
     * The second, large vocabulary of the rule (SplitVocab, assets/bigvocab-en.bin; docs section "A second, large dictionary for the run-together rule"): a joined string it knows is not split
     * unless every word of the reading has a unigram log probability of at least EAGER_BLOCK_EXEMPT_LP (about the 250 most frequent words: "canbe", "doyou", "isthe" are mistakes, "upvote" is a word).
     */
    const val EAGER_BLOCK_EXEMPT_LP = -8.5
    /** the prior that a Backspace tap inside a word was aimed at a missed letter (DecoderParams.pBkspLetter; acts only when its reading is live) */
    const val P_BKSP_LETTER = 0.9

    /**
     * The options of the live word decoder. [ngram]: the bundled n-gram is the language model (margins [MARGIN_NGRAM] and [UNKNOWN_MARGIN_NGRAM]; otherwise the unigram model with
     * [MARGIN] for every literal). [moves]: the touch model's moves. [channel]: the spelling channel (null: the flat model of [SPELLING_RATE] alone; the live default is
     * [SpellingChannel.DEFAULT]). [bkspLive]: the Backspace reading competes in the ranking (live: the setting vb_bksp_missed_letter); [pBkspLetter] is its prior.
     */
    fun decoderParams(ngram: Boolean, moves: MoveModel = MoveModel(), channel: SpellingChannel? = SpellingChannel.DEFAULT, bkspLive: Boolean = false, pBkspLetter: Double = P_BKSP_LETTER, eagerSplit: Boolean = false): DecoderParams =
        DecoderParams(alpha = ALPHA, margin = if (ngram) MARGIN_NGRAM else MARGIN, apostropheMargin = APOSTROPHE_MARGIN, beam = BEAM, moves = moves,
            spelling = SpellingModel.default(SPELLING_RATE), channel = channel, realWordMinLp = REAL_WORD_MIN_LP,
            shortUnknownBonus = SHORT_UNKNOWN_BONUS, shortUnknownMaxLen = SHORT_UNKNOWN_MAX_LEN, unknownMargin = if (ngram) UNKNOWN_MARGIN_NGRAM else null,
            shortMargins = SHORT_MARGINS.copyOf(), chatLetterBonus = CHAT_LETTER_BONUS, pOmitHyphen = P_OMIT_HYPHEN, pStraySpace = P_STRAY_SPACE, pBkspLetter = pBkspLetter, bkspLive = bkspLive,
            joinMargin = JOIN_MARGIN, pDoubleSpace = P_DOUBLE_SPACE, endMargin = END_MARGIN,
            splitCommonMargin = if (eagerSplit && ngram) EAGER_SPLIT_MARGIN else null, splitCommonMinLp = EAGER_SPLIT_MIN_LP,
            splitBlock = if (eagerSplit && ngram) SplitVocab::contains else null, splitBlockExemptLp = EAGER_BLOCK_EXEMPT_LP)
}
