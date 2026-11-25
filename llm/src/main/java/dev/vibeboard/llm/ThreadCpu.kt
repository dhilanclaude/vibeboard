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
    const val REFRESH_MS = 30_000L

    /** test hook: the sum of the model threads' CPU time in ns (null: read /proc) */
    @Volatile @JvmField var override: (() -> Long)? = null

    @Volatile private var tids = IntArray(0)
    @Volatile private var listedAt = 0L
    @Volatile private var usable = true

    @JvmStatic fun forget() { listedAt = 0L }

    /** the sum over the model's threads, in ns; 0 when it cannot be read */
    @JvmStatic fun modelNanos(): Long {
        override?.let { return it() }
        if (!usable) return 0L
        try {
            val now = System.nanoTime() / 1_000_000L
            if (now - listedAt > REFRESH_MS || listedAt == 0L) { tids = list(); listedAt = now }
            var sum = 0L
            for (t in tids) sum += threadNanos(t)
            return sum
        } catch (_: Throwable) { usable = false; return 0L }
    }

    private fun list(): IntArray {
        val dir = File("/proc/self/task").list() ?: return IntArray(0)
        val out = ArrayList<Int>()
        for (d in dir) {
            val tid = d.toIntOrNull() ?: continue
            val comm = try { File("/proc/self/task/$d/comm").readText().trim() } catch (_: Throwable) { continue }
            if (comm == NAME) out.add(tid)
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
