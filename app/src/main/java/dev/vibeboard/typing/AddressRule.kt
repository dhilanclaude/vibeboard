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


    /**
     * THE STORED FORM of an address typed by the user (the only function that decides it; VbPersonal.onAddress keeps it, the docs and PRIVACY.md describe it), or
     * null when none is: the scheme (if typed), the host and at most the first path segment ("https://example.org/docs" of "https://example.org/docs/a/b"). The run is the token
     * before the cursor (see [isAddress]); closing punctuation after it is dropped, and so is everything from the first "?" or "#" (queries and fragments
     * carry tokens and personal data). An address with user-info in front of the host (name:secret@host) is never kept; neither is one without a host
     * of the shape label(.label)+ with a last label of two or more letters. The scheme and the host are lower case, the path as typed.
     */
    @JvmStatic fun storedForm(text: CharSequence): String? {
        var start = text.length
        val stop = maxOf(0, start - MAX_RUN)
        while (start > stop && !Character.isWhitespace(text[start - 1])) start--
        var run = text.subSequence(start, text.length).toString()
        run = run.trimStart { OPENERS.indexOf(it) >= 0 }.trimEnd { it in ".,;:!?)]}>\"'" }
        if (run.length < 6 || !isAddress(run, false)) return null
        val cut = run.indexOfFirst { it == '?' || it == '#' }
        if (cut >= 0) run = run.substring(0, cut)
        val schemeEnd = run.indexOf("://")
        val scheme = if (schemeEnd >= 0) run.substring(0, schemeEnd + 3) else ""
        val rest = run.substring(scheme.length)
        val slash = rest.indexOf('/')
        val authority = if (slash >= 0) rest.substring(0, slash) else rest
        if (authority.contains('@')) return null
        // at most the first path segment ("/docs" of "/docs/a/b"): anything deeper is dropped, as the query and the fragment are
        val firstSegment = if (slash >= 0) rest.substring(slash + 1).substringBefore('/') else ""
        val path = if (firstSegment.isEmpty()) "" else "/" + firstSegment
        var host = authority
        val colon = host.lastIndexOf(':')
        if (colon > 0 && host.substring(colon + 1).all { it in '0'..'9' }) host = host.substring(0, colon)
        val labels = host.split('.')
        if (labels.size < 2 || labels.any { it.isEmpty() || it.startsWith('-') || it.endsWith('-') || !it.all { c -> c.isLetterOrDigit() || c == '-' } }) return null
        if (labels.last().length < 2 || !labels.last().all { it.isLetter() }) return null
        if (scheme.isNotEmpty() && !scheme.dropLast(3).all { it.isLetterOrDigit() || it in "+.-" }) return null
        val form = scheme.lowercase() + authority.lowercase() + path
        return if (form.length in 6..200 && form.none { Character.isISOControl(it) }) form else null
    }

    /**
     * THE STORED FORM of an e-mail address typed by the user, or null when the token before the cursor is none: the whole address in lower case, without
     * brackets, quotes and marks around it and without "mailto:". One "@", a local part of letters, digits and "._%+-'" (no period at its ends or twice in
     * a row), a host of the shape label(.label)+ with a last label of two or more letters.
     */
    @JvmStatic fun storedEmail(text: CharSequence): String? {
        var start = text.length
        val stop = maxOf(0, start - MAX_RUN)
        while (start > stop && !Character.isWhitespace(text[start - 1])) start--
        var run = text.subSequence(start, text.length).toString().trimStart { OPENERS.indexOf(it) >= 0 }.trimEnd { it in ".,;:!?)]}>\"'" }
        if (run.startsWith("mailto:", ignoreCase = true)) run = run.substring(7)
        val at = run.indexOf('@')
        if (at <= 0 || at != run.lastIndexOf('@') || run.length > 100) return null
        val local = run.substring(0, at)
        if (local.length > 64 || local.startsWith('.') || local.endsWith('.') || local.contains("..") || local.none { it.isLetterOrDigit() } ||
            !local.all { it.isLetterOrDigit() || it in "._%+-'" }) return null
        val labels = run.substring(at + 1).split('.')
        if (labels.size < 2 || labels.any { it.isEmpty() || it.startsWith('-') || it.endsWith('-') || !it.all { c -> c.isLetterOrDigit() || c == '-' } }) return null
        if (labels.last().length < 2 || !labels.last().all { it.isLetter() }) return null
        return run.lowercase()
    }

    /**
     * [storedForm] for a field that is itself an address field (input type URI, the web row's "learn words here"): the field is the evidence that the token is an address, so a bare
     * host ("example.org") is one too, kept as the host alone. Everything else is [storedForm]'s: the same scheme, host and first path segment, nothing after a "?" or "#",
     * no user-info, no e-mail address.
     */
    @JvmStatic fun storedFormInAddressField(text: CharSequence): String? {
        storedForm(text)?.let { return it }
        var start = text.length
        val stop = maxOf(0, start - MAX_RUN)
        while (start > stop && !Character.isWhitespace(text[start - 1])) start--
        val run = text.subSequence(start, text.length).toString().trimStart { OPENERS.indexOf(it) >= 0 }.trimEnd { it in ".,;:!?)]}>\"'" }
        if (run.isEmpty() || run.contains("://") || run.contains('@')) return null
        return storedForm("http://$run")?.removePrefix("http://")
    }

    /** the stored form of an entry of the address class: a web address or an e-mail address */
    @JvmStatic fun storedEntry(entry: String): String? = storedForm(entry) ?: storedEmail(entry)

    /** whether an entry of the address class is an e-mail address (a web address is never kept with an "@") */
    @JvmStatic fun isEmailEntry(entry: String): Boolean = storedEmail(entry) == entry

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
