// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

/**
 * "Recognize web addresses while typing" (setting `vb_url_mode`; docs/engine-decoder.md section "URL mode").
 *
 * Inside a web address or an e-mail address the language model's next-letter table is confident and wrong: it knows English words, and a path, a user name or a
 * host name is not one. This object decides, from the text of the token before the cursor (the characters after the last whitespace, the composing word
 * included), whether the token is a web address that is being typed. While it is, the key decision's context weight is reduced as in an acronym
 * ([AcronymLike.CONTEXT_FACTOR]; the same flag of the same pipeline), the word decoder and the keyboard's own autocorrection leave the pieces alone, and the pieces are not
 * learned as words. Pure functions on text (no Android types), so that the rule is tested in this module.
 *
 * Positive evidence only, so that ordinary writing never matches. The token (after opening brackets and quotes) is an address when
 *  1. it contains "://" behind a scheme ("https://", "ftp://": letters, digits, "+", "-", "." after a first letter) -> [Kind.SCHEME], or
 *  2. it starts with "www." -> [Kind.WWW], or
 *  3. its host (the characters up to the first "/", "?", "#" or ":") is dot-separated labels of letters, digits and hyphens, at least two, and a label after the
 *     first is a known top-level domain written out in full ("github.com", "en.wikipedia.org", "bbc.co.uk"; "github.c" and "github.community" are not yet) -> [Kind.DOMAIN], or
 *  4. its host is such labels with a last label of two or more letters, and a "/" follows ("example.xyz/page") -> [Kind.PATH], or
 *  5. it is a local part of letters, digits and "._%+-" followed by "@" ("sam.jones@"; a mention "@name" is none) -> [Kind.EMAIL].
 * In a web-address or e-mail field the field is the evidence ([Kind.FIELD], from the first character, the caller says so).
 *
 * The rule has no memory: it is asked of the token as it is. Typing on makes the token longer and an address stays one (the host does not change, a path adds
 * nothing to it); a Backspace into the cue ends the mode, a space or a line break ends it (the next token starts empty). "e.g.", "U.S.", "i.e.", "a.m.", "3.14", "10.30",
 * "wait...ok", "end.Next" and "and/or" never match: their parts after a period are no top-level domain, or are digits, or are empty.
 */
object UrlLike {
    /**
     * the factor of the key decision's context weight in a web address: a mild reduction. The replay of real-looking addresses with simulated typists (docs section "URL mode") found the
     * language table more help than harm there: reducing it as far as in an acronym (0.25), or removing it, gave more wrong keys than leaving it
     */
    const val CONTEXT_FACTOR = 0.75

    /** the longest token read (characters before the cursor); a longer run is cut at its start */
    const val MAX_RUN = 300

    /** why the token is an address (the counter suffixes' order) */
    enum class Kind { NONE, SCHEME, WWW, DOMAIN, PATH, EMAIL, FIELD }

    private val OPENERS = "([<{\"'"
    private val LOCAL_CHARS = "._%+-"

    /**
     * Top-level domains a person types after a host name. The generic ones and the country codes that are not also common English words: "in", "it", "is", "at", "to", "by", "us", "so",
     * "my", "as", "be", "no", "am", "me", "do", "id", "ad", "an", "or" are left out on purpose (they stay recognized behind a "/": [Kind.PATH], or behind a scheme or "www.").
     */
    val TLDS: Set<String> = (
        "com org net edu gov mil int info biz name pro mobi aero coop museum " +
        "io co dev app ai xyz online site tech store blog shop cloud page link live news wiki " +
        "uk de fr nl ca au jp ru br es ch se dk pl cz eu cn kr mx ar nz za ie fi gr hu ro tr ua " +
        "tv fm ly gg cc gl sh ws la"
        ).split(' ').toSet()

    /** the token before the cursor: the run after the last whitespace of [text], at most [MAX_RUN] characters */
    @JvmStatic fun tokenOf(text: CharSequence): String {
        var start = text.length
        val stop = maxOf(0, start - MAX_RUN)
        while (start > stop && !Character.isWhitespace(text[start - 1])) start--
        return text.subSequence(start, text.length).toString()
    }

