// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.produceState
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay


/**
 * A value read every [periodMs] while the screen is shown (STARTED), and not at all while the settings activity is stopped behind another app: a screen left in the
 * background used to keep seven timers and their reads (the statistics are summed under a lock) running for as long as the process lived, with the keyboard hidden.
 */
@Composable
internal fun <T> pollWhileShown(initial: T, periodMs: Long, read: () -> T): State<T> {
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    return produceState(initial, owner) {
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
            while (true) { value = read(); delay(periodMs) }
        }
    }
}
