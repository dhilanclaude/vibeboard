// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import dev.vibeboard.collect.BackupTransport
import dev.vibeboard.collect.LearnedBackup
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * "Forget everything I typed" and "Erase collected data" must leave no typed word anywhere in the app's data directory: not in HeliBoard's typing history (a plain file
 * per language), not in the clipboard database (or its journal), not in the plain copies for the Android backup. The marker words are synthetic; after each button the
 * WHOLE data directory is searched, file by file, for the marker's bytes.
 */
@RunWith(RobolectricTestRunner::class)
class InheritedDataTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val typed = "zorbleplax"    // a word typed (history) and copied (clipboard)
    private val kept = "quillvantern"   // a pinned clip
    private val older = "fennelmoss"    // a clip that is due

    private fun dataDir(): File = ctx.filesDir.parentFile!!

    /** every file below the data directory (and the database folder, which may be elsewhere) that holds [marker] */
    private fun filesWith(marker: String): List<String> {
        val dirs = setOf(dataDir(), ctx.getDatabasePath("heliboard.db").parentFile!!)
        val m = marker.toByteArray()
        return dirs.flatMap { d -> d.walkTopDown().filter { it.isFile }.toList() }.distinct().filter { f ->
            val b = f.readBytes(); (0..b.size - m.size).any { i -> m.indices.all { b[i + it] == m[it] } }
        }.map { it.name }
    }

    private fun resetDao() {   // the dao and the database are singletons made with the first test's application
        ClipboardDao::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        helium314.keyboard.latin.database.Database::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
    }

    private fun plantHistory() {   // what the inherited history leaves on disk: a folder per language with the dictionary's files, the words inside
        for (loc in listOf("en-US", "de-DE")) {
            val d = File(ctx.filesDir, "UserHistoryDictionary.$loc.dict"); d.mkdirs()
            File(d, "UserHistoryDictionary.$loc.dict.body").writeText("xx $typed yy")
        }
        File(ctx.filesDir, "UserHistoryDictionary.fr-FR.dict").writeText("flat file $typed")
    }

    private fun plantClips(): ClipboardDao {
        val dao = ClipboardDao.getInstance(ctx)!!
        dao.addClip(System.currentTimeMillis(), false, "copied $typed here")
        dao.insertNewEntry(System.currentTimeMillis() - 1, true, "pinned $kept here", null, null, null)
        return dao
    }

    private fun plantBackupCopies() {
        val t = LearnedBackup.of(ctx)
        for (p in BackupTransport.Part.values()) t.write(p, "learned $typed".toByteArray())
    }

    private fun resetTransport() { LearnedBackup::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null) }

    @BeforeTest fun setUp() { InheritedData.inlineForTest = true; resetDao(); resetTransport() }
    @AfterTest fun tearDown() { InheritedData.inlineForTest = false; resetDao() }

    @Test fun markerIsFoundWhereItWasPlanted() {   // the search itself works: nothing below would pass for the wrong reason
        plantHistory(); plantClips(); plantBackupCopies()
        val where = filesWith(typed)
        assertTrue(where.any { it.startsWith("UserHistoryDictionary") }, "history: $where")
        assertTrue(where.any { it.contains("heliboard.db") }, "clipboard database: $where all=${listOf(dataDir(), ctx.getDatabasePath("heliboard.db").parentFile!!).flatMap { d -> d.walkTopDown().filter { it.isFile }.map { it.path + ":" + it.length() }.toList() }}")
        assertTrue(where.any { it.endsWith(".vbt") }, "backup copies: $where")
        assertTrue(filesWith(kept).any { it.contains("heliboard.db") })
    }

    @Test fun forgetEverythingTypedLeavesNoTypedWordAndKeepsPinnedClips() {
        plantHistory(); val dao = plantClips(); plantBackupCopies()
        InheritedData.forgetEverythingTyped(ctx)
        assertEquals(emptyList(), InheritedData.historyFiles(ctx), "no history file of any language")
        assertFalse(dao.getAll().any { it.text?.contains(typed) == true }, "unpinned clip gone from the cache")
        val left = filesWith(typed).filter { !it.endsWith(".vbt") }   // (the plain copies of the personal store are deleted by VbPersonal.forgetAll, tested with the store)
        assertEquals(emptyList(), left, "the marker is in no file but the copies: $left")
        assertTrue(dao.getAll().any { it.isPinned && it.text?.contains(kept) == true }, "a pinned clip stays: the user chose to keep it")
    }

    @Test fun eraseLeavesNothingAnywhereInTheDataDirectory() {
        plantHistory(); val dao = plantClips(); plantBackupCopies()
        InheritedData.eraseAll(ctx)
        assertEquals(0, dao.count(), "the whole clipboard history, pinned too")
        for (m in listOf(typed, kept)) assertEquals(emptyList(), filesWith(m), "marker $m is in no file of the data directory")
        assertEquals(emptyList(), InheritedData.historyFiles(ctx))
    }

    @Test fun eraseAlsoRemovesClipFiles() {
        val dao = ClipboardDao.getInstance(ctx)!!
        val f = File(ClipboardDao.clipFilesDir, "abc.txt"); f.writeText("file clip $typed")
        dao.insertNewEntry(1L, false, null, f.name, listOf("text/plain"), null)
        InheritedData.eraseAll(ctx)
        assertFalse(f.exists())
        assertEquals(emptyList(), filesWith(typed))
    }

    @Test fun historyLocalesAreReadFromTheFiles() {
        plantHistory()
        assertEquals(setOf("en-US", "de-DE", "fr-FR"), InheritedData.historyLocales(ctx).map { it.toLanguageTag() }.toSet())
    }

    // ---- clipboard retention

    @Test fun clipsDueAreRemovedWithoutAnyNewCopyOrOpeningTheView() {
        // the row used to stay: the time was applied only when a clip was added or the history view opened
        ctx.prefs().edit { putInt(Settings.PREF_CLIPBOARD_HISTORY_RETENTION_TIME, 10) }
        val dao = ClipboardDao.getInstance(ctx)!!
        dao.insertNewEntry(System.currentTimeMillis() - 26 * 60_000L, false, "old $older", null, null, null)
        dao.insertNewEntry(System.currentTimeMillis() - 2 * 60_000L, false, "recent clip", null, null, null)
        dao.insertNewEntry(System.currentTimeMillis() - 90 * 60_000L, true, "pinned old", null, null, null)
        dao.clearOldClips(true)   // what the start of a field, the timer and the start of the keyboard call
        assertEquals(setOf("pinned old", "recent clip"), dao.getAll().map { it.text }.toSet())
        assertEquals(emptyList(), filesWith(older), "and the text is not left in the database file")
    }

    @Test fun clipsAreStartedClearedWhenTheKeyboardStarts() {
        ctx.prefs().edit { putInt(Settings.PREF_CLIPBOARD_HISTORY_RETENTION_TIME, 10) }
        ClipboardDao.getInstance(ctx)!!.insertNewEntry(System.currentTimeMillis() - 26 * 60_000L, false, "old $older", null, null, null)
        resetDao()   // a new process: the dao is made again and reads the rows
        assertEquals(0, ClipboardDao.getInstance(ctx)!!.getAll().count { it.text?.contains(older) == true })
    }

    @Test fun aRetentionOfDaysKeepsYesterdaysClipAndRemovesOlderOnes() {
        dev.vibeboard.personal.ClipRetention.write(ctx.prefs(), 2, dev.vibeboard.personal.ClipRetention.DAYS)
        val dao = ClipboardDao.getInstance(ctx)!!
        dao.insertNewEntry(System.currentTimeMillis() - 26 * 3600_000L, false, "yesterday", null, null, null)
        dao.insertNewEntry(System.currentTimeMillis() - 3 * 24 * 3600_000L, false, "three days ago", null, null, null)
        dao.clearOldClips(true)
        assertEquals(listOf("yesterday"), dao.getAll().mapNotNull { it.text }.filter { it == "yesterday" || it == "three days ago" })
    }

    @Test fun noLimitWithTheNewKeysKeepsClips() {
        dev.vibeboard.personal.ClipRetention.write(ctx.prefs(), 1, dev.vibeboard.personal.ClipRetention.FOREVER)
        val dao = ClipboardDao.getInstance(ctx)!!
        dao.insertNewEntry(System.currentTimeMillis() - 400L * 24 * 3600_000L, false, "last year", null, null, null)
        dao.clearOldClips(true)
        assertNotNull(dao.getAll().firstOrNull { it.text == "last year" })
    }

    @Test fun noRetentionLimitKeepsClips() {   // HeliBoard's old key with its no-limit value 121 and no new keys stored
        ctx.prefs().edit { putInt(Settings.PREF_CLIPBOARD_HISTORY_RETENTION_TIME, 121) }
        val dao = ClipboardDao.getInstance(ctx)!!
        dao.insertNewEntry(System.currentTimeMillis() - 5 * 24 * 3600_000L, false, "very old", null, null, null)
        dao.clearOldClips(true)
        assertNotNull(dao.getAll().firstOrNull { it.text == "very old" })
    }
}
