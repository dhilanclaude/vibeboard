// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import java.io.File

/**
 * Switches for the responsiveness work on the key path (steps 2-5 of the load-performance change). Every step is ON by default; a test
 * (emulator rig, unit test) turns steps off to compare before and after on one build. Nothing here is a user setting and nothing is stored or exported.
 *
 * The file `vb_test_loadperf.txt` in the app's files directory holds `off=2,3` (step numbers to turn OFF; `off=all` turns all four off); it is read at the start of
 * a field and when the settings are refreshed (VbCollect.refreshConfig / start), so a change applies at the next field. Absent file = everything on.
 *   2 = fewer input-connection reads on the space and punctuation path (cache first, no duplicate read)
 *   3 = commit first: the space or mark is committed before suggestion updates, stray-join bookkeeping and learning, which are posted
 *   4 = thread priorities (input and decision threads raised, background work lowered)
 *   5 = Android performance hint session (API 31+) for the input and decision threads
 */
object LoadPerf {
    const val FILE = "vb_test_loadperf.txt"
    const val STEP_READS = 2
    const val STEP_ORDER = 3
    const val STEP_PRIORITY = 4
    const val STEP_HINTS = 5

    @Volatile private var offMask = 0

    /** whether step [step] (2..5) is on */
    @JvmStatic fun on(step: Int): Boolean = (offMask and (1 shl step)) == 0

    /** tests only */
    @JvmStatic fun setOffForTest(vararg steps: Int) { var m = 0; for (s in steps) m = m or (1 shl s); offMask = m }

    /** read the switch file (cheap: one small file, at field start only) */
    @JvmStatic fun apply(filesDir: File?) {
        var m = 0
        try {
            val f = if (filesDir == null) null else File(filesDir, FILE)
            if (f != null && f.isFile && f.length() in 1..200) {
                val t = f.readText().trim()
                if (t.startsWith("off=")) {
                    val v = t.substring(4).trim()
                    if (v == "all") m = (1 shl 2) or (1 shl 3) or (1 shl 4) or (1 shl 5)
                    else for (p in v.split(',')) { val s = p.trim().toIntOrNull(); if (s != null && s in 2..5) m = m or (1 shl s) }
                }
            }
        } catch (_: Throwable) {}
        offMask = m
    }
}
