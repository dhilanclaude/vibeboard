// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.fixmsg

/**
 * One whitespace-separated piece of a message, with where it is in the text ([start] until [end], offsets into the text the tokenizer was given).
 * [core] is the run of ASCII letters and apostrophes the fixer may change, [lead] and [trail] the punctuation around it (never changed).
 * [coreStart] and [coreEnd] are the core's offsets in the text. A token is [editable] only when it is a plain word: letters and apostrophes, punctuation
 * around it, nothing else (so never a number, an address, a handle, a hashtag, a word with an accent, or a word of a script other than Latin).
 */
class MsgToken(val start: Int, val end: Int, val lead: String, val core: String, val trail: String, val editable: Boolean, val sentenceStart: Boolean) {
    val coreStart get() = start + lead.length
    val coreEnd get() = coreStart + core.length
}

/** Words of a message and the guards that decide which of them the "fix this message" action may look at (docs/engine-decoder.md, "Fix this message"). */
object FixWords {
    private const val LEAD_OK = "\"'([{“‘*_~-"
    private const val TRAIL_OK = ".,!?;:)]}\"'”’…*_~-"

    /** words whose period does not end a sentence: the capitalized word after them is a name, not a sentence start */
    private val ABBREVIATIONS = setOf("dr.", "mr.", "mrs.", "ms.", "prof.", "st.", "jr.", "sr.", "vs.", "etc.", "e.g.", "i.e.")

    /** the apostrophes and quotes that look alike: the text is scored with straight ones (one character each, so offsets stay the same) */
    fun straighten(s: String): String {
        var needs = false
        for (c in s) if (c == '’' || c == '‘' || c == '“' || c == '”') { needs = true; break }
        if (!needs) return s
        val b = StringBuilder(s.length)
        for (c in s) b.append(when (c) { '’', '‘' -> '\''; '“', '”' -> '"'; else -> c })
        return b.toString()
    }

    private fun isAsciiLetter(c: Char) = c in 'a'..'z' || c in 'A'..'Z'

    /** Splits [text] into tokens (whitespace separates them; offsets index [text]). */
    fun tokenize(text: String): List<MsgToken> {
        val out = ArrayList<MsgToken>()
        var i = 0
        var sentenceStart = true
        val n = text.length
        while (i < n) {
            while (i < n && text[i].isWhitespace()) {
                if (text[i] == '\n') sentenceStart = true
                i++
            }
            if (i >= n) break
            val s = i
            while (i < n && !text[i].isWhitespace()) i++
            val raw = text.substring(s, i)
            out.add(token(raw, s, i, sentenceStart))
            sentenceStart = endsSentence(raw)
        }
        return out
    }

    private fun endsSentence(raw: String): Boolean {
        var k = raw.length - 1
        while (k >= 0 && (raw[k] == '"' || raw[k] == '\'' || raw[k] == ')' || raw[k] == ']' || raw[k] == '”' || raw[k] == '’')) k--
        if (k < 0) return false
        if (raw[k] == '!' || raw[k] == '?') return true
        if (raw[k] != '.') return false
        var a = 0
        while (a < k && !raw[a].isLetter()) a++
        return raw.substring(a, k + 1).lowercase() !in ABBREVIATIONS
    }

    private fun token(raw: String, s: Int, e: Int, sentenceStart: Boolean): MsgToken {
        var a = 0
        while (a < raw.length && !raw[a].isLetterOrDigit()) a++
        if (a >= raw.length || !isAsciiLetter(raw[a])) return MsgToken(s, e, "", raw, "", false, sentenceStart)
        var b = a
        while (b < raw.length && (isAsciiLetter(raw[b]) || raw[b] == '\'' || raw[b] == '’')) b++
        // an apostrophe at the end of the run belongs to the trail ("dogs'")
        while (b > a && (raw[b - 1] == '\'' || raw[b - 1] == '’')) b--
        val lead = raw.substring(0, a); val core = raw.substring(a, b); val trail = raw.substring(b)
        var ok = core.length >= 2
        if (ok) for (c in lead) if (LEAD_OK.indexOf(c) < 0) { ok = false; break }
        if (ok) for (c in trail) if (TRAIL_OK.indexOf(c) < 0) { ok = false; break }   // also: any letter or digit after the core (an accent, "b2b", "end.The")
        if (ok && core[0].isUpperCase() && !sentenceStart) ok = false        // a capitalized word in the middle of a sentence: a name
        if (ok && core.length >= 2 && core.all { !it.isLowerCase() || it == '\'' }) ok = false   // ALL CAPS
        if (ok && core.length >= 2 && core.substring(1).any { it.isUpperCase() }) ok = false        // mixed case (iPhone, camelCase, PDFs): a brand, an identifier or an acronym
        if (ok && (core.contains("''") || core.contains("'’") || core.contains("’'") || core.contains("’’"))) ok = false
        return MsgToken(s, e, lead, core, trail, ok, sentenceStart)
    }

    /** the core in the form the lexicon uses: lower case, straight apostrophes */
    fun key(core: String) = core.lowercase().replace('’', '\'')

    /** [cand] (lower case) in the case of [orig]: capitalized if [orig] starts with a capital */
    fun applyCase(orig: String, cand: String): String =
        if (orig.isNotEmpty() && orig[0].isUpperCase() && cand.isNotEmpty()) cand[0].uppercaseChar() + cand.substring(1) else cand
}
