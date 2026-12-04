// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import java.util.concurrent.locks.ReentrantLock

/**
 * Two locks taken in a fixed order (outer, then inner) for work that the main thread must never wait for: on the main thread both are only tried, and a busy
 * one drops the work ([run] returns null after calling `onBusy`); on any other thread they are waited for. Used by [LiveDecoder] for the stray-join decodes
 * (join lock, then the live decoder's lock).
 */
object MainSafeLocks {
    /**
     * [underInner] runs with both locks held and gives [underOuter] its argument; [underOuter] runs with only the outer lock held. Null: the main thread found a lock busy.
     */
    fun <M, T> run(outer: ReentrantLock, inner: ReentrantLock, mainThread: Boolean, onBusy: () -> Unit, underInner: () -> M, underOuter: (M) -> T): T? {
        if (mainThread) { if (!outer.tryLock()) { onBusy(); return null } } else outer.lock()
        try {
            if (mainThread) { if (!inner.tryLock()) { onBusy(); return null } } else inner.lock()
            val m = try { underInner() } finally { inner.unlock() }
            return underOuter(m)
        } finally { outer.unlock() }
    }
}
