// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File
import java.util.zip.GZIPInputStream
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

class ExportProfile(val id: Int, val widthPx: Double, val pitch: Double, val rowHeight: Double, val signature: String, val keyTable: List<List<Double>>) {
    fun geometry(): KeyboardGeometry = KeyboardGeometry.fromKeyTable(widthPx, pitch, keyTable)
    fun key(code: Int): List<Double>? = keyTable.firstOrNull { it[0].toInt() == code }
}

/** One labelled tap of the export's uniform sample; dx, dy in P from the centre of the TARGET key. */
class TapRow(val profile: Int, val tier: Int, val target: Int, val pressed: Int, val dx: Double, val dy: Double)

/** Aggregated statistics cell (summed over weeks); only the first six sums are kept. */
class CellRow(val profile: Int, val tier: Int, val target: Int, val sums: KeySums)

/** The parts of a collect export (docs/vibeboard-collect-schema.md, schema 2) the decoder work needs. Private data: read from a path, never copied. */
class ExportData(
    val profiles: List<ExportProfile>,
    val cells: List<CellRow>,
    val sample: List<TapRow>,
    val spaceSample: List<TapRow>,
    val counters: Map<String, Double>,
) {
    /** The profile with a key table that has the most taps in its cells. */
    fun referenceProfile(): ExportProfile {
        val n = HashMap<Int, Double>()
        for (c in cells) n[c.profile] = (n[c.profile] ?: 0.0) + c.sums.n
        return profiles.filter { it.keyTable.isNotEmpty() }.maxByOrNull { n[it.id] ?: 0.0 } ?: error("no profile with a key table")
    }

    /**
     * Profiles whose letter keys (and, with [requireSpace], space bar) sit where the reference's do, so that their offsets are comparable.
     * Profiles stored before the key table existed (empty table) are taken if their width, pitch and row height equal the reference's
     * (they are the same phone layout; their space bar position is not known, so [requireSpace] excludes them).
     */
    fun profilesLike(ref: ExportProfile, requireSpace: Boolean = false): Set<Int> {
        fun same(a: ExportProfile, code: Int): Boolean {
            val x = a.key(code); val y = ref.key(code)
            return x != null && y != null && (1..4).all { Math.abs(x[it] - y[it]) <= 1.0 }
        }
        val codes = ('a'.code..'z'.code).toList() + (if (requireSpace) listOf(32) else emptyList())
        return profiles.filter {
            if (it.keyTable.isEmpty()) !requireSpace && it.widthPx == ref.widthPx && it.pitch == ref.pitch && it.rowHeight == ref.rowHeight
            else codes.all { c -> same(it, c) }
        }.map { it.id }.toSet()
    }

    /** Offset sums per target key for fitting the model of the reference geometry: all comparable profiles, the space bar from those with the same bar. */
    fun modelSums(ref: ExportProfile): Map<Int, KeySums> {
        val m = HashMap(sumsByTarget(profilesLike(ref)))
        sumsByTarget(profilesLike(ref, true))[32]?.let { m[32] = it }
        return m
    }

    fun sumsByTarget(profileIds: Set<Int>? = null, tiers: Set<Int>? = null): Map<Int, KeySums> {
        val out = HashMap<Int, KeySums>()
        for (c in cells) {
            if (profileIds != null && c.profile !in profileIds) continue
            if (tiers != null && c.tier !in tiers) continue
            out.getOrPut(c.target) { KeySums() }.add(c.sums)
        }
        return out
    }

    fun sampleSums(rows: List<TapRow>): Map<Int, KeySums> {
        val out = HashMap<Int, KeySums>()
        for (r in rows) out.getOrPut(r.target) { KeySums() }.addTap(r.dx, r.dy)
        return out
    }

    fun counter(name: String) = counters[name] ?: 0.0
}

object ExportReader {
    fun read(path: String): ExportData {
        val f = File(path)
        val text = (if (path.endsWith(".gz")) GZIPInputStream(f.inputStream()) else f.inputStream()).use { String(it.readBytes(), Charsets.UTF_8) }
        return parse(Json.parseToJsonElement(text).jsonObject)
    }

    private fun JsonElement.d(): Double = jsonPrimitive.doubleOrNull ?: 0.0
    private fun JsonElement.rows(): List<List<Double>> = jsonArray.map { r -> r.jsonArray.map { it.d() } }

    fun parse(root: JsonObject): ExportData {
        val profiles = root["profiles"]!!.jsonArray.map { p ->
            val o = p.jsonObject
            ExportProfile(o["id"]!!.d().toInt(), o["width_px"]!!.d(), o["pitch_px"]!!.d(), o["row_height_px"]!!.d(),
                o["signature"]?.jsonPrimitive?.content ?: "", o["key_table"]?.rows() ?: emptyList())
        }
        val touch = root["touch"]!!.jsonObject
        val cells = touch["cells"]!!.rows().map { r ->
            // [profile, week, tier, target, ctx, speed, n, sum_dx, sum_dy, sum_dxdx, sum_dydy, sum_dxdy, ...]
            CellRow(r[0].toInt(), r[2].toInt(), r[3].toInt(), KeySums(r[6], r[7], r[8], r[9], r[10], r[11]))
        }
        fun tapRows(sampleObj: JsonObject?): List<TapRow> {
            if (sampleObj == null) return emptyList()
            val fields = sampleObj["fields"]!!.jsonArray.map { it.jsonPrimitive.content }
            val ip = fields.indexOf("profile"); val it = fields.indexOf("tier"); val tg = fields.indexOf("target")
            val pr = fields.indexOf("pressed"); val dx = fields.indexOf("dx_100"); val dy = fields.indexOf("dy_100")
            return sampleObj["rows"]!!.rows().map { r -> TapRow(r[ip].toInt(), r[it].toInt(), r[tg].toInt(), r[pr].toInt(), r[dx] / 100.0, r[dy] / 100.0) }
        }
        val counters = HashMap<String, Double>()
        for (r in touch["counters"]!!.jsonArray) {
            val a = r.jsonArray
            val name = a[1].jsonPrimitive.content
            counters[name] = (counters[name] ?: 0.0) + a[2].d()
        }
        return ExportData(profiles, cells, tapRows(touch["sample"]?.jsonObject), tapRows(touch["sample_space"]?.jsonObject), counters)
    }
}
