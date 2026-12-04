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
    const val VERSION = 2
    const val MAX_SESSIONS = 40

    /** the columns of a phrase row in version 1 (the first 24 columns of every later version) */
    val PHRASE_FIELDS_V1 = listOf("session", "index", "phrase", "len", "final_len", "msd", "words", "words_wrong", "sub", "omit", "ins", "trans", "missed_space", "extra_space",
        "case_diff", "corr", "corr_fixed", "corr_broke", "corr_other", "reverts", "backspaces", "ms", "wpm10", "skipped")
    /** the columns of a session row in version 1: identity, setting, outcome, then the sums of phrase columns 3..21 (same names), then the two rates */
    val SESSION_FIELDS_V1 = listOf("n", "week", "build", "model", "mode", "arm", "fp", "changed", "set", "plan", "minutes", "ended", "done", "skipped") +
        PHRASE_FIELDS_V1.subList(3, 22) + listOf("wpm10", "cer1000")

    /**
     * Version 2: the phrase row gains these columns (what stood when each word was committed, before any later edit by the person; hand fixes; cursor moves;
     * the backspace classes). Names starting with `c_` are about the committed text, judged against the target by the same classes as the final text.
     */
    val NEW_PHRASE = listOf("c_msd", "c_words_wrong", "c_sub", "c_omit", "c_ins", "c_trans", "c_missed_space", "c_extra_space", "c_case_diff",
        "hand_fixed", "fixed_inline", "fixed_cursor", "broke_later", "cursor_moves", "cursor_words", "bksp_revert", "bksp_typo", "bksp_word")
    val PHRASE_FIELDS = PHRASE_FIELDS_V1 + NEW_PHRASE
    /** and the session row gains their sums, then the rate of the committed text */
    val SESSION_FIELDS = SESSION_FIELDS_V1 + NEW_PHRASE + listOf("c_cer1000")

    const val P_LEN = 3; const val P_MS = 21; const val P_FINAL = 4; const val P_MSD = 5; const val P_NEW = 24
    const val S_SUMS = 14; const val S_WPM = 33; const val S_CER = 34; const val S_C = 35; const val S_C_CER = 53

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
        // rows are read by the column names of the member itself, so that a member of an older version still parses; a column the old version did not have reads -1 ("not recorded")
        fun rows(v: Any?, fieldNames: Any?, current: List<String>, into: MutableList<IntArray>) {
            val names = (fieldNames as? List<*>)?.map { it as? String ?: return } ?: return
            for (r in (v as? List<*>) ?: return) {
                val l = r as? List<*> ?: continue
                if (l.size != names.size || l.any { it !is Number }) continue
                val a = IntArray(current.size) { -1 }
                for ((k, n) in names.withIndex()) { val i = current.indexOf(n); if (i >= 0) a[i] = (l[k] as Number).toInt() }
                into.add(a)
            }
        }
        rows(m["sessions"], m["session_fields"], SESSION_FIELDS, out.sessions)
        rows(m["phrases"], m["phrase_fields"], PHRASE_FIELDS, out.phrases)
        return out
    }

    /** the column names a member of [version] must carry, or null for a version this code does not know */
    fun fieldsOf(version: Int, session: Boolean): List<String>? = when (version) {
        1 -> if (session) SESSION_FIELDS_V1 else PHRASE_FIELDS_V1
        2 -> if (session) SESSION_FIELDS else PHRASE_FIELDS
        else -> null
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
