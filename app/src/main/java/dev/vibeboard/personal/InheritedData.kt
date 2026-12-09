// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

import android.content.Context
import dev.vibeboard.collect.LearnedBackup
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.dictionary.ExpandableBinaryDictionary
import helium314.keyboard.latin.dictionary.history.UserHistoryDictUtils
import helium314.keyboard.latin.dictionary.history.UserHistoryDictionary
import java.io.File
import java.util.Locale

/**
 * What the keyboard inherited from HeliBoard and keeps in plain files: the typing history (one dictionary per language, `files/UserHistoryDictionary.<language>.dict`)
 * and the clipboard history (`databases/heliboard.db` and `files/clipboard/`). The typing history is carried by the Android backup and by the settings backup file (the clipboard history by neither), so the buttons
 * that forget what was typed or erase what was collected must reach them too: this object is the one place they do it, with the inherited code's own clearing path for
 * the history (the dictionaries of every language, in memory and on disk) and the clipboard database's own delete (cache and rows).
 */
object InheritedData {
    /** tests run the work on the calling thread; otherwise the buttons never wait for file and database work */
    @JvmField var inlineForTest = false
    private fun bg(block: () -> Unit) { if (inlineForTest) block() else Thread({ try { block() } catch (_: Throwable) {} }, "vb-inherited").start() }

    private val historyFile = Regex("^" + Regex.escape(UserHistoryDictionary.NAME) + "\\.(.+)\\.dict$")

    /** One entry of the typing history: the word, the language it was kept for, the time it was last used (seconds since 1970, -1 unknown). */
    class HistoryEntry(val word: String, val locale: Locale, val seconds: Int)

    /** The languages that have a typing history file now. */
    @JvmStatic fun historyLocales(ctx: Context): List<Locale> =
        ctx.filesDir?.listFiles().orEmpty().mapNotNull { historyFile.matchEntire(it.name)?.groupValues?.get(1) }.distinct().map { Locale.forLanguageTag(it) }

    /** every history dictionary: of each language that has a file, and those that exist in memory only (words not yet written, a file just deleted); the same objects the keyboard uses */
    private fun dictionaries(ctx: Context): List<ExpandableBinaryDictionary> {
        val out = LinkedHashMap<String, ExpandableBinaryDictionary>()
        for (loc in historyLocales(ctx)) UserHistoryDictUtils.getUserHistoryDictionary(ctx, loc).let { out[loc.toString()] = it }
        for (d in UserHistoryDictUtils.cachedDictionaries()) out.putIfAbsent(d.mLocale.toString(), d)
        return out.values.toList()
    }

    /** Forget the whole typing history, all languages: the dictionaries in memory and the files. */
    @JvmStatic fun clearHistory(ctx: Context) {
        bg { UserHistoryDictUtils.removeAllUserHistoryDictionaries(ctx.applicationContext) }
    }

    /**
     * The history keeps the time each entry was last used. Removes every word last used at or after the start of the clock hour [hours] hours ago (the same window as
     * the personal store's "forget the last hour": the current clock hour and the one before; 24: 25 clock hours), and rewrites the files.
     */
    @JvmStatic fun forgetHistoryRecent(ctx: Context, hours: Int, nowMillis: Long = System.currentTimeMillis()) {
        val since = (nowMillis / 3_600_000L - hours) * 3600L
        bg { for (d in dictionaries(ctx.applicationContext)) d.vbRemoveSince(since.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()) }
    }

    /** Removes one word (as typed, in lower case, with a capital and in capitals) from the typing history of every language. */
    @JvmStatic fun forgetHistoryWord(ctx: Context, word: String) {
        bg {
            for (d in dictionaries(ctx.applicationContext)) {
                val loc = d.mLocale ?: Locale.ROOT
                val lower = word.lowercase(loc)
                d.vbRemoveWords(setOf(word, lower, lower.replaceFirstChar { it.titlecase(loc) }, word.uppercase(loc)))
            }
        }
    }

    /** Every entry of the typing history, all languages (a background thread: a dictionary that is not loaded yet is waited for, up to three seconds). */
    @JvmStatic fun listHistory(ctx: Context): List<HistoryEntry> {
        val out = ArrayList<HistoryEntry>()
        try {
            for (d in dictionaries(ctx.applicationContext)) {
                val loc = d.mLocale ?: Locale.ROOT
                var tries = 0
                while (true) {
                    val got = ArrayList<HistoryEntry>()
                    if (d.vbForEachEntry { w, _, t -> got.add(HistoryEntry(w, loc, t)) }) { out.addAll(got); break }
                    if (++tries > 30) break
                    Thread.sleep(100)
                }
            }
        } catch (_: Throwable) {}
        return out
    }

    /** Clears the clipboard history: the unpinned clips, and with [includePinned] the pinned ones too (clips the user chose to keep); rows, cache and files. */
    @JvmStatic fun clearClipboard(ctx: Context, includePinned: Boolean) {
        bg {
            val dao = ClipboardDao.getInstance(ctx.applicationContext)
            if (dao != null) { if (includePinned) dao.clear() else dao.clearNonPinned() }
        }
    }

    /** "Forget everything I typed": the typing history of every language and the unpinned clipboard clips (pinned clips stay: the user chose to keep them). */
    @JvmStatic fun forgetEverythingTyped(ctx: Context) { clearHistory(ctx); clearClipboard(ctx, false) }

    /** "Erase collected data": the typing history, the whole clipboard history (pinned clips too) and every plain copy for the Android backup. */
    @JvmStatic fun eraseAll(ctx: Context) {
        dev.vibeboard.typing.EmailTokens.resetAll() // vibeboard: nothing held (EmailTokens) is learned after the erase
        clearHistory(ctx)
        clearClipboard(ctx, true)
        try { dev.vibeboard.collect.ShareFiles.clean(ctx) } catch (_: Throwable) {} // the share export left in the cache (statistics with the old identifier)
        try { LearnedBackup.of(ctx.applicationContext).deleteAll() } catch (_: Throwable) {}
    }

    /** The files of the history, for tests and checks: every file below the files directory whose name starts with the history's name. */
    @JvmStatic fun historyFiles(ctx: Context): List<File> = ctx.filesDir?.listFiles { f -> f.name.startsWith(UserHistoryDictionary.NAME) }?.toList().orEmpty()
}
