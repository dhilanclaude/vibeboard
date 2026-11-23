// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.collect

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/*
 * The review screen of the correction log ("review my corrections"): what the user taught about an entry, and what the viewer computes from the
 * entries (who was right, the summary over a filter, the corrected outcome for the numbers-only export). Pure: no Android, no I/O; the actions
 * themselves are in dev.vibeboard.collect.ui.CorrTeach.
 *
 * A mark is one more line in the correction log's own encrypted file (a JSON object with "mark" instead of "typed"), written after the entry it is
 * about; the latest mark of an entry holds its whole state, so an undo is a new mark. Readers of format 1 skip it (no "typed").
 */

/**
 * What the user taught about one entry: [wrong] "this correction was wrong, never make it" (the pair typed -> committed is blocked); [label] what the
 * final word really is ([TaughtOutcome]: SHOULD another word [final], KEEP the typed string, RIGHT the logged final word, NONE nothing said);
 * [start] the position bucket a taught pair went into, [added] the corrections it added (an exact undo), [personal] the typed string was added to the
 * personal words by this mark (an undo removes it again).
 */
class CorrMark(val key: String, val wrong: Boolean = false, val label: Int = TaughtOutcome.NONE, val final: String? = null, val start: Boolean = false,
               val added: Double = 0.0, val personal: Boolean = false, val time: String = "") {
    val empty: Boolean get() = !wrong && label == TaughtOutcome.NONE

    fun toJson(): String = buildJsonObject {
        put("mark", key)
        put("wrong", wrong)
        put("label", label)
        if (final != null) put("final", final)
        put("pos", if (start) "start" else "mid")
        put("added", added)
        put("personal", personal)
        put("t", time)
    }.toString()

    fun copy(wrong: Boolean = this.wrong, label: Int = this.label, final: String? = this.final, start: Boolean = this.start, added: Double = this.added,
             personal: Boolean = this.personal, time: String = this.time) = CorrMark(key, wrong, label, final, start, added, personal, time)

    companion object {
        fun parse(o: JsonObject): CorrMark? {
            val key = (o["mark"] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            fun s(k: String) = (o[k] as? JsonPrimitive)?.takeIf { it.isString }?.content
            fun p(k: String) = (o[k] as? JsonPrimitive)?.content
            return CorrMark(key, p("wrong") == "true", p("label")?.toIntOrNull() ?: TaughtOutcome.NONE, s("final"), s("pos") == "start",
                p("added")?.toDoubleOrNull() ?: 0.0, p("personal") == "true", s("t") ?: "")
        }
    }
}

object CorrReview {
    /** One entry with what was taught about it. [finalWord]: the taught final word, else the logged one (null: not known). */
    class Item(val row: CorrRow, val mark: CorrMark?) {
        val finalWord: String? get() = mark?.final?.takeIf { mark.label != TaughtOutcome.NONE } ?: row.kept
        val taught: Boolean get() = mark != null && !mark.empty
    }

    /** the correctors compared in the viewer */
    enum class Who { HELIBOARD, DECODER, MODEL }

    private fun n(s: String?) = s?.let(CorrEntries::norm)

    /** The entries of the log's lines with their latest marks, newest first. Lines that are neither are skipped. */
    fun items(lines: List<String>): List<Item> {
        val rows = ArrayList<CorrRow>(lines.size)
        val marks = HashMap<String, CorrMark>()
        for (line in lines) {
            if (line.startsWith("{\"mark\"")) {
                try { CorrMark.parse(Json.parseToJsonElement(line) as JsonObject)?.let { marks[it.key] = it } } catch (_: Exception) {}
            } else CorrRow.parse(line)?.let { rows.add(it) }
        }
        return rows.asReversed().map { r -> Item(r, marks[r.key]) }
    }

    /** what [who] would have put in the text (the decoder defers to the keyboard where it does not decide, the model to the decoder) */
    fun outputOf(r: CorrRow, who: Who): String? = when (who) {
        Who.HELIBOARD -> r.heliboard
        Who.DECODER -> r.dec
        Who.MODEL -> r.decM
    }

    /** whether [who] gave the final word; null when either is unknown */
    fun matches(i: Item, who: Who): Boolean? {
        val f = n(i.finalWord) ?: return null
        val o = n(outputOf(i.row, who)) ?: return null
        return o == f
    }

    /** Over the entries shown: how many, how many with a known final word, how often each corrector gave it, how often it was the only one. */
    class Summary(val entries: Int, val judged: Int, val matched: IntArray, val alone: IntArray, val taught: Int)

    fun summary(items: List<Item>): Summary {
        val matched = IntArray(3); val alone = IntArray(3)
        var judged = 0; var taught = 0
        for (i in items) {
            if (i.taught) taught++
            if (i.finalWord == null) continue
            judged++
            val m = Who.values().map { matches(i, it) == true }
            for (k in 0..2) if (m[k]) matched[k]++
            if (m.count { it } == 1) alone[m.indexOf(true)]++
        }
        return Summary(items.size, judged, matched, alone, taught)
    }

    /** The words offered as one-tap answers to "it should have been …": what the correctors, the strip and the user produced, without the typed string. */
    fun choices(i: Item): List<String> {
        val r = i.row
        val all = listOfNotNull(r.kept, r.committed, r.heliboard, r.decoder, r.decoderModel, r.learnedWord) + r.cands.map { it.first }
        val seen = HashSet<String>(); seen.add(n(r.typed)!!)
        return all.filter { it.isNotBlank() && seen.add(n(it)!!) }.take(6)
    }

    /**
     * The corrected outcome of the entry's word event for the numbers-only export (TuningEvent.taught, [TaughtOutcome]); null when nothing is taught.
     */
    fun taughtOutcome(r: CorrRow, m: CorrMark?): IntArray? {
        if (m == null || m.empty) return null
        val blocked = if (m.wrong) 1 else 0
        val f = n(m.final)
        if (m.label == TaughtOutcome.NONE || f == null) return intArrayOf(TaughtOutcome.NONE, -1, -1, -2, blocked)
        val finalIsTyped = if (f == n(r.typed)) 1 else 0
        val committedIsFinal = when { r.committed == null -> -1; n(r.committed) == f -> 1; else -> 0 }
        val index = when {
            !r.decoderRan -> -3
            finalIsTyped == 1 -> r.lit
            else -> r.cands.firstOrNull { n(it.first) == f }?.second ?: -1
        }
        return intArrayOf(m.label, finalIsTyped, committedIsFinal, index, blocked)
    }

    /**
     * The lines of the file export ("Export to file"), oldest first: every entry, with a "taught" object where the user taught something
     * ({"wrong", "label", "final"}); the marks themselves are not written. Returns the lines and the number of taught entries.
     */
    fun exportLines(lines: List<String>): kotlin.Pair<List<String>, Int> {
        val items = items(lines).asReversed()
        val out = ArrayList<String>(items.size)
        var taught = 0
        val byKey = HashMap<String, CorrMark>()
        for (i in items) i.mark?.let { byKey[i.row.key] = it }
        for (line in lines) {
            if (line.startsWith("{\"mark\"")) continue
            val r = CorrRow.parse(line) ?: continue
            val m = byKey[r.key]
            if (m == null || m.empty) { out.add(line); continue }
            taught++
            val o = try { Json.parseToJsonElement(line) as JsonObject } catch (_: Exception) { out.add(line); continue }
            out.add(JsonObject(o + ("taught" to buildJsonObject {
                put("wrong", m.wrong)
                put("label", when (m.label) { TaughtOutcome.SHOULD -> "should_have_been"; TaughtOutcome.KEEP -> "keep_as_typed"; TaughtOutcome.RIGHT -> "final_was_right"; else -> "none" })
                if (m.label != TaughtOutcome.NONE && m.final != null) put("final", m.final)
            })).toString())
        }
        return out to taught
    }

    /** entries in [lines] (marks not counted) */
    fun entryCount(lines: List<String>) = lines.count { !it.startsWith("{\"mark\"") }
}
