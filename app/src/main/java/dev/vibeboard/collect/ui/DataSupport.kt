// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext


/**
 * A value read every [periodMs] while the screen is shown (STARTED), and not at all while the settings activity is stopped behind another app: a screen left in the
 * background used to keep seven timers and their reads (the statistics are summed under a lock) running for as long as the process lived, with the keyboard hidden.
 */
@Composable
internal fun <T> pollWhileShown(initial: T, periodMs: Long, read: () -> T): State<T> = pollWhileShownLazy({ initial }, periodMs, read)

/**
 * The same, with the first value made once ([initial] runs once, not at every recomposition) and every later read on a background thread: the reads take the statistics and
 * learner locks, which must not be waited for on the main thread.
 */
@Composable
internal fun <T> pollWhileShownLazy(initial: () -> T, periodMs: Long, read: () -> T): State<T> {
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val first = remember { initial() }
    return produceState(first, owner) {
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            pollLoop(periodMs, read) { value = it }
        }
    }
}

/** reads on the default dispatcher, hands each value to [publish] on the caller's context, waits [periodMs], until cancelled (or [rounds] reads, for tests) */
internal suspend fun <T> pollLoop(periodMs: Long, read: () -> T, rounds: Int = Int.MAX_VALUE, publish: (T) -> Unit) {
    var n = 0
    while (n < rounds && currentCoroutineContext().isActive) {
        publish(withContext(Dispatchers.Default) { read() })
        n++
        if (n < rounds) delay(periodMs)
    }
}
