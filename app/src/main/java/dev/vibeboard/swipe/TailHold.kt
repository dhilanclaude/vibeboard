// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.swipe

import helium314.keyboard.latin.common.InputPointers

/**
 * Input that arrives while a swipe waits for the decoder's lexicon (the swipe's result is computed on the input handler thread, which waits up to
 * [SwipeTyping.WAIT_MS]; the main thread never does). The swipe's word is committed when its result comes back, so a key, a pick or another swipe that came in
 * between must not run before it: it would land in front of the word, or be lost with it. While a hold is active these events are kept in the order they came
 * and replayed, on the main thread, right after the result has been committed. Main thread only (the looper is the lock, as for the rest of the input path).
 * A hold is released by the result, by [clear] (a new field), or by LatinIME's watchdog if no result ever comes.
 */
object TailHold {
    private val queue = java.util.ArrayDeque<Runnable>()
    /** a swipe's result is awaited: events are kept */
    @Volatile var active = false; private set
    private var draining = false

    /** a copy of the points: the keyboard reuses its arrays for the next swipe */
    @JvmStatic fun copyOf(p: InputPointers?): InputPointers? = p?.let { InputPointers(maxOf(16, it.pointerSize)).also { c -> c.copy(it) } }

    /** the swipe that just ended will wait for the lexicon ([SwipeTyping.wouldWait]): starts holding; true if it did */
    @JvmStatic fun holdIfWaiting(): Boolean {
        if (!SwipeTyping.wouldWait()) return false
        active = true
        return true
    }

    /** tests: starts a hold */
    @JvmStatic fun beginForTest() { active = true }

    /** keeps [r] for after the release and returns true while a hold is active; false: the caller runs the event itself */
    @JvmStatic fun defer(r: Runnable): Boolean {
        if (!active) return false
        queue.addLast(r)
        SwipeTyping.countHeld()
        return true
    }

    /** the swipe's result was committed (or the wait is over): replays what was held, in order; a replayed swipe that waits in its turn holds the rest again */
    @JvmStatic fun release() {
        active = false
        if (draining) return
        draining = true
        try {
            while (!active) {
                val r = queue.pollFirst() ?: break
                try { r.run() } catch (_: Throwable) {}
            }
        } finally { draining = false }
    }

    /** a new field or a destroyed service: what was held belongs to the old field and is dropped */
    @JvmStatic fun clear() { active = false; queue.clear() }

    @JvmStatic fun pending(): Int = queue.size
}
