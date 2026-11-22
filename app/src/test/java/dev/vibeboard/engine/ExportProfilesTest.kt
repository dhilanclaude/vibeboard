// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine

import dev.vibeboard.collect.CollectCodec
import org.junit.Assume.assumeTrue
import java.io.File
import kotlin.test.Test

/** Lists the profiles of an export and how their key tables differ (path in VB_PROFILES_EXPORT; skipped without it). Prints no taps. */
class ExportProfilesTest {
    private val path: String? = System.getenv("VB_PROFILES_EXPORT") ?: System.getProperty("vb.profiles.export")

    @Test fun listProfiles() {
        assumeTrue("no export given (VB_PROFILES_EXPORT)", path != null)
        val stats = CollectCodec.fromGzip(File(path!!).readBytes(), { 0L }).stats
        val taps = HashMap<Int, Double>()
        for ((k, c) in stats.cells) taps.merge(k.profile, c.n, Double::plus)
        for ((id, p) in stats.profiles.withIndex()) {
            println("PROF $id: ${p.layout} ${p.widthPx}x${p.heightPx} pitch=${p.pitch} row=${p.rowHeight} landscape=${p.landscape} numberRow=${p.numberRow} oneHanded=${p.oneHanded} split=${p.split} floating=${p.floating} sig='${p.signature}' taps=${taps[id]?.toInt() ?: 0} keys=${stats.keyTables[id]?.size}")
        }
        val sorted = stats.keyTables.entries.sortedBy { it.key }
        for ((idx, entry) in sorted.withIndex()) {
            val (id, t) = entry
            if (idx == 0) continue
            val base = sorted[idx - 1]
            val a = base.value.associateBy { it.code }; val b = t.associateBy { it.code }
            val diff = (a.keys + b.keys).sorted().filter { c -> val x = a[c]; val y = b[c]; x == null || y == null || x.cx != y.cx || x.cy != y.cy || x.width != y.width || x.height != y.height }
            println("PROF table of ${base.key} vs $id differs in keys: ${diff.joinToString { c -> "$c ${a[c]?.let { "(${it.cx},${it.cy},${it.width}x${it.height})" } ?: "-"} -> ${b[c]?.let { "(${it.cx},${it.cy},${it.width}x${it.height})" } ?: "-"}" }}")
        }
    }
}
