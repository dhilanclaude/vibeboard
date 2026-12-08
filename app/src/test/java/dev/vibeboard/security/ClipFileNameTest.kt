// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.security

import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.database.ClipboardDao
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A clipboard entry names its file inside the clipboard folder only; a restored database is not trusted to say otherwise. */
@RunWith(RobolectricTestRunner::class)
class ClipFileNameTest {
    @Test fun onlyPlainNamesPass() {
        assertEquals("abc.png", ClipboardDao.plainFileNameOrNull("abc.png"))
        assertEquals("0a1b2c", ClipboardDao.plainFileNameOrNull("0a1b2c"))
        for (bad in listOf("../x", "a/b", "/abs", "a\\b", "..", ".", "", "x/..", "a\u0000b")) assertNull(ClipboardDao.plainFileNameOrNull(bad), bad)
        assertNull(ClipboardDao.plainFileNameOrNull(null))
    }

    @Test fun aRestoredRowWithAPathLeavesOtherFilesAlone() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val dao = ClipboardDao.getInstance(ctx)!!
        dao.clear()
        val victim = File(ctx.filesDir, "victim.txt")
        victim.writeText("keep me")
        dao.insertNewEntry(1000L, false, "text", "../victim.txt", null, null)
        dao.insertNewEntry(2000L, false, null, "../victim.txt", listOf("image/png"), null)
        assertTrue(dao.getAll().all { it.filename == null }, "entries: " + dao.getAll().map { it.filename })
        dao.clearNonPinned()
        dao.clear()
        assertTrue(victim.exists(), "a file outside the clipboard folder must survive")
    }
}
