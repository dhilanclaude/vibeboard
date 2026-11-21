// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.typing

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * The user's text replacements: shortcut -> expansion pairs from the personal dictionary.
 * Kept in memory only; filled whenever the personal dictionary of a locale is (re)loaded.
 */
object TextReplacements {
    private val byLocale = ConcurrentHashMap<String, Map<String, String>>()

    /** replaces everything known for [localeKey] (an empty map removes the locale) */
    fun publish(localeKey: String, replacements: Map<String, String>) {
        if (replacements.isEmpty()) byLocale.remove(localeKey)
        else byLocale[localeKey] = replacements.mapKeys { normalize(it.key) }
    }

    fun clear() = byLocale.clear()

    /** the expansion for [typedWord], exactly as the user wrote it, or null if [typedWord] is not a shortcut */
    fun expansionFor(typedWord: String): String? {
        if (typedWord.isEmpty() || byLocale.isEmpty()) return null
        val key = normalize(typedWord)
        for (replacements in byLocale.values) {
            val expansion = replacements[key]
            if (!expansion.isNullOrEmpty()) return expansion
        }
        return null
    }

    private fun normalize(shortcut: String) = shortcut.lowercase(Locale.ROOT)
}
