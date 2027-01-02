// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File

/**
 * How the compute threads of the model are organized. On a phone (eight or nine Arm cores of mixed speed) a decode call that carries one token cost about 30 ms
 * against 6 ms on a server core: threads that were made for every call, at the lowest priority, on any of nine cores.
 *  - [pool]: one persistent thread pool for the life of the model instead of threads created and joined in every decode
 *  - [priority]: of the worker thread, whose threads the pool inherits: [PRIORITY_LOW] (what the worker used to run at),
 *    [PRIORITY_NORMAL] or [PRIORITY_FOREGROUND]
 *  - [affinity]: confine the threads to the fast cores (read from cpuinfo_max_freq; ignored if unknown or refused)
 *  - [singleThreads]: threads for a decode of one token (0 = as many as for batches)
 *  - [poll]: 0..100, how long pool threads spin for the next graph before they sleep; [POLL_WAIT] (0, the default since the spin measurements of docs/engine-decoder.md
 *    section 71) sleeps at once, [POLL_SPIN] (50) is ggml's own default and what builds before 0.2.103 used
 */
data class ThreadSetup(
    val pool: Boolean = true,
    val priority: Int = PRIORITY_NORMAL,
    val affinity: Boolean = false,
    val singleThreads: Int = 0,
    val poll: Int = POLL_WAIT,
) {
    /** the same setup with the threads waiting (poll [POLL_WAIT]) or spinning (poll [POLL_SPIN]) between pieces of work */
    fun withWait(wait: Boolean) = copy(poll = if (wait) POLL_WAIT else POLL_SPIN)
    val waits: Boolean get() = poll == POLL_WAIT

    companion object {
        /** pool threads sleep as soon as a graph is done (the default) */
        const val POLL_WAIT = 0
        /** ggml's default: spin for a while before sleeping */
        const val POLL_SPIN = 50
        const val PRIORITY_LOW = 0
        const val PRIORITY_NORMAL = 1
        const val PRIORITY_FOREGROUND = 2
        /** [LlmEngine.niceOverride] value for "no override": the worker's priority is what the setup says */
        const val NO_NICE = Int.MIN_VALUE

        /** the presets of the Language model screen; 0 is the default */
        val PRESETS = listOf(
            ThreadSetup(pool = true, priority = PRIORITY_NORMAL),
            ThreadSetup(pool = true, priority = PRIORITY_FOREGROUND),
            ThreadSetup(pool = true, priority = PRIORITY_NORMAL, affinity = true),
            ThreadSetup(pool = true, priority = PRIORITY_FOREGROUND, affinity = true),
            ThreadSetup(pool = false, priority = PRIORITY_LOW),   // before 0.2.7
        )
        val PRESET_NAMES = listOf("pool, normal priority", "pool, foreground priority", "pool, normal, fast cores", "pool, foreground, fast cores", "no pool, low priority (old)")

        /** index of the preset that [setup] is, whatever its poll level (the poll level is a setting of its own); 0 when none */
        fun presetIndex(setup: ThreadSetup): Int = PRESETS.indexOfFirst { it.copy(poll = setup.poll) == setup }.coerceAtLeast(0)

        /**
         * The comparison model's compute threads (2026-11-30, docs/engine-decoder.md "Two models at once"): the LOWEST priority, whatever the live model's preset, sleeping between pieces
         * of work and never confined to the fast cores. The docs always said the comparison model runs at the lowest priority; only its queue position and its Java worker thread were, its compute
         * pool took the live model's preset, so a comparison call that was running when the next live work arrived shared the cores with it at the same priority.
         */
        fun forComparison() = ThreadSetup(pool = true, priority = PRIORITY_LOW, affinity = false, singleThreads = 0, poll = POLL_WAIT)

        fun priorityName(p: Int) = when (p) { PRIORITY_LOW -> "low"; PRIORITY_FOREGROUND -> "fg"; else -> "normal" }
    }
}

object CpuTopology {
    /** Bit mask of the cpus whose maximum frequency is within 70% of the fastest one; 0 if the frequencies cannot be read or all cores are alike. */
    fun fastCoresMask(): Long = try {
        val n = Runtime.getRuntime().availableProcessors().coerceAtMost(64)
        val freq = (0 until n).map { cpu ->
            File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq").takeIf { it.canRead() }?.readText()?.trim()?.toLongOrNull() ?: -1L
        }
        val fastest = freq.maxOrNull() ?: -1L
        if (fastest <= 0 || freq.any { it <= 0 }) 0L
        else {
            var mask = 0L
            for ((i, f) in freq.withIndex()) if (f * 10 >= fastest * 7) mask = mask or (1L shl i)
            if (mask == (1L shl n) - 1) 0L else mask   // all cores alike: nothing to confine
        }
    } catch (_: Throwable) {
        0L
    }
}
