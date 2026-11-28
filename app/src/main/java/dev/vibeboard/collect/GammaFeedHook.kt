// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.content.SharedPreferences
import dev.vibeboard.engine.decode.TapMode

/**
 * A test hook for the learner of the key targets' context weight (hidden setting [PREF], a string, absent by default; no screen, not in the settings
 * search; docs/engine-decoder.md, "Learning the context weight"). With `MODE N GAMMA SEED` stored (MODE `free` or `protected`), the keyboard feeds, once per
 * distinct value and process, N synthetic labeled taps of a two-key typist whose best context weight is GAMMA into that mode's learner, as if they had
 * been typed (they are learned, stored and erased like typed ones); and while the setting is present it logs, at the start of every field, one line under
 * the tag `VbTestHook` with each mode's learned value, its evidence, and the context weight in effect with its source. It lets an emulator check the
 * plumbing (switch, precedence, overlay, data screen, export) without days of typing. Nothing else reads it.
 */
object GammaFeedHook {
    const val PREF = "vb_test_gamma_feed"
    const val TAG = "VbTestHook"
    @Volatile private var fed: String? = null

    class Feed(val mode: TapMode, val n: Int, val gamma: Double, val seed: Long)

    /** "free 9000 1.2 7" -> a feed; null for anything else */
    @JvmStatic fun parse(v: String): Feed? {
        val t = v.trim().split(Regex("\\s+"))
        if (t.size != 4) return null
        val m = when (t[0].lowercase()) { "free" -> TapMode.FREE; "balanced" -> TapMode.BALANCED; "protected" -> TapMode.PROTECTED; else -> return null }
        val n = t[1].toIntOrNull()?.takeIf { it in 1..200_000 } ?: return null
        val g = t[2].toDoubleOrNull()?.takeIf { it in 0.0..5.0 } ?: return null
        return Feed(m, n, g, t[3].toLongOrNull() ?: return null)
    }

    /** at the start of a field (VbCollect's settings read): feed a new value once, then log the state */
    @JvmStatic fun apply(p: SharedPreferences) {
        val v = try { p.getString(PREF, null) } catch (_: Throwable) { null }
        if (v.isNullOrBlank()) return
        if (v != fed) { fed = v; parse(v)?.let { VbLearner.feedSynthetic(it.mode, it.n, it.gamma, it.seed) } }
        VbLearner.logGammaState(TAG)
    }
}
