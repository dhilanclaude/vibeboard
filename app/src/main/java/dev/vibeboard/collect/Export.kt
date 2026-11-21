// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.double
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.float
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long

/** Everything that is collected. Also what is stored on disk (as the same JSON as the export, without device information). */
class CollectData(
    val stats: StatsStore,
    val timing: TimingLog,
    val tuning: TuningLog,
) {
    fun merge(o: CollectData) { stats.merge(o.stats); timing.merge(o.timing); tuning.merge(o.tuning) }
    /** Adds data that was stored earlier than everything in this object. */
    fun mergeOlder(o: CollectData) { stats.merge(o.stats); timing.merge(o.timing, older = true); tuning.merge(o.tuning, older = true) }
    fun changeCount() = stats.changes + timing.changes + tuning.changes
    fun clear() { stats.clear(); timing.clear(); tuning.clear() }
    fun isEmpty() = stats.isEmpty() && timing.isEmpty() && tuning.isEmpty()
}

/**
 * JSON encoding of [CollectData]; the schema is documented in docs/vibeboard-collect-schema.md. Rows are arrays of
 * numbers (booleans as 0/1) whose column names are listed in the same file under "fields". Version 1.
 */
object CollectCodec {
    const val SCHEMA = 1
    private val json = Json { encodeDefaults = true }

    val CELL_FIELDS = listOf("n", "sum_dx", "sum_dy", "sum_dxdx", "sum_dydy", "sum_dxdy",
        "n_m", "m_sum_dx", "m_sum_dy", "m_sum_dxdx", "m_sum_dydy", "m_sum_dxdy",
        "sum_mx", "sum_my", "sum_mxmx", "sum_mymy", "sum_mxmy", "sum_mxdx", "sum_mxdy", "sum_mydx", "sum_mydy", "far")
    val SAMPLE_FIELDS = listOf("profile", "tier", "target", "pressed", "dx_100", "dy_100", "ctx", "interval_prev_ms",
        "interval_same_ms", "duration_ms", "prev_same_key", "prev_same_dx_100", "prev_same_dy_100", "prev_key",
        "major_100", "minor_100", "orientation_100", "swapped", "position", "length_class")
    val TUNING_FIELDS = listOf("day", "field_class", "typed_length", "chosen_index", "commit_kind", "autocorrected",
        "undone", "fixed_later", "stage_ms", "candidates")
    val CANDIDATE_FIELDS = listOf("score", "source_kind", "shown_slot", "length", "edit_distance", "same_as_typed",
        "lm_first_token_logprob", "lm_whole_word_logprob", "lm_token_count")

    private fun num(v: Number) = JsonPrimitive(v)
    private fun b(v: Boolean) = JsonPrimitive(if (v) 1 else 0)
    private fun arr(vararg v: JsonElement) = JsonArray(v.toList())
    private fun nums(vararg v: Number) = JsonArray(v.map { JsonPrimitive(it) })
    private fun strs(v: List<String>) = JsonArray(v.map { JsonPrimitive(it) })

    fun toText(data: CollectData, meta: Map<String, String> = emptyMap()): String = json.encodeToString(JsonElement.serializer(), toJson(data, meta))

