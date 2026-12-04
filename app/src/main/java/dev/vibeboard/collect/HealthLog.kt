// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import java.io.File

/**
 * Health counters: how often the keyboard itself failed, as plain numbers (docs/vibeboard-collect-schema.md, "Health counters"). The app has no internet permission
 * and no store vitals, so a number in the share file is the only way a friend's phone can say that it crashes. Nothing here holds text: a name of [NAMES], a count,
 * the week (the counters' usual key). No stack text, no exception message, no device data, nothing from a field (they are counted from the process, the
 * system's exit record, the model's load marker and the memory rule, never from what was typed, so private fields cannot enter).
 *
 * Counters (`health.NAME`, per week like every counter; they are counted only while the collection switch is on):
 *  cold_start       the keyboard's process started (once per process, counted when the service is created)
 *  crash_java       an uncaught Java exception ended the process, seen at the next start (the crash handler leaves a line in a private file)
 *  crash_native     the system's exit record of an earlier process says "native crash" (Android 11 and later; none on older versions)
 *  oom              an uncaught OutOfMemoryError (also counted in crash_java), or the system's exit record says it killed the process for low memory (Android 11 and later)
 *  anr              the system's exit record says "application not responding" (Android 11 and later)
 *  load_unfinished  a start found the model's load marker left behind: the process died inside a model load (kill -9, native crash, out of memory)
 *  load_refused     the load guard gave up on the model: two unfinished loads and the one automatic retry did not return either; until the user retries
 *  load_backoff     a start had to wait before loading the model because the last load did not finish
 *  load_no_memory   the memory rule refused to load the model (not enough free memory); once per episode, not at every retry
 *  store_bad        an encrypted store file could not be read (bad header, or it decrypted but did not parse) and was set aside so that saving continues
 */
object HealthLog {
    val NAMES = listOf("cold_start", "crash_java", "crash_native", "oom", "anr", "load_unfinished", "load_refused", "load_backoff", "load_no_memory", "store_bad")
    private val NAME_SET = NAMES.toSet()

    internal const val PENDING = "vb_health_pending"
    internal const val MARK = "vb_health_mark"

    private fun dir(c: Context): File? = try { c.noBackupFilesDir } catch (_: Throwable) { null }

    /** the process dies: one line per name in a private file, to be counted at the next start (appending a few bytes: safe in a crash handler) */
    @Synchronized fun noteCrash(c: Context, e: Throwable) = noteCrashIn(dir(c), e)

    internal fun noteCrashIn(d: File?, e: Throwable) {
        var oom = false
        var t: Throwable? = e
        var depth = 0
        while (t != null && depth++ < 8) { if (t is OutOfMemoryError) oom = true; t = t.cause }
        append(d, if (oom) listOf("crash_java", "oom") else listOf("crash_java"))
    }

    /** an event of this process: counted at once when the collector is up, else left in the file for the next start */
    @Synchronized fun note(c: Context?, name: String) {
        if (name !in NAME_SET) return
        if (VbCollect.healthNote(name)) return
        if (c != null) append(dir(c), listOf(name))
    }

    private fun append(d: File?, names: List<String>) {
        if (d == null) return
        try { File(d, PENDING).appendText(names.joinToString("") { it + "\n" }) } catch (_: Throwable) {}
    }

    /**
     * At the start of the keyboard process (VbCollect.init): count what the last process left (the file; the system's exit records) and this start. [on]: the
     * collection switch; when it is off nothing is counted and what was left is dropped, so that nothing waits in a file. Returns the counts it handed to [count].
     */
    @Synchronized fun fold(c: Context, on: Boolean, count: (String, Long) -> Unit): Map<String, Long> =
        foldIn(dir(c), on, { exitCounts(it, System.currentTimeMillis()) { systemExitRecords(c) } }, count)

    internal fun foldIn(d: File?, on: Boolean, exits: (File?) -> Map<String, Long>, count: (String, Long) -> Unit): Map<String, Long> {
        val got = LinkedHashMap<String, Long>()
        val left = try { if (d != null) File(d, PENDING).takeIf { it.isFile }?.readLines().orEmpty() else emptyList() } catch (_: Throwable) { emptyList() }
        try { if (d != null) File(d, PENDING).delete() } catch (_: Throwable) {}
        if (on) {
            for (l in left) if (l in NAME_SET) got[l] = (got[l] ?: 0L) + 1
            for ((k, v) in exits(d)) got[k] = (got[k] ?: 0L) + v
            got["cold_start"] = (got["cold_start"] ?: 0L) + 1
            for ((k, v) in got) count(k, v)
        } else exits(d)   // keeps the mark moving: switching on later does not count the past
        return got
    }

    /**
     * The system's record of how this app's earlier processes ended (Android 11+): native crashes, ANRs, low-memory kills newer than the mark file. The first time
     * (no mark yet) nothing is counted and the mark is set to now: the history from before the counters existed is not ours.
     */
    internal fun exitCounts(d: File?, now: Long, records: () -> List<Pair<Int, Long>>): Map<String, Long> {
        val out = LinkedHashMap<String, Long>()
        if (d == null) return out
        try {
            val markFile = File(d, MARK)
            val mark = if (markFile.isFile) markFile.readText().trim().toLongOrNull() else null
            var newest = mark ?: now
            if (mark != null) for ((reason, time) in records()) {
                if (time <= mark) continue
                newest = maxOf(newest, time)
                val name = reasonName(reason) ?: continue
                out[name] = (out[name] ?: 0L) + 1
            }
            markFile.writeText(newest.toString())
        } catch (_: Throwable) {}
        return out
    }

    /** (reason, time) of the app's earlier processes' exits; empty before Android 11 */
    private fun systemExitRecords(c: Context): List<Pair<Int, Long>> {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
        return am.getHistoricalProcessExitReasons(c.packageName, 0, 0).map { it.reason to it.timestamp }
    }

    /** ApplicationExitInfo.REASON_*: ANR 6, CRASH_NATIVE 5, LOW_MEMORY 3 (the Java crash is counted from the handler's file, not from here: no double count) */
    internal fun reasonName(reason: Int): String? = when (reason) { 6 -> "anr"; 5 -> "crash_native"; 3 -> "oom"; else -> null }
}
