// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typingtest

import android.content.Context
import dev.vibeboard.collect.AtomicFiles
import dev.vibeboard.collect.CollectCodec
import java.io.File
import java.io.StringReader

/**
 * What the typing test keeps: NUMBERS ONLY, in two flat tables (one row per session, one row per phrase), never the typed text and never a time finer
 * than the ISO week. The phrases are public and a phrase is named by its number in [TypingTestPhrases.EN]. The tables are the `typing_test` member of the
 * export (docs/vibeboard-collect-schema.md, "typing_test") and are kept in their own small file of the app's storage ([file]); "Erase" of the data screen deletes it.
 */
object TypingTestStore {
    const val VERSION = 1
    const val MAX_SESSIONS = 40

    /** the columns of a phrase row, in order */
    val PHRASE_FIELDS = listOf("session", "index", "phrase", "len", "final_len", "msd", "words", "words_wrong", "sub", "omit", "ins", "trans", "missed_space", "extra_space",
        "case_diff", "corr", "corr_fixed", "corr_broke", "corr_other", "reverts", "backspaces", "ms", "wpm10", "skipped")
    /** the columns of a session row: identity, setting, outcome, then the sums of phrase columns 3..21 (same names), then the two rates */
    val SESSION_FIELDS = listOf("n", "week", "build", "model", "mode", "arm", "fp", "changed", "set", "plan", "minutes", "ended", "done", "skipped") +
        PHRASE_FIELDS.subList(3, 22) + listOf("wpm10", "cer1000")

    const val P_LEN = 3; const val P_MS = 21; const val P_FINAL = 4; const val P_MSD = 5
    const val S_SUMS = 14; const val S_WPM = 33; const val S_CER = 34

    class Data(val sessions: MutableList<IntArray> = ArrayList(), val phrases: MutableList<IntArray> = ArrayList()) {
        fun nextNumber(): Int = (sessions.maxOfOrNull { it[0] } ?: 0) + 1
        /** adds a finished session and keeps the newest [MAX_SESSIONS] with their phrases */
        fun add(session: IntArray, rows: List<IntArray>) {
            sessions.add(session); phrases.addAll(rows)
            while (sessions.size > MAX_SESSIONS) { val gone = sessions.removeAt(0)[0]; phrases.removeAll { it[0] == gone } }
        }
        fun last(): IntArray? = sessions.lastOrNull()
    }

    private fun row(r: IntArray) = r.joinToString(",", "[", "]")
    private fun names(l: List<String>) = l.joinToString(",", "[", "]") { "\"$it\"" }

    /** the member's JSON object (every value a number; the field names are fixed words) */
    fun toJson(d: Data): String = buildString {
        append("{\"version\":").append(VERSION).append(",\"set\":").append(TypingTestPhrases.SET_ID)
        append(",\"session_fields\":").append(names(SESSION_FIELDS)).append(",\"sessions\":").append(d.sessions.joinToString(",", "[", "]") { row(it) })
        append(",\"phrase_fields\":").append(names(PHRASE_FIELDS)).append(",\"phrases\":").append(d.phrases.joinToString(",", "[", "]") { row(it) })
        append('}')
    }

    /** reads what [toJson] wrote; rows of the wrong width or with a value that is not a number are dropped; null when it is not the object at all */
    fun fromJson(text: String): Data? {
        val m = try { CollectCodec.Pull(StringReader(text)).any() as? Map<*, *> } catch (_: Throwable) { null } ?: return null
        return fromMap(m)
    }

    fun fromMap(m: Map<*, *>): Data {
        val out = Data()
        fun rows(v: Any?, width: Int, into: MutableList<IntArray>) {
            for (r in (v as? List<*>) ?: return) {
                val l = r as? List<*> ?: continue
                if (l.size != width || l.any { it !is Number }) continue
                into.add(IntArray(width) { (l[it] as Number).toInt() })
            }
        }
        rows(m["sessions"], SESSION_FIELDS.size, out.sessions)
        rows(m["phrases"], PHRASE_FIELDS.size, out.phrases)
        return out
    }

    // ---- the file

    private fun file(ctx: Context) = File(File(ctx.applicationContext.filesDir, "vibeboard"), "typing_test.json")
    private val lock = Any()

    fun load(ctx: Context): Data = synchronized(lock) {
        try { fromJson(file(ctx).readText()) } catch (_: Throwable) { null } ?: Data()
    }

    fun save(ctx: Context, d: Data) = synchronized(lock) {
        try { AtomicFiles.writeText(file(ctx), toJson(d)) } catch (_: Throwable) { }
    }

    /** the member for the export: null when there is nothing (a phone that never ran the test adds no member) */
    @JvmStatic fun exportMember(ctx: Context): String? {
        val d = load(ctx)
        return if (d.sessions.isEmpty()) null else toJson(d)
    }

    @JvmStatic fun erase(ctx: Context) = synchronized(lock) { try { file(ctx).delete() } catch (_: Throwable) { } }
}
