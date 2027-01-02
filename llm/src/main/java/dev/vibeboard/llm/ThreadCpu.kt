// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File

/**
 * CPU time of the model's threads, for the battery account. The worker thread is named `vb-llm` and the native compute pool inherits its name, so the
 * threads of this process whose name is `vb-llm` are the model's. Each one's run time comes from `/proc/self/task/TID/schedstat` (nanoseconds, first
 * field), or from `stat` (clock ticks) where schedstat is not readable. The list of threads is read again every [REFRESH_MS] and when [forget] is
 * called (model load), never per job. Any thread; two small file reads per model thread.
 */
object ThreadCpu {
    const val NAME = "vb-llm"
    /** the comparison model's worker (and its compute pool) is named so: its CPU is told apart from the live model's */
    const val NAME2 = "vb-llm2"
    const val REFRESH_MS = 30_000L

    /** test hook: the sum of the model threads' CPU time in ns (null: read /proc); the comparison model's threads count nothing there */
    @Volatile @JvmField var override: (() -> Long)? = null

    private class Listed(@Volatile var tids: IntArray = IntArray(0), @Volatile var at: Long = 0L)
    private val listed = java.util.concurrent.ConcurrentHashMap<String, Listed>()
    @Volatile private var usable = true

    @JvmStatic fun forget() { for (l in listed.values) l.at = 0L }

    /** the sum over the threads named [name] (the live model's by default), in ns; 0 when it cannot be read */
    @JvmStatic @JvmOverloads fun modelNanos(name: String = NAME): Long {
        if (name == NAME) override?.let { return it() }
        if (override != null) return 0L
        if (!usable) return 0L
        try {
            val l = listed.getOrPut(name) { Listed() }
            val now = System.nanoTime() / 1_000_000L
            if (now - l.at > REFRESH_MS || l.at == 0L) { l.tids = list(name); l.at = now }
            var sum = 0L
            for (t in l.tids) sum += threadNanos(t)
            return sum
        } catch (_: Throwable) { usable = false; return 0L }
    }

    /** the ids of the threads of this process named [name] now (reads /proc: a few milliseconds, never on the main thread) */
    @JvmStatic fun tidsOf(name: String): IntArray = try { list(name) } catch (_: Throwable) { IntArray(0) }

    private fun list(name: String): IntArray {
        val dir = File("/proc/self/task").list() ?: return IntArray(0)
        val out = ArrayList<Int>()
        for (d in dir) {
            val tid = d.toIntOrNull() ?: continue
            val comm = try { File("/proc/self/task/$d/comm").readText().trim() } catch (_: Throwable) { continue }
            if (comm == name) out.add(tid)
        }
        return out.toIntArray()
    }

    private fun threadNanos(tid: Int): Long {
        try {
            val s = File("/proc/self/task/$tid/schedstat").readText()
            val v = s.substringBefore(' ').trim().toLongOrNull()
            if (v != null) return v
        } catch (_: Throwable) {}
        return try {
            val st = File("/proc/self/task/$tid/stat").readText()
            val f = st.substringAfterLast(')').trim().split(' ')   // state is f[0]; utime and stime are fields 14 and 15 of the whole line = f[11], f[12]
            (f[11].toLong() + f[12].toLong()) * 10_000_000L   // 100 ticks per second
        } catch (_: Throwable) { 0L }
    }
}
