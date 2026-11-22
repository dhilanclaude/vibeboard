// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import android.content.Context
import android.provider.UserDictionary
import com.android.inputmethod.latin.BinaryDictionary
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.dictionary.DictionaryInfoUtils
import java.io.File
import java.util.Locale

/**
 * Where the shadow decoder's words come from: the keyboard's main dictionary for the current language (read through the same native
 * dictionary class the keyboard uses, on a second read-only handle, once, on a background thread) and the personal dictionary of the
 * system (the words the user added). Everything is wrapped by the caller: a missing native library or permission means no lexicon.
 */
object DictionarySources {
    /**
     * The main dictionary file of [locale] that the keyboard has already put into its cache directory, null if there is
     * none yet. READ-ONLY on purpose: this must never extract the dictionary from the assets. The keyboard has that file
     * memory-mapped, and extracting rewrites it in place, which crashes the keyboard's native reader (SIGBUS) when a
     * suggestion is computed at that moment. Same choice as DictionaryFactory: a user-supplied main dictionary first,
     * then the extracted internal one ("main.dict").
     */
    fun mainDictFile(context: Context, locale: Locale): File? {
        val cached = DictionaryInfoUtils.getCachedDictsForLocale(locale, context)
        val type = Dictionary.TYPE_MAIN
        return cached.firstOrNull { it.name.substringBefore("_") == type && it.name.endsWith(DictionaryInfoUtils.USER_DICTIONARY_SUFFIX) }
            ?: cached.firstOrNull { it.name == "$type.dict" }
            ?: cached.firstOrNull { it.name.substringBefore("_") == type }
    }

    /** What identifies the dictionary's content: file name, id and version from its header, size. A new dictionary version or file changes it. */
    fun identity(file: File): String? {
        val h = DictionaryInfoUtils.getDictionaryFileHeaderOrNull(file) ?: return null
        return listOf(file.name, h.mIdString, h.mVersionString, file.length()).joinToString("|") + "|v" + LEXICON_FORMAT
    }

    /** All (word, frequency 0..255) pairs of the dictionary file; frequencies of words the dictionary marks as not words or without probability are skipped. */
    fun readMain(file: File, locale: Locale): List<Pair<String, Int>> {
        val header = DictionaryInfoUtils.getDictionaryFileHeaderOrNull(file) ?: return emptyList()
        val dict = BinaryDictionary(file.path, 0, file.length(), false, locale, header.mIdString, false)
        val out = ArrayList<Pair<String, Int>>(200_000)
        try {
            var token = 0
            do {
                val next = dict.getNextWordProperty(token)
                val p = next.mWordProperty
                val w = p.mWord
                if (!p.mIsNotAWord && !w.isNullOrEmpty() && !p.mIsBeginningOfSentence) {
                    val f = p.mProbabilityInfo.mProbability
                    if (f != Dictionary.NOT_A_PROBABILITY && f >= 0) { val a = LexiconBuilder.accept(w); if (a != null) out.add(a to f) }
                }
                token = next.mNextToken
            } while (token != 0)
        } finally { dict.close() }
        return out
    }

    /** The system personal dictionary's words for [locale] (or for all locales), with their frequencies. Empty without the permission. */
    fun personal(context: Context, locale: Locale): List<Pair<String, Int>> {
        val out = ArrayList<Pair<String, Int>>()
        try {
            val cols = arrayOf(UserDictionary.Words.WORD, UserDictionary.Words.FREQUENCY, UserDictionary.Words.LOCALE)
            context.contentResolver.query(UserDictionary.Words.CONTENT_URI, cols, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val w = c.getString(0) ?: continue
                    val loc = c.getString(2)
                    if (loc != null && !loc.lowercase().startsWith(locale.language.lowercase())) continue
                    LexiconBuilder.accept(w)?.let { out.add(it to c.getInt(1)) }
                }
            }
        } catch (_: Throwable) {}
        return out
    }


    const val LEXICON_FORMAT = 1
}
