// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/**
 * The versions of the key decision the on-device learner of gamma (`GammaEstimator`) depends on. It estimates the weight of the context against the touch
 * term it saw, through the margin model of the mode (`GammaTap.margin`: the cap on the context lead and the protected core), so its statistics are valid only
 * for that touch term and that margin model. Each block of statistics (one per mode and touch term) is stored with [version] of its pair and dropped (the
 * estimate starts again from the default) when the stored number differs; other blocks stay (docs/engine-decoder.md, "Key-decision version").
 *
 * Whoever changes the single Gaussian touch term ([TapField]: log p(x | key), its widths, centers, slip share, edge terms) in a way that moves its numbers
 * raises [VERSION]; the touch term with the tail ([TapFieldParams.tailWeight]) has [TAIL_VERSION]; a change of one mode's limits that moves the margin
 * model raises that mode's rule number ([FREE_RULE], [PROTECTED_RULE], [BALANCED_RULE]). A change of the word decision never resets these.
 *
 * History of [VERSION]: 1 one shared width, printed centers; 2 learned centers; 3 two widths (across and up/down); 4 slip tail (the touch term is a mixture
 * with the neighboring keys' Gaussians). [TAIL_VERSION] 1: 4 % x 4 (section "A touch term with a tail"). Mode rules: all 0 (Free's cap and core of builds
 * 125 to 132 were not given a number of their own; its margin model is uncapped again since 133). [BALANCED_RULE] 1: Balanced's cap 6 nats (was 5; docs section 113). A copy of the learner that records no version (written
 * before this existed) counts as unknown and is dropped.
 */
object KeyDecision {
    const val VERSION = 4
    const val TAIL_VERSION = 1
    const val FREE_RULE = 0
    const val PROTECTED_RULE = 0
    const val BALANCED_RULE = 1

    /** the version a learner block of [mode] and the touch term [tail] is stored with (the single Gaussian's blocks: [VERSION] while every mode rule is 0) */
    fun version(mode: TapMode, tail: Boolean): Int {
        val rule = when (mode) { TapMode.FREE -> FREE_RULE; TapMode.PROTECTED -> PROTECTED_RULE; TapMode.BALANCED -> BALANCED_RULE; TapMode.OFF -> 0 }
        return (if (tail) 1000 + TAIL_VERSION else VERSION) + 10_000 * rule
    }
}
