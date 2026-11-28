// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

/**
 * Whether the text before the cursor is an address (a web address or an e-mail address) in an ordinary text field.
 *
 * Positive evidence only. The run of characters after the last whitespace counts as an address when it
 *  - contains a scheme ("://", as in https://example.org),
 *  - starts with "www." (after opening brackets or quotes),
 *  - is a domain followed by a path: dot-separated labels of letters, digits and hyphens (at least two, the last of two or more
 *    letters, an optional :port after it), then a slash, as in example.org/page,
 *  - or, when [withEmail] is set, is an e-mail address being typed: a local part, "@" and a started domain (john@ex).
 * Nothing else is an address: a lone leading slash (/start), a slash between ordinary words (and/or, km/h, 1/2), a period together
 * with a slash without a domain shape (e.g./i.e), a mention (@name) and a word after an abbreviation (e.g. then).
 *
 * Where the answer is yes the automatic space is withheld, a separator keeps being part of the word and the strip offers no
 * next-word predictions (they could be glued on). The URI and e-mail fields keep the broader rule of
 * StringUtils.lastPartLooksLikeURL, which InputLogic still uses there.
 */
object AddressRule {
    private const val MAX_RUN = 300
    private const val OPENERS = "([<{\"'"

    @JvmStatic
    fun isAddress(text: CharSequence, withEmail: Boolean): Boolean {
        var start = text.length
        val stop = maxOf(0, start - MAX_RUN)
        while (start > stop && !Character.isWhitespace(text[start - 1])) start--
        if (start >= text.length) return false
        var from = start
        while (from < text.length && OPENERS.indexOf(text[from]) >= 0) from++
        val run = text.subSequence(from, text.length).toString()
        if (run.isEmpty()) return false
        if (run.contains("://")) return true
        if (run.length >= 4 && run.regionMatches(0, "www.", 0, 4, ignoreCase = true)) return true
        if (domainWithPath(run)) return true
        return withEmail && emailStarted(run)
    }

    // label(.label)+ , the last label of two or more letters, an optional :port, then a slash
    private fun domainWithPath(run: String): Boolean {
        val slash = run.indexOf('/')
        if (slash <= 0) return false
        var host = run.substring(0, slash)
        val colon = host.lastIndexOf(':')
        if (colon > 0 && colon < host.length - 1 && host.substring(colon + 1).all { it in '0'..'9' }) host = host.substring(0, colon)
        val labels = host.split('.')
        if (labels.size < 2) return false
        for (l in labels) {
            if (l.isEmpty() || l.startsWith('-') || l.endsWith('-') || !l.all { it.isLetterOrDigit() || it == '-' }) return false
        }
        val tld = labels.last()
        return tld.length >= 2 && tld.all { it.isLetter() }
    }

    // local part, "@", the domain has begun with a letter or digit
    private fun emailStarted(run: String): Boolean {
        val at = run.indexOf('@')
        if (at <= 0 || at >= run.length - 1) return false
        return run.substring(0, at).any { it.isLetterOrDigit() } && run[at + 1].isLetterOrDigit()
    }
}
