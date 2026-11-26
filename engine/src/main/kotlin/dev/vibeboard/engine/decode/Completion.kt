// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/**
 * One word a word in progress may be heading for ([Decoder.completions]). [score]: touch log-likelihood of the taps so far given the word's first letters
 * ([touch]) plus [CompletionParams.lmWeight] times the log probability of the word in its context ([lm]); only the order of scores means anything.
 */
class Completion(val word: String, val score: Double, val touch: Double, val lm: Double, val fromUser: Boolean)

/**
 * Knobs of [Decoder.completions]. Generic round values (nothing fitted to anyone's typing; docs/engine-decoder.md, section "Completions").
 * [results]: how many words come back; [pool]: how many candidate words are scored exactly (taken best first from the trie); [maxPops]: the cap on trie
 * nodes taken from the queue; [dropNats]: prefix hypotheses weaker than the best by more than this are not searched below; [lmWeight]: the language model's
 * log probability counts this many times; [modelWeight]: share of the model's own view in the word's probability (0: the n-gram alone), see [Decoder.completions];
 * [minExtra]: a word must have at least this many more letters than there are taps.
 */
class CompletionParams(
    val results: Int = 4, val pool: Int = 40, val maxPops: Int = 800, val dropNats: Double = 14.0,
    val lmWeight: Double = 1.0, val modelWeight: Double = 0.75, val minExtra: Int = 1,
)