    fun toJson(data: CollectData, meta: Map<String, String> = emptyMap()): JsonObject {
        val s = data.stats
        return synchronized(s) {
            val keyCodes = sortedSetOf<Int>()
            val cellRows = s.cells.entries.sortedWith(compareBy({ it.key.week }, { it.key.profile }, { it.key.tier.ordinal }, { it.key.target }, { it.key.ctx.ordinal }, { it.key.speed })).map { (k, c) ->
                keyCodes.add(k.target)
                JsonArray(listOf<JsonElement>(num(k.profile), num(k.week), num(k.tier.ordinal), num(k.target), num(k.ctx.ordinal), num(k.speed)) + c.v.map { JsonPrimitive(it) })
            }
            val confRows = s.confusion.entries.sortedWith(compareBy({ it.key.week }, { it.key.profile }, { it.key.tier.ordinal }, { it.key.target }, { it.key.pressed })).map { (k, n) ->
                keyCodes.add(k.target); keyCodes.add(k.pressed)
                nums(k.profile, k.week, k.tier.ordinal, k.target, k.pressed, n)
            }
            val raceRows = s.race.entries.sortedWith(compareBy({ it.key.week }, { it.key.profile }, { it.key.tier.ordinal }, { it.key.gapBin }, { it.key.cross }, { it.key.rollover }, { it.key.travelBin }, { it.key.swapped })).map { (k, n) ->
                nums(k.profile, k.week, k.tier.ordinal, k.gapBin, if (k.cross) 1 else 0, if (k.rollover) 1 else 0, k.travelBin, if (k.swapped) 1 else 0, n)
            }
            val counterRows = s.counters.entries.sortedWith(compareBy({ it.key.week }, { it.key.name })).map { (k, n) -> arr(num(k.week), JsonPrimitive(k.name), num(n)) }
            val hists = s.hists.entries.sortedWith(compareBy({ it.key.name }, { it.key.profile }, { it.key.side })).map { (k, h) ->
                val spec = HistSpecs.byName(k.name)
                JsonObject(mapOf(
                    "profile" to num(k.profile), "name" to JsonPrimitive(k.name), "side" to num(k.side),
                    "lo" to num(spec?.lo ?: 0.0), "width" to num(spec?.width ?: 1.0), "zero_bin" to b(spec?.zeroBin ?: false),
                    "bins" to JsonArray(h.map { JsonPrimitive(it) })))
            }
            val sampleRows = s.sample.map { t ->
                keyCodes.add(t.target); keyCodes.add(t.pressed); if (t.prevSameKey != 0) keyCodes.add(t.prevSameKey); if (t.prevKey != 0) keyCodes.add(t.prevKey)
                nums(t.profile, t.tier, t.target, t.pressed, t.dx100, t.dy100, t.ctx, t.intervalPrevMs, t.intervalSameMs, t.durationMs,
                    t.prevSameKey, t.prevSameDx100, t.prevSameDy100, t.prevKey, t.major100, t.minor100, t.orientation100,
                    if (t.swapped) 1 else 0, t.pos, t.lenClass)
            }
            val profiles = s.profiles.mapIndexed { i, p ->
                JsonObject(mapOf(
                    "id" to num(i), "landscape" to b(p.landscape), "width_px" to num(p.widthPx), "height_px" to num(p.heightPx),
                    "pitch_px" to num(p.pitch), "row_height_px" to num(p.rowHeight), "layout" to JsonPrimitive(p.layout),
                    "one_handed" to num(p.oneHanded), "split" to b(p.split), "floating" to b(p.floating), "number_row" to b(p.numberRow)))
            }
            val touch = JsonObject(mapOf(
                "cell_fields" to strs(CELL_FIELDS),
                "cells" to JsonArray(cellRows),
                "confusion" to JsonArray(confRows),
                "race" to JsonObject(mapOf("gap_edges_ms" to JsonArray(StatsStore.GAP_EDGES_MS.map { JsonPrimitive(it) }), "rows" to JsonArray(raceRows))),
                "counters" to JsonArray(counterRows),
                "histograms" to JsonArray(hists),
                "sample" to JsonObject(mapOf("seen" to num(s.sampleSeen), "fields" to strs(SAMPLE_FIELDS), "rows" to JsonArray(sampleRows))),
            ))
            val keys = JsonObject(keyCodes.associate { it.toString() to JsonPrimitive(Keys.name(it)) })
            val out = LinkedHashMap<String, JsonElement>()
            out["schema"] = num(SCHEMA)
            out["kind"] = JsonPrimitive("vibeboard-collect")
            for ((k, v) in meta) out[k] = JsonPrimitive(v)
            out["keys"] = keys
            out["profiles"] = JsonArray(profiles)
            out["touch"] = touch
            out["tuning"] = tuningJson(data.tuning)
            out["timing"] = timingJson(data.timing)
            JsonObject(out)
        }
    }

