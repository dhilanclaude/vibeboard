// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.personal

import android.content.Context
import androidx.core.content.edit
import androidx.test.core.app.ApplicationProvider
import dev.vibeboard.personal.ClipRetention.Retention
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Clipboard retention as a number and a unit: (a) what an existing install's stored value becomes, every value of the old key (1 to 120 minutes stay exactly those
 * minutes; its no-limit values, 121 and anything else outside 1 to 120, stay no limit: 121 was never "121 minutes", the old code kept every clip for more than 120),
 * and (b) that no limit only removes the age limit: it adds no way in for a clip that is kept out today, and the backup still leaves the clipboard history out.
 */
@RunWith(RobolectricTestRunner::class)
class ClipRetentionKeepTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()
    private val prefs by lazy { ctx.prefs() }
    private val old = Settings.PREF_CLIPBOARD_HISTORY_RETENTION_TIME
    private val day = 24 * 3600_000L

    @BeforeTest fun clean() { prefs.edit { clear() }; ClipboardDao.getInstance(ctx)!!.clear() }

    // (a) migration
    @Test fun everyOldMinuteValueBecomesExactlyThoseMinutes() {
        for (m in 1..120) {
            prefs.edit { clear(); putInt(old, m) }
            assertEquals(Retention(m, ClipRetention.MINUTES), ClipRetention.read(prefs), "old value $m")
            assertEquals(m.toLong(), ClipRetention.minutes(prefs))
        }
    }

    @Test fun theOldNoLimitValuesStayNoLimit() {
        for (m in listOf(121, 122, 500, 0, -1, Int.MAX_VALUE)) {
            prefs.edit { clear(); putInt(old, m) }
            assertTrue(ClipRetention.read(prefs).forever, "old value $m")
            assertEquals(ClipRetention.NO_LIMIT, ClipRetention.minutes(prefs))
        }
    }

    @Test fun readingTheOldKeyWritesNothing() {
        prefs.edit { putInt(old, 45) }
        ClipRetention.read(prefs)
        assertTrue(!prefs.contains(ClipRetention.PREF_AMOUNT) && !prefs.contains(ClipRetention.PREF_UNIT) && prefs.getInt(old, -1) == 45)
    }

    @Test fun anOldValueThenOpenedAndConfirmedUnchangedKeepsItsMinutes() {
        for (m in listOf(7, 121 - 1)) {
            prefs.edit { clear(); putInt(old, m) }
            val r = ClipRetention.read(prefs)
            ClipRetention.write(prefs, r.amount, r.unit)
            assertEquals(Retention(m, ClipRetention.MINUTES), ClipRetention.read(prefs))
            assertEquals(m, prefs.getInt(old, -1))
        }
        prefs.edit { clear(); putInt(old, 121) }
        val r = ClipRetention.read(prefs)
        ClipRetention.write(prefs, r.amount, r.unit)
        assertTrue(ClipRetention.read(prefs).forever)
        assertEquals(121, prefs.getInt(old, -1))
    }

    // (b) no limit keeps clips without expiry
    @Test fun noLimitKeepsAnOldUnpinnedClipAndTenMinutesDoesNot() {
        val dao = ClipboardDao.getInstance(ctx)!!
        for (setRetention in listOf<() -> Unit>({ prefs.edit { putInt(old, 121) } }, { ClipRetention.write(prefs, 5, ClipRetention.FOREVER) })) {
            dao.clear(); prefs.edit { clear() }; setRetention()
            dao.insertNewEntry(System.currentTimeMillis() - 400 * day, false, "ancient clip", null, null, null)
            dao.clearOldClips(true)
            assertNotNull(dao.getAll().firstOrNull { it.text == "ancient clip" })
        }
        dao.clear(); prefs.edit { clear() }
        dao.insertNewEntry(System.currentTimeMillis() - 400 * day, false, "ancient clip", null, null, null)
        dao.clearOldClips(true)
        assertNull(dao.getAll().firstOrNull { it.text == "ancient clip" })
    }

    /** the field and clip rules are the same with no limit as with any time: every combination, against the rule written out */
    @Test fun noLimitDoesNotChangeWhichClipsAreRecorded() {
        for (retention in listOf(Retention(10, ClipRetention.MINUTES), Retention(3, ClipRetention.WEEKS), Retention(1, ClipRetention.FOREVER))) {
            ClipRetention.write(prefs, retention.amount, retention.unit)
            for (bits in 0 until 32) {
                val incognito = bits and 1 != 0; val noLearning = bits and 2 != 0; val password = bits and 4 != 0
                val sensitive = bits and 8 != 0; val privateFields = bits and 16 != 0
                val expected = !password && !sensitive && (privateFields || (!incognito && !noLearning))
                assertEquals(expected, ClipRule.mayRecord(incognito, noLearning, password, sensitive, privateFields), "$retention bits=$bits")
            }
            assertEquals(false, ClipRule.mayRecord(false, false, true, null), "a password field with $retention")
            assertEquals(false, ClipRule.mayRecord(true, false, false, null), "incognito, switch off, with $retention")
            assertEquals(false, ClipRule.mayRecord(false, false, false, true), "a sensitive clip with $retention")
        }
    }

    @Test fun theBackupStillLeavesTheClipboardHistoryOut() {
        for (name in listOf("vb_backup_rules.xml", "vb_data_extraction_rules.xml")) {
            val f = listOf("src/main/res/xml/$name", "app/src/main/res/xml/$name").map { File(it) }.first { it.isFile }
            val ex = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(f).getElementsByTagName("exclude")
            val paths = (0 until ex.length).map { ex.item(it).attributes.getNamedItem("path").nodeValue }
            assertTrue("clipboard/" in paths, "$name excludes the clipboard folder")
        }
    }
}
