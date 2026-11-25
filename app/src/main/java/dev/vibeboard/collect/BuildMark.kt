// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import dev.vibeboard.llm.LlmRuntime

/**
 * Two numbers that say which build and which language model produced a record, so that an export that mixes builds and models can be split afterwards
 * (schema 28: decoder events `build`, `model_marker`; sampled taps `kt_vc`; counters `prior.b<versionCode>.*`). Numbers only.
 */
object BuildMark {
    /** the app's versionCode */
    val versionCode: Int get() = versionCodeForTest ?: helium314.keyboard.latin.BuildConfig.VERSION_CODE
    /** a short stable marker of the installed language model: the first 8 hex digits of the file's SHA-256 as a number, 0 for none */
    val modelMarker: Long get() = modelMarkerForTest ?: LlmRuntime.modelMarker
    @Volatile @JvmField var versionCodeForTest: Int? = null
    @Volatile @JvmField var modelMarkerForTest: Long? = null
}