    /** the kind of address [token] is (see the class comment); [addressField]: the field is a web-address or e-mail field */
    @JvmStatic fun kindOf(token: String, addressField: Boolean): Kind {
        if (addressField) return Kind.FIELD
        var from = 0
        while (from < token.length && OPENERS.indexOf(token[from]) >= 0) from++
        if (from >= token.length) return Kind.NONE
        val run = token.substring(from)
        val scheme = run.indexOf("://")
        if (scheme > 0 && schemeOk(run, scheme)) return Kind.SCHEME
        if (run.length >= 4 && run.regionMatches(0, "www.", 0, 4, ignoreCase = true)) return Kind.WWW
        val at = run.indexOf('@')
        if (at > 0 && at == run.lastIndexOf('@') && localOk(run, at)) return Kind.EMAIL
        var end = 0
        while (end < run.length && run[end] != '/' && run[end] != '?' && run[end] != '#' && run[end] != ':') end++
        val labels = run.substring(0, end).split('.')
        if (labels.size < 2 || !labelsOk(labels)) return Kind.NONE
        for (i in 1 until labels.size) if (labels[i].lowercase() in TLDS) return Kind.DOMAIN
        if (end < run.length && run[end] == '/') {
            val last = labels.last()
            if (last.length >= 2 && last.all { it.isLetter() }) return Kind.PATH
        }
        return Kind.NONE
    }

    /** [kindOf] for the text before the cursor as it is (the token is cut from it) */
    @JvmStatic fun kindOfText(text: CharSequence, addressField: Boolean): Kind = kindOf(tokenOf(text), addressField)

    /**
     * Whether an address that was typed and ended (at a space) is a whole one, for the false-trigger counter: a scheme with a host after it, "www." with a label after it,
     * a host with its top-level domain (and what follows it), an e-mail address with a host. The cue alone ("https://", "www.", "sam@") is not.
     */
    @JvmStatic fun wholeAddress(token: String): Boolean {
        var from = 0
        while (from < token.length && OPENERS.indexOf(token[from]) >= 0) from++
        var run = token.substring(from).trimEnd { it in ".,;:!?)]}>\"'" }
        if (run.isEmpty()) return false
        val scheme = run.indexOf("://")
        if (scheme > 0 && schemeOk(run, scheme)) return run.length > scheme + 3 && run[scheme + 3].isLetterOrDigit()
        if (run.length >= 4 && run.regionMatches(0, "www.", 0, 4, ignoreCase = true)) return run.length > 4 && run[4].isLetterOrDigit()
        val at = run.indexOf('@')
        if (at > 0) run = run.substring(at + 1).also { if (it.isEmpty() || !it[0].isLetterOrDigit()) return false }
        var end = 0
        while (end < run.length && run[end] != '/' && run[end] != '?' && run[end] != '#' && run[end] != ':') end++
        val labels = run.substring(0, end).split('.')
        return labels.size >= 2 && labelsOk(labels) && labels.last().length >= 2 && labels.last().all { it.isLetter() }
    }

    private fun schemeOk(run: String, colon: Int): Boolean {
        if (colon == 0 || !run[0].isLetter()) return false
        for (i in 1 until colon) if (!(run[i].isLetterOrDigit() || run[i] in "+-.")) return false
        return true
    }

    private fun localOk(run: String, at: Int): Boolean {
        var any = false
        for (i in 0 until at) { val c = run[i]; if (c.isLetterOrDigit()) any = true else if (LOCAL_CHARS.indexOf(c) < 0) return false }
        return any
    }

    /** every label is letters, digits and hyphens, not empty, none starts or ends with a hyphen; a last label that is empty (a typed period) is allowed after the first */
    private fun labelsOk(labels: List<String>): Boolean {
        for ((i, l) in labels.withIndex()) {
            if (l.isEmpty()) { if (i == labels.size - 1 && i > 0) continue; return false }
            if (l.startsWith('-') || l.endsWith('-') || !l.all { it.isLetterOrDigit() || it == '-' }) return false
        }
        return true
    }
}
