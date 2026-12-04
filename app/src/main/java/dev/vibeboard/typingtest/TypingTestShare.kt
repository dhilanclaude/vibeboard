// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typingtest

/**
 * The share export's rules for the `typing_test` member (dev.vibeboard.collect.ShareExport): the same two tables of numbers, nothing else. The column names must be
 * exactly the fixed ones of [TypingTestStore]; every cell of a row must be a number and every row must have the full width; any other member, name or string is
 * left out or counted as a violation. Nothing typed can be in it: the tables have no text column.
 */
object TypingTestShare {
    private val MEMBERS = setOf("version", "set", "session_fields", "sessions", "phrase_fields", "phrases")

    /** the member rewritten from the normal export's, or null when it is not the expected shape (then it is left out whole) */
    fun build(v: Any?): String? {
        val m = v as? Map<*, *> ?: return null
        if (m["session_fields"] != TypingTestStore.SESSION_FIELDS || m["phrase_fields"] != TypingTestStore.PHRASE_FIELDS || (m["version"] as? Number)?.toInt() != TypingTestStore.VERSION) return null
        return TypingTestStore.toJson(TypingTestStore.fromMap(m))
    }

    /** the number of things in the member that are not allowed (0: passes) */
    fun violations(m: Map<*, *>): Int {
        var bad = 0
        for (k in m.keys) if (k !in MEMBERS) bad++
        if ((m["version"] as? Number)?.toInt() != TypingTestStore.VERSION) bad++
        if (m["set"] !is Number) bad++
        if (m["session_fields"] != TypingTestStore.SESSION_FIELDS) bad++
        if (m["phrase_fields"] != TypingTestStore.PHRASE_FIELDS) bad++
        fun table(v: Any?, width: Int) {
            val rows = v as? List<*>
            if (rows == null) { bad++; return }
            for (r in rows) { val l = r as? List<*>; if (l == null || l.size != width || l.any { it !is Number || (it is Double && !it.isFinite()) }) bad++ }
        }
        table(m["sessions"], TypingTestStore.SESSION_FIELDS.size)
        table(m["phrases"], TypingTestStore.PHRASE_FIELDS.size)
        return bad
    }
}