    private fun tuningJson(t: TuningLog): JsonObject {
        val events = t.ring.toList().map { e ->
            val o = e.outcome
            JsonArray(listOf<JsonElement>(
                num(e.day), num(e.fieldClass), num(e.typedLength), num(o.chosenIndex), num(o.commitKind), b(o.autocorrected), b(o.undone), b(o.fixedLater),
                JsonArray(o.stageMs.map { arr(JsonPrimitive(it.first), num(it.second)) }),
                JsonArray(e.candidates.map { c ->
                    arr(num(c.score), num(c.sourceKind), num(c.shownSlot), num(c.length), num(c.editDistance), b(c.sameAsTyped),
                        c.lmFirstTokenLogprob?.let { JsonPrimitive(it) } ?: JsonNull,
                        c.lmWholeWordLogprob?.let { JsonPrimitive(it) } ?: JsonNull,
                        c.lmTokenCount?.let { JsonPrimitive(it) } ?: JsonNull)
                })))
        }
        return JsonObject(mapOf("fields" to strs(TUNING_FIELDS), "candidate_fields" to strs(CANDIDATE_FIELDS), "events" to JsonArray(events)))
    }

    private fun timingJson(t: TimingLog): JsonObject = synchronized(t) {
        val stages = JsonObject(t.stages.entries.sortedBy { it.key }.associate { (k, s) ->
            k to JsonObject(mapOf("count" to num(s.count), "sum_ms" to num(s.sumMs), "sum_n" to num(s.sumN), "bins" to JsonArray(s.bins.map { JsonPrimitive(it) })))
        })
        val ring = t.ring.toList().map { arr(num(it.day), JsonPrimitive(it.stage), num(it.ms), num(it.n)) }
        JsonObject(mapOf("bin_min_ms" to num(StageStats.MIN_MS), "bins_per_octave" to num(4), "stages" to stages, "ring_fields" to strs(listOf("day", "stage", "ms", "n")), "ring" to JsonArray(ring)))
    }

    // ---- reading

    /** Parses a document written by [toJson]; throws on a newer schema or malformed input. */
    fun fromText(text: String, day: () -> Long): CollectData = fromJson(json.parseToJsonElement(text).jsonObject, day)

    fun fromJson(o: JsonObject, day: () -> Long): CollectData {
        val schema = o["schema"]?.jsonPrimitive?.int ?: throw IllegalArgumentException("no schema")
        require(schema in 1..SCHEMA) { "unsupported schema $schema" }
        val stats = StatsStore()
        val prof = o["profiles"]!!.jsonArray
        for (p in prof) {
            val po = p.jsonObject
            stats.profileId(Profile(po.i("landscape") == 1, po.i("width_px"), po.i("height_px"), po["pitch_px"]!!.jsonPrimitive.float,
                po["row_height_px"]!!.jsonPrimitive.float, po["layout"]!!.jsonPrimitive.content, po.i("one_handed"), po.i("split") == 1,
                po.i("floating") == 1, po.i("number_row") == 1))
        }
        val t = o["touch"]!!.jsonObject
        for (r in t["cells"]!!.jsonArray) {
            val a = r.jsonArray
            val cell = TouchCell()
            for (i in 0 until TouchCell.SIZE) cell.v[i] = a[6 + i].jsonPrimitive.double
            stats.cells[CellKey(a[0].jsonPrimitive.int, a[1].jsonPrimitive.int, Tier.values()[a[2].jsonPrimitive.int], a[3].jsonPrimitive.int,
                Ctx.values()[a[4].jsonPrimitive.int], a[5].jsonPrimitive.int)] = cell
        }
        for (r in t["confusion"]!!.jsonArray) {
            val a = r.jsonArray
            stats.confusion[ConfusionKey(a[0].jsonPrimitive.int, a[1].jsonPrimitive.int, Tier.values()[a[2].jsonPrimitive.int], a[3].jsonPrimitive.int, a[4].jsonPrimitive.int)] = a[5].jsonPrimitive.long
        }
        for (r in t["race"]!!.jsonObject["rows"]!!.jsonArray) {
            val a = r.jsonArray
            stats.race[RaceKey(a[0].jsonPrimitive.int, a[1].jsonPrimitive.int, Tier.values()[a[2].jsonPrimitive.int], a[3].jsonPrimitive.int,
                a[4].jsonPrimitive.int == 1, a[5].jsonPrimitive.int == 1, a[6].jsonPrimitive.int, a[7].jsonPrimitive.int == 1)] = a[8].jsonPrimitive.long
        }
        for (r in t["counters"]!!.jsonArray) {
            val a = r.jsonArray
            stats.counters[CounterKey(a[0].jsonPrimitive.int, a[1].jsonPrimitive.content)] = a[2].jsonPrimitive.long
        }
        for (h in t["histograms"]!!.jsonArray) {
            val ho = h.jsonObject
            stats.hists[HistKey(ho.i("profile"), ho["name"]!!.jsonPrimitive.content, ho.i("side"))] = LongArray(ho["bins"]!!.jsonArray.size) { ho["bins"]!!.jsonArray[it].jsonPrimitive.long }
        }
        val sm = t["sample"]!!.jsonObject
        for (r in sm["rows"]!!.jsonArray) {
            val a = r.jsonArray.map { it.jsonPrimitive.int }
            stats.sample.add(TapSample(a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7], a[8], a[9], a[10], a[11], a[12], a[13], a[14], a[15], a[16], a[17] == 1, a[18], a[19]))
        }
        stats.restoreSampleSeen(sm["seen"]!!.jsonPrimitive.long)

