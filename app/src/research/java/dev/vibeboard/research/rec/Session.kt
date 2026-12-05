// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.research.rec

import java.io.Writer

/**
 * One recorded typing-test session, in memory (research build only): the text side (phrases, every change of the test field with its time, cursor moves) and the touch
 * side (every touch event, the key decisions with their candidates, the word decisions, suggestions, Backspaces and reverts, the key geometry), all on ONE clock: the
 * device's uptime in milliseconds (the clock of `MotionEvent.eventTime`), written relative to the start of the session. The file format is documented in
 * docs/vibeboard-research-session.md; [writeJson] is the only writer.
 *
 * COMPLETE storage: the text is public test phrases, so the target, every intermediate text of the field and the words the keyboard decided on are kept as they are.
 * Thread-safe: the keyboard's touch, decoder and main threads add to it.
 */
class RecordedSession(val number: Int, val startUptimeMs: Long) {
    class Keyboard(val t: Long, val id: String, val width: Int, val height: Int, val padLeft: Int, val padTop: Int, val keys: List<DoubleArray>, val labels: List<String>, val core: Double)
    class KeyDecision(val t: Long, val x: Int, val y: Int, val printed: Int, val stock: Int, val decided: Int, val mode: String, val candidates: List<DoubleArray>, val note: String = "")
    class Ranked(val text: String, val score: Double, val touch: Double, val lm: Double, val literal: Boolean, val words: Int)
    class WordDecision(val t: Long, val typed: String, val literal: String, val output: String, val ranked: List<Ranked>, val status: Int, val cascadeOutput: String?,
                       val modelAsked: Boolean, val modelAnswered: Boolean, val modelTimedOut: Boolean, val waitedMs: Double, val modelMs: Double, val modelStrings: List<String>, val modelScores: List<Double>)
    class TextEvent(val t: Long, val kind: Int, val before: String, val after: String, val selStart: Int, val selEnd: Int)
    class Phrase(val index: Int, val phraseId: Int, val target: String, val tStart: Long) {
        var tEnd = -1L; var skipped = false; var finalText = ""
        val text = ArrayList<TextEvent>()
    }

    private val lock = Any()
    var buildName = ""; var buildCode = 0; var buildType = ""
    var screenW = 0; var screenH = 0; var density = 0f
    var keyTargetMode = ""
    var settingsJson = "{}"
    var phraseSet = 0
    val keyboards = ArrayList<Keyboard>()
    val touch = ArrayList<DoubleArray>()
    val keyDecisions = ArrayList<KeyDecision>()
    val wordDecisions = ArrayList<WordDecision>()
    val suggestions = ArrayList<Pair<Long, List<String>>>()
    val picks = ArrayList<Triple<Long, String, Int>>()
    val backspaces = ArrayList<DoubleArray>()
    val reverts = ArrayList<Triple<Long, String, String>>()
    val phrases = ArrayList<Phrase>()

    fun <T> sync(f: () -> T): T = synchronized(lock) { f() }

    /** the phrase now on show (null before the first and after the last) */
    val current: Phrase? get() = synchronized(lock) { phrases.lastOrNull()?.takeIf { it.tEnd < 0 } }

    companion object {
        const val KIND = "vibeboard-research-session"
        const val SCHEMA = 1
        val TOUCH_FIELDS = listOf("t", "action", "pointer", "x", "y", "size", "major", "minor", "orientation", "pressure", "historical")
        val CAND_FIELDS = listOf("code", "total", "touch", "context", "penalty")
        val BACKSPACE_FIELDS = listOf("t", "repeat", "word")

        fun q(s: String): String {
            val b = StringBuilder(s.length + 2).append('"')
            for (ch in s) when {
                ch == '"' -> b.append("\\\""); ch == '\\' -> b.append("\\\\")
                ch < ' ' -> b.append("\\u%04x".format(ch.code))
                else -> b.append(ch)
            }
            return b.append('"').toString()
        }
        /** a number as JSON: whole numbers as integers, others with up to 6 decimals; non-finite as null */
        fun n(v: Double): String = when {
            !v.isFinite() -> "null"
            v == Math.rint(v) && Math.abs(v) < 1e15 -> v.toLong().toString()
            else -> java.math.BigDecimal(v).setScale(6, java.math.RoundingMode.HALF_UP).stripTrailingZeros().toPlainString()
        }
        private fun arr(v: DoubleArray) = v.joinToString(",", "[", "]") { n(it) }
        private fun strs(l: List<String>) = l.joinToString(",", "[", "]") { q(it) }
    }

    private fun rel(t: Long): Long = t - startUptimeMs

