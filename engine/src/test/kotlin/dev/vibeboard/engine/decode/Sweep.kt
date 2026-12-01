// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors

/**
 * For the tests that sweep a grid of independent cases (a weight, a width, a prior, a layout: each case builds its own [TapField], which keeps scratch arrays and
 * must not be shared between threads): runs the cases on every core and returns the results in the order of the cases, so that the test adds them up exactly as
 * its loop did. The first exception of a case is rethrown. Not for nesting (a case must not call [map]).
 */
object Sweep {
    private val pool by lazy {
        Executors.newFixedThreadPool(Runtime.getRuntime().availableProcessors().coerceAtLeast(1)) { r -> Thread(r, "sweep").also { it.isDaemon = true } }
    }

    fun <T, R> map(cases: List<T>, f: (T) -> R): List<R> {
        val futures = cases.map { c -> pool.submit(Callable { f(c) }) }
        return futures.map { try { it.get() } catch (e: ExecutionException) { throw e.cause ?: e } }
    }
}
