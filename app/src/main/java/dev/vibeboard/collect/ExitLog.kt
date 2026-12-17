// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import java.io.File
import java.util.TimeZone

/**
 * Exit records by build: which versionCode a crash, an ANR or a kill happened on, as plain counters (docs/vibeboard-collect-schema.md, "Exit counters").
 * The weekly health counters ([HealthLog]) say how many crashes there were but not on which build; this says it. Numbers only, approved as evaluation counters:
 * no stack text, no trace, no description, no process state blob, no process name, no pid; the only things read from the system's record are its reason, its
 * status (the signal number of a native crash), its importance (foreground or not) and its time.
 *
 * Once per process start (VbCollect.scheduleLoad, on the collector's executor, never the main thread), the system's exit records of the own package (Android 11 and
 * later, ActivityManager.getHistoricalProcessExitReasons, at most the last [MAX]) that are newer than the last processed time are counted, one counter each:
 *
 *   exit.REASON.vNNN[.sigS].(fg|bg)[.dDAY]
 *
 *  REASON  crash_native | crash_java | anr | low_memory | other (every other reason: the app's own exit, an update, the user stopping it, a signal, ...)
 *  vNNN    the versionCode the process ran (0: older than the first start with this code, so unknown)
 *  sigS    native crashes only: the signal number the system reports (11 = SIGSEGV, 6 = SIGABRT, ...), 0 when it reports none
 *  fg|bg   the process was in the foreground (importance foreground, foreground service or visible) or not
 *  dDAY    crash_native, crash_java and anr only (rare, so the key count stays small): the local day number of the exit (days since 1970-01-01, the same as the export's days)
 * The counter is kept in the week of the exit, like every counter. They are in the normal (full) export only, never on the share allowlist.
 *
 * The versionCode of a record: the system's record has none, so a small private file (no-backup folder) holds the last processed time and the first-seen time of
 * each of the last [MAX] codes (the app's install time when a code first starts); a record belongs to the newest code first seen before it.
 */
object ExitLog {
    const val MAX = 16
    internal const val FILE = "vb_exit_state"
    private val KEY = Regex("exit\\.(crash_native|crash_java|anr|low_memory|other)\\.v\\d{1,9}(\\.sig\\d{1,2})?\\.(fg|bg)(\\.d\\d{1,6})?")

    /** what is read from one record of the system: numbers only */
    class Exit(val reason: Int, val status: Int, val importance: Int, val time: Long)

    /** ApplicationExitInfo.REASON_*: CRASH 4 (Java), CRASH_NATIVE 5, ANR 6, LOW_MEMORY 3; everything else is "other" */
    internal fun reasonName(reason: Int): String = when (reason) { 5 -> "crash_native"; 4 -> "crash_java"; 6 -> "anr"; 3 -> "low_memory"; else -> "other" }

    /** RunningAppProcessInfo.IMPORTANCE_FOREGROUND 100, FOREGROUND_SERVICE 125, VISIBLE 200; larger is less important (perceptible 230, service 300, cached 400) */
    internal fun isForeground(importance: Int): Boolean = importance in 1..200

    internal fun isKey(name: String): Boolean = name.length <= 60 && KEY.matches(name)

    internal fun keyOf(e: Exit, vc: Int, day: Long): String {
        val r = reasonName(e.reason)
        val sb = StringBuilder("exit.").append(r).append(".v").append(vc)
        if (r == "crash_native") sb.append(".sig").append(if (e.status in 1..64) e.status else 0)
        sb.append(if (isForeground(e.importance)) ".fg" else ".bg")
        if (r == "crash_native" || r == "crash_java" || r == "anr") sb.append(".d").append(day)
        return sb.toString()
    }

    /** the file: the newest processed time, then one "versionCode,firstSeenMillis" line per code (oldest first) */
    internal class State(val mark: Long?, val versions: List<Pair<Int, Long>>)

    internal fun readState(f: File): State {
        var mark: Long? = null
        val v = ArrayList<Pair<Int, Long>>()
        try {
            if (f.isFile) f.readLines().forEachIndexed { i, l ->
                if (i == 0) mark = l.trim().toLongOrNull()
                else { val p = l.trim().split(','); val a = p.getOrNull(0)?.toIntOrNull(); val b = p.getOrNull(1)?.toLongOrNull(); if (a != null && b != null) v.add(a to b) }
            }
        } catch (_: Throwable) {}
        return State(mark, v)
    }

    internal fun writeState(f: File, s: State) {
        val text = StringBuilder().append(s.mark ?: 0L).append('\n')
        for ((a, b) in s.versions) text.append(a).append(',').append(b).append('\n')
        AtomicFiles.writeText(f, text.toString())
    }

    /** the code a record of time [t] ran: the newest one first seen at or before [t]; 0 when none (the record is older than the first one the file knows) */
    internal fun versionAt(versions: List<Pair<Int, Long>>, t: Long): Int = versions.lastOrNull { it.second <= t }?.first ?: 0

    /**
     * At a process start. [on]: the collection switch; when it is off nothing is counted, but the mark moves (switching on later does not count the past).
     * [installTime]: when this app version was installed (PackageInfo.lastUpdateTime), 0 when unknown. [count] gets (week, key) once per new record.
     * Returns the keys counted (also once per record). The first run (no mark yet) counts the records that exist: the system keeps only the last few.
     */
    internal fun foldIn(d: File?, on: Boolean, vc: Int, installTime: Long, now: Long, dayOf: (Long) -> Long, records: () -> List<Exit>, count: (Int, String) -> Unit): List<String> {
        val out = ArrayList<String>()
        if (d == null) return out
        try {
            val f = File(d, FILE)
            val st = readState(f)
            var versions = st.versions
            if (versions.lastOrNull()?.first != vc) {
                val since = maxOf(if (installTime > 0) installTime else now, versions.lastOrNull()?.second ?: 0L)
                versions = (versions + (vc to since)).takeLast(MAX)
            }
            val mark = st.mark
            var newest = mark ?: 0L
            for (e in records().sortedBy { it.time }.takeLast(MAX)) {
                if (mark != null && e.time <= mark) continue
                newest = maxOf(newest, e.time)
                if (!on) continue
                val day = dayOf(e.time)
                val key = keyOf(e, versionAt(versions, e.time), day)
                count(IsoWeek.of(day), key)
                out.add(key)
            }
            writeState(f, State(newest, versions))
        } catch (_: Throwable) {}
        return out
    }

    /** the system's records of the own package, at most the last [MAX]; empty before Android 11 or when the system refuses */
    private fun systemRecords(c: Context): List<Exit> {
        if (Build.VERSION.SDK_INT < 30) return emptyList()
        return try {
            val am = c.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager
            am.getHistoricalProcessExitReasons(c.packageName, 0, MAX).map { Exit(it.reason, it.status, it.importance, it.timestamp) }
        } catch (_: Throwable) { emptyList() }
    }

    private fun installTime(c: Context): Long = try { c.packageManager.getPackageInfo(c.packageName, 0).lastUpdateTime } catch (_: Throwable) { 0L }

    private fun localDay(t: Long): Long = (t + TimeZone.getDefault().getOffset(t)) / 86_400_000L

    /** once per process (VbCollect.scheduleLoad, off the main thread). Returns the counters made. */
    @Synchronized fun fold(c: Context, on: Boolean, count: (Int, String) -> Unit): List<String> {
        val d = try { c.noBackupFilesDir } catch (_: Throwable) { null }
        val now = System.currentTimeMillis()
        return foldIn(d, on, BuildMark.versionCode, installTime(c), now, ::localDay, { systemRecords(c) }, count)
    }
}