    /** writes the session as one JSON object (see docs/vibeboard-research-session.md); the caller compresses */
    fun writeJson(w: Writer) = synchronized(lock) {
        w.write("{\"kind\":${q(KIND)},\"schema\":$SCHEMA,\"number\":$number,\"clock\":\"ms since the start of the session (device uptime clock of the touch events)\",\"start_uptime_ms\":$startUptimeMs,\n")
        w.write("\"build\":{\"version_name\":${q(buildName)},\"version_code\":$buildCode,\"build_type\":${q(buildType)}},\n")
        w.write("\"device\":{\"screen_width\":$screenW,\"screen_height\":$screenH,\"density\":${n(density.toDouble())}},\"key_target_mode\":${q(keyTargetMode)},\"phrase_set\":$phraseSet,\n")
        w.write("\"settings\":$settingsJson,\n")
        w.write("\"key_fields\":${strs(listOf("code", "x", "y", "width", "height"))},\"candidate_fields\":${strs(CAND_FIELDS)},\n")
        w.write("\"keyboards\":[")
        keyboards.forEachIndexed { i, k ->
            if (i > 0) w.write(",")
            w.write("\n{\"t\":${rel(k.t)},\"id\":${q(k.id)},\"width\":${k.width},\"height\":${k.height},\"pad_left\":${k.padLeft},\"pad_top\":${k.padTop},\"core\":${n(k.core)},\"keys\":[")
            k.keys.forEachIndexed { j, key -> if (j > 0) w.write(","); w.write(arr(key)) }
            w.write("],\"labels\":${strs(k.labels)}}")
        }
        w.write("],\n\"phrases\":[")
        phrases.forEachIndexed { i, p ->
            if (i > 0) w.write(",")
            w.write("\n{\"index\":${p.index},\"phrase\":${p.phraseId},\"target\":${q(p.target)},\"t_start\":${rel(p.tStart)},\"t_end\":${if (p.tEnd < 0) "null" else rel(p.tEnd).toString()},\"skipped\":${if (p.skipped) 1 else 0},\"final\":${q(p.finalText)},\"text_events\":[")
            p.text.forEachIndexed { j, e ->
                if (j > 0) w.write(",")
                w.write("\n[${rel(e.t)},${e.kind},${q(e.before)},${q(e.after)},${e.selStart},${e.selEnd}]")
            }
            w.write("]}")
        }
        w.write("],\n\"text_event_fields\":${strs(listOf("t", "kind", "before", "after", "selection_start", "selection_end"))},\"text_event_kinds\":{\"0\":\"text changed\",\"1\":\"selection only\"},\n")
        w.write("\"touch_fields\":${strs(TOUCH_FIELDS)},\"touch\":[")
        touch.forEachIndexed { i, r -> if (i > 0) w.write(","); w.write("\n"); w.write(arr(doubleArrayOf(rel(r[0].toLong()).toDouble()) + r.copyOfRange(1, r.size))) }
        w.write("],\n\"key_decisions\":[")
        keyDecisions.forEachIndexed { i, d ->
            if (i > 0) w.write(",")
            w.write("\n{\"t\":${rel(d.t)},\"x\":${d.x},\"y\":${d.y},\"printed\":${d.printed},\"stock\":${d.stock},\"decided\":${d.decided},\"mode\":${q(d.mode)},\"note\":${q(d.note)},\"candidates\":[")
            d.candidates.forEachIndexed { j, c -> if (j > 0) w.write(","); w.write(arr(c)) }
            w.write("]}")
        }
        w.write("],\n\"word_decisions\":[")
        wordDecisions.forEachIndexed { i, d ->
            if (i > 0) w.write(",")
            w.write("\n{\"t\":${rel(d.t)},\"typed\":${q(d.typed)},\"literal\":${q(d.literal)},\"output\":${q(d.output)},\"cascade_status\":${d.status},\"cascade_output\":${d.cascadeOutput?.let { q(it) } ?: "null"},")
            w.write("\"model\":{\"asked\":${if (d.modelAsked) 1 else 0},\"answered_in_time\":${if (d.modelAnswered) 1 else 0},\"timed_out\":${if (d.modelTimedOut) 1 else 0},\"waited_ms\":${n(d.waitedMs)},\"model_ms\":${n(d.modelMs)},\"strings\":${strs(d.modelStrings)},\"scores\":${d.modelScores.joinToString(",", "[", "]") { n(it) }}},")
            w.write("\"ranked\":[")
            d.ranked.forEachIndexed { j, r -> if (j > 0) w.write(","); w.write("[${q(r.text)},${n(r.score)},${n(r.touch)},${n(r.lm)},${if (r.literal) 1 else 0},${r.words}]") }
            w.write("]}")
        }
        w.write("],\n\"ranked_fields\":${strs(listOf("text", "score", "touch_loglik", "lm_logprob", "literal", "words"))},\n")
        w.write("\"suggestions\":[")
        suggestions.forEachIndexed { i, s -> if (i > 0) w.write(","); w.write("\n[${rel(s.first)},${strs(s.second)}]") }
        w.write("],\n\"picks\":[")
        picks.forEachIndexed { i, p -> if (i > 0) w.write(","); w.write("\n[${rel(p.first)},${q(p.second)},${p.third}]") }
        w.write("],\n\"backspace_fields\":${strs(BACKSPACE_FIELDS)},\"backspaces\":[")
        backspaces.forEachIndexed { i, r -> if (i > 0) w.write(","); w.write(arr(doubleArrayOf(rel(r[0].toLong()).toDouble(), r[1], r[2]))) }
        w.write("],\n\"reverts\":[")
        reverts.forEachIndexed { i, r -> if (i > 0) w.write(","); w.write("\n[${rel(r.first)},${q(r.second)},${q(r.third)}]") }
        w.write("]\n}\n")
    }
}
