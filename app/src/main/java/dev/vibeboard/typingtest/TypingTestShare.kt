// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typingtest

/**
 * The share export's rules for the `typing_test` member (dev.vibeboard.collect.ShareExport): the same two tables of numbers, nothing else. The version must be one
 * this code knows, the column names must be exactly the fixed ones of that version ([TypingTestStore.fieldsOf]), every cell of a row must be a number and every row
 * must have the full width of its version; any other member, name or string is left out or counted as a violation. Nothing typed can be in it: the tables have no
 * text column. The member is always rewritten in the current version (columns an older version lacked read -1).
 */
object TypingTestShare {
    private val MEMBERS = setOf("version", "set", "session_fields", "sessions", "phrase_fields", "phrases")

    /** the member rewritten from the normal export's, or null when it is not the expected shape (then it is left out whole) */
    fun build(v: Any?): String? {
        val m = v as? Map<*, *> ?: return null
        val version = (m["version"] as? Number)?.toInt() ?: return null
        if (m["session_fields"] != TypingTestStore.fieldsOf(version, true) || m["phrase_fields"] != TypingTestStore.fieldsOf(version, false)) return null
        return TypingTestStore.toJson(TypingTestStore.fromMap(m))
    }

    /** the number of things in the member that are not allowed (0: passes) */
    fun violations(m: Map<*, *>): Int {
        var bad = 0
        for (k in m.keys) if (k !in MEMBERS) bad++
        val version = (m["version"] as? Number)?.toInt()
        val sf = version?.let { TypingTestStore.fieldsOf(it, true) }; val pf = version?.let { TypingTestStore.fieldsOf(it, false) }
        if (sf == null || pf == null) return bad + 1
        if (m["set"] !is Number) bad++
        if (m["session_fields"] != sf) bad++
        if (m["phrase_fields"] != pf) bad++
        fun table(v: Any?, width: Int) {
            val rows = v as? List<*>
            if (rows == null) { bad++; return }
            for (r in rows) { val l = r as? List<*>; if (l == null || l.size != width || l.any { it !is Number || (it is Double && !it.isFinite()) }) bad++ }
        }
        table(m["sessions"], sf.size)
        table(m["phrases"], pf.size)
        return bad
    }
}