        val tuning = TuningLog(day)
        for (e in o["tuning"]!!.jsonObject["events"]!!.jsonArray) {
            val a = e.jsonArray
            val stage = a[8].jsonArray.map { it.jsonArray[0].jsonPrimitive.content to it.jsonArray[1].jsonPrimitive.float }
            val outcome = TuningOutcome(a[3].jsonPrimitive.int, a[4].jsonPrimitive.int, a[5].jsonPrimitive.int == 1, a[6].jsonPrimitive.int == 1, a[7].jsonPrimitive.int == 1, stage)
            val cands = a[9].jsonArray.map { c ->
                val x = c.jsonArray
                TuningCandidate(x[0].jsonPrimitive.int, x[1].jsonPrimitive.int, x[2].jsonPrimitive.int, x[3].jsonPrimitive.int, x[4].jsonPrimitive.int, x[5].jsonPrimitive.int == 1,
                    x[6].takeIf { it !is JsonNull }?.jsonPrimitive?.float, x[7].takeIf { it !is JsonNull }?.jsonPrimitive?.float, x[8].takeIf { it !is JsonNull }?.jsonPrimitive?.int)
            }
            tuning.ring.add(TuningEvent(a[0].jsonPrimitive.long, a[1].jsonPrimitive.int, a[2].jsonPrimitive.int, cands, outcome))
        }

        val timing = TimingLog(day)
        val tj = o["timing"]!!.jsonObject
        for ((k, v) in tj["stages"]!!.jsonObject) {
            val so = v.jsonObject
            val s = StageStats()
            s.count = so["count"]!!.jsonPrimitive.long; s.sumMs = so["sum_ms"]!!.jsonPrimitive.double; s.sumN = so["sum_n"]!!.jsonPrimitive.long
            val bins = so["bins"]!!.jsonArray
            for (i in 0 until minOf(bins.size, s.bins.size)) s.bins[i] = bins[i].jsonPrimitive.long
            timing.stages[k] = s
        }
        for (e in tj["ring"]!!.jsonArray) {
            val a = e.jsonArray
            timing.ring.add(TimingEvent(a[0].jsonPrimitive.long, a[1].jsonPrimitive.content, a[2].jsonPrimitive.float, a[3].jsonPrimitive.int))
        }
        return CollectData(stats, timing, tuning)
    }

    private fun JsonObject.i(name: String) = this[name]!!.jsonPrimitive.int
}
