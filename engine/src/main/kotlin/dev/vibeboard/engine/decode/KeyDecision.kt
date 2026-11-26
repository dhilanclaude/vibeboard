// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/**
 * The version of the key decision's TOUCH TERM ([TapField]: log p(x | key), its widths, centers, slip share, edge terms). Whoever changes that term in a way
 * that moves its numbers raises [VERSION] by one in the same commit. The on-device learner of gamma (`GammaEstimator`) estimates the weight of the context
 * against the touch term it saw; its statistics are only valid for that term, so they are stored with the version and dropped (reset to nothing, the
 * estimate starts again from the default) when the stored version differs from this one. Estimates do not carry across versions (docs/engine-decoder.md,
 * "Key-decision version").
 *
 * History: 1 one shared width, printed centers; 2 learned centers; 3 two widths (across and up/down); 4 slip tail (the touch term is a mixture with the
 * neighboring keys' Gaussians). A copy of the learner that records no version (written before this existed) counts as unknown and is dropped.
 */
object KeyDecision {
    const val VERSION = 4
}
