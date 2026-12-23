// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

/**
 * "Ignore the sensitive mark" (`vb_clip_ignore_sensitive`, off by default) and its list of apps (`vb_clip_sensitive_apps`). An app marks a copied text as sensitive
 * (the Android extra `android.content.extra.IS_SENSITIVE`) to keep it out of the clipboard history: a password manager does it for a password, and Firefox does it
 * for everything copied in a private tab. [ClipRule] never records such a clip. With the switch on the mark is ignored, except for the apps that are checked in the
 * list: their sensitive clips stay out as before. Password Store is in the list from the start, checked (its three package names: the original and the two
 * continuations), so with the switch on its passwords still stay out of the history until its box is unchecked: a password manager's sensitive mark should
 * count unless the person decides otherwise.
 *
 * The app is the one on screen when the clip was copied ([ForegroundApp]: Android does not tell a keyboard which app copied a clip, but with "Usage access" granted it
 * tells which app was brought to the front last). Without that access the app is unknown, and a clip with no app known keeps its mark: the switch then changes nothing.
 * A password field never records anything, and the incognito and no-learning fields still need "Keep clips copied in incognito fields" ([ClipRule]).
 *
 * The list is stored as `package=1` (checked) and `package=0` (unchecked) separated by commas, in the order shown; package names hold only letters, digits, `.` and `_`.
 */
object SensitiveClipApps {
    const val DEFAULT_IGNORE = false

    /** a package name (declared before the defaults below, which use it when the object is made) */
    private val PACKAGE = Regex("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*")

    /** Password Store: the original app (no longer updated) and its two continuations */
    @JvmField val PASSWORD_STORE = listOf("app.passwordstore.agrahn", "app.passwordstore.pando85", "dev.msfjarvis.aps")

    data class Entry(val pkg: String, val checked: Boolean)

    @JvmField val DEFAULT_ENTRIES: List<Entry> = PASSWORD_STORE.map { Entry(it, true) }
    @JvmField val DEFAULT_APPS: String = format(DEFAULT_ENTRIES)

    @JvmStatic fun validPackage(pkg: String) = PACKAGE.matches(pkg)

    /** the entries of a stored list (null: the default list); a malformed entry is skipped, a repeated package keeps its first entry */
    @JvmStatic fun parse(stored: String?): List<Entry> {
        if (stored == null) return DEFAULT_ENTRIES
        val out = LinkedHashMap<String, Entry>()
        for (part in stored.split(',')) {
            val i = part.lastIndexOf('=')
            if (i <= 0) continue
            val pkg = part.substring(0, i).trim(); val flag = part.substring(i + 1).trim()
            if (!validPackage(pkg) || (flag != "0" && flag != "1") || pkg in out) continue
            out[pkg] = Entry(pkg, flag == "1")
        }
        return out.values.toList()
    }

    @JvmStatic fun format(entries: List<Entry>): String = entries.filter { validPackage(it.pkg) }.distinctBy { it.pkg }.joinToString(",") { "${it.pkg}=${if (it.checked) 1 else 0}" }

    /** the packages whose sensitive mark is kept (the checked entries) */
    @JvmStatic fun keptMarks(stored: String?): Set<String> = parse(stored).filter { it.checked }.map { it.pkg }.toSet()

    /**
     * The sensitivity [ClipRule] goes by: the clip's own ([clipSensitive]; null where Android cannot tell), unless the switch is on ([ignore]), the app is known
     * ([sourcePkg]) and its mark is not kept ([keptMarks]); then false.
     */
    @JvmStatic fun effective(clipSensitive: Boolean?, ignore: Boolean, keptMarks: Set<String>, sourcePkg: String?): Boolean? =
        if (clipSensitive == true && ignore && !sourcePkg.isNullOrEmpty() && sourcePkg !in keptMarks) false else clipSensitive

    /** [entries] with [pkg] added at the end, checked (an app the user adds is one whose mark is to be kept); unchanged if it is already there */
    @JvmStatic fun added(entries: List<Entry>, pkg: String): List<Entry> = if (entries.any { it.pkg == pkg } || !validPackage(pkg)) entries else entries + Entry(pkg, true)

    @JvmStatic fun toggled(entries: List<Entry>, pkg: String, checked: Boolean): List<Entry> = entries.map { if (it.pkg == pkg) it.copy(checked = checked) else it }

    @JvmStatic fun removed(entries: List<Entry>, pkg: String): List<Entry> = entries.filter { it.pkg != pkg }

    /**
     * the entries the list shows: every entry, except a Password Store name that is not installed, whatever its box says (it changes nothing, and all three names are
     * checked from the start; [installed] tells; the box keeps its value for when the app is installed)
     */
    @JvmStatic fun shown(entries: List<Entry>, installed: (String) -> Boolean): List<Entry> = entries.filter { it.pkg !in PASSWORD_STORE || installed(it.pkg) }
}
