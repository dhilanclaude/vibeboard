// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.shadow

import android.content.Context
import android.provider.UserDictionary
import com.android.inputmethod.latin.BinaryDictionary
import helium314.keyboard.latin.dictionary.Dictionary
import helium314.keyboard.latin.dictionary.DictionaryInfoUtils
import dev.vibeboard.collect.Timing
import helium314.keyboard.latin.common.LocaleUtils
import java.io.File
import java.io.InputStream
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

    /** The bundled dictionaries as the decoder reads them: the names in the assets folder, their sizes, and their bytes. Injectable so tests need no real assets. */
    interface AssetSource {
        fun list(): List<String>
        fun open(name: String): InputStream
        /** size in bytes of the asset [name], -1 if unknown */
        fun size(name: String): Long
    }

    private class ContextAssets(private val context: Context) : AssetSource {
        override fun list(): List<String> = DictionaryInfoUtils.getAssetsDictionaryList(context)?.toList().orEmpty()
        override fun open(name: String): InputStream = context.assets.open(DictionaryInfoUtils.ASSETS_DICTIONARY_FOLDER + File.separator + name)
        override fun size(name: String): Long = try {
            context.assets.openFd(DictionaryInfoUtils.ASSETS_DICTIONARY_FOLDER + File.separator + name).use { it.length }
        } catch (_: java.io.IOException) { // compressed asset: no file descriptor, count the bytes
            try { open(name).use { s -> val buf = ByteArray(65536); var n = 0L; while (true) { val r = s.read(buf); if (r < 0) break; n += r }; n } } catch (_: java.io.IOException) { -1L }
        }
    }

    /** The dictionary the decoder builds from: [file], and whether it is the decoder's own private copy of the bundled dictionary. */
    class MainSource(val file: File, val isPrivate: Boolean)

    /**
     * The keyboard's own main dictionary file if it exists (a user-supplied dictionary wins), else the decoder's private copy of the bundled
     * dictionary, made on the calling (builder) thread; null if there is neither. Never writes under the keyboard's dictionary cache directory.
     */
    fun mainSource(context: Context, locale: Locale, assets: AssetSource = ContextAssets(context)): MainSource? {
        mainDictFile(context, locale)?.let { return MainSource(it, false) }
        return privateCopy(context, locale, assets)?.let { MainSource(it, true) }
    }

    /**
     * The decoder's own copy of the bundled main dictionary of [locale], in <filesDir>/vibeboard/decoder-main-<language tag>.dict, or null when
     * there is no matching asset or the copy fails. The asset is chosen as DictionaryFactory.getAvailableDictsForLocale does: files named
     * main_<language tag>.dict, best match by LocaleUtils.getBestMatch. An existing copy of the asset's size is reused; otherwise the copy is written
     * to a temporary name in the same directory and renamed, so a half-written file is never read. Time and size of a copy: stage decoder_lexicon_private_copy.
     * This file is the decoder's alone: the keyboard never maps it, so replacing it is safe.
     */
    fun privateCopy(context: Context, locale: Locale, assets: AssetSource = ContextAssets(context)): File? {
        val type = Dictionary.TYPE_MAIN
        val name = try {
            LocaleUtils.getBestMatch(locale, assets.list().filter { it.substringBefore("_") == type && it.endsWith(".dict") && it.contains('_') }) {
                DictionaryInfoUtils.extractLocaleFromAssetsDictionaryFile(it)
            }
        } catch (_: Throwable) { null } ?: return null
        val dir = File(context.filesDir, "vibeboard")
        val target = File(dir, "decoder-main-" + locale.toLanguageTag().replace(Regex("[^A-Za-z0-9-]"), "_") + ".dict")
        val tmp = File(dir, target.name + ".tmp")
        return try {
            val size = assets.size(name)
            if (size > 0 && target.isFile && target.length() == size) return target
            val t0 = System.nanoTime()
            dir.mkdirs()
            val bytes = assets.open(name).use { input -> tmp.outputStream().use { out -> input.copyTo(out) } }
            if (bytes <= 0L || tmp.length() != bytes) { tmp.delete(); return null }
            java.nio.file.Files.move(tmp.toPath(), target.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING)
            Timing.record("decoder_lexicon_private_copy", (System.nanoTime() - t0) / 1e6f, bytes.coerceAtMost(Int.MAX_VALUE.toLong()).toInt())
            target
        } catch (_: Throwable) { try { tmp.delete() } catch (_: Throwable) {}; null }
    }

    /**
     * What identifies the dictionary's content: id, version and locale from its header, and size. Deliberately not the file name or path, so the
     * keyboard's file and the decoder's private copy of the same dictionary have the same identity and the lexicon cache does not thrash between them.
     */
    fun identity(file: File): String? {
        val h = DictionaryInfoUtils.getDictionaryFileHeaderOrNull(file) ?: return null
        return listOf(h.mIdString, h.mVersionString, h.mLocaleString, file.length()).joinToString("|") + "|v" + LEXICON_FORMAT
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
                    if (f != Dictionary.NOT_A_PROBABILITY && f >= 0) { if (LexiconBuilder.accept(w) != null) out.add(w to f) }  // the written form is kept: PhoneLexicon.merge looks at it (acronym-only entries)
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


    const val LEXICON_FORMAT = 2
}
