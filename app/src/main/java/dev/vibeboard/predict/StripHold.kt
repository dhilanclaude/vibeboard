// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.predict

import helium314.keyboard.latin.suggestions.SuggestedWords

/**
 * Draw the next-word strip once instead of twice: when the model is known to be warm and quick ([PredictController.holdMs] > 0), the keyboard's own
 * next-word strip waits up to that long; the model's answer, when it comes in time, is drawn in its place, and in every other case (the answer is the
 * same, late, void, no request, a touch, a key) the keyboard's strip is drawn at once when that is known, at the latest when the wait ends. Only the
 * drawing waits: what the keyboard holds (InputLogic.mSuggestedWords) is set at once. Main thread.
 */
object StripHold {
    private var pending: Runnable? = null
    private var token = 0
    /** posts [r] on the main thread after [ms] (tests replace it) */
    @JvmField var postDelayed: (Runnable, Long) -> Unit = { r, ms -> main.postDelayed(r, ms) }
    /** how long to wait now (0: no wait); the keyboard: VbPredict.holdMs */
    @JvmField var holdMs: () -> Long = { VbPredict.holdMs() }
    private val main by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    /** The strip is about to draw [words] with [draw]: true if the drawing was deferred (a next-word strip of the keyboard's own while the model is warm). */
    @JvmStatic fun hold(words: SuggestedWords, draw: Runnable): Boolean {
        cancel()
        if (!words.isPrediction || words is PredictedWords || words.isEmpty()) return false
        val ms = try { holdMs() } catch (_: Throwable) { 0L }
        if (ms <= 0) return false
        pending = draw
        val t = ++token
        postDelayed(Runnable { if (t == token) release() }, ms)
        return true
    }

    /** a newer picture replaces the one that waits (it is never drawn) */
    @JvmStatic fun cancel() { pending = null; token++ }

    /** draw the waiting picture now (nothing waits: nothing happens) */
    @JvmStatic fun release() {
        val p = pending ?: return
        pending = null; token++
        try { p.run() } catch (_: Throwable) {}
    }

    @JvmStatic fun waiting(): Boolean = pending != null
}
