// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.Context
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.database.Database
import helium314.keyboard.latin.utils.GestureDataDao
import helium314.keyboard.latin.utils.GestureDataGatheringSettings
import helium314.keyboard.latin.utils.dictTestImeOption
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.latin.utils.useBackgroundGathering
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Upstream's gesture data gathering (swiped words with their traces in the database, shared with upstream) is off in this fork, whatever
 * an old preference says, and its table is dropped from the database on upgrade.
 */
@RunWith(RobolectricTestRunner::class)
class VbNoGestureDataTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)

    private val enabledKey = "gesture_data_background_gathering_enabled" // the preference upstream's screen and toolbar key set

    @Test fun theSwitchIsOffAndAnOldPreferenceDoesNotTurnItOn() {
        assertFalse(GestureDataGatheringSettings.AVAILABLE)
        val prefs = latinIME.prefs()
        prefs.edit { putBoolean(enabledKey, true) }
        assertFalse(GestureDataGatheringSettings.isBackgroundGatheringEnabled(prefs))
        assertFalse(GestureDataGatheringSettings.hasBackgroundGatheringPref(prefs)) // so its toolbar keys stay hidden
        // the toolbar key and the settings screen call this: it must not write the preference
        prefs.edit { remove(enabledKey) }
        GestureDataGatheringSettings.setBackgroundGatheringEnabled(prefs, true)
        assertFalse(prefs.contains(enabledKey))
        assertFalse(GestureDataGatheringSettings.isBackgroundGatheringEnabled(prefs))
    }

    @Test fun noFieldRecordsAndTheActiveModeCannotStart() {
        latinIME.prefs().edit { putBoolean(enabledKey, true) }
        val field = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; packageName = "some.app" }
        latinIME.setGestureDataGatheringMode(field, false)
        assertFalse(useBackgroundGathering)
        // the active mode of upstream's screen (a field with the private option of its test text box)
        val active = EditorInfo().apply { inputType = InputType.TYPE_CLASS_TEXT; privateImeOptions = dictTestImeOption }
        assertFalse(GestureDataGatheringSettings.isInActiveGatheringMode(active))
        latinIME.setGestureDataGatheringMode(active, false)
        assertFalse(useBackgroundGathering)
    }

    @Test fun thereIsNoDaoSoNothingIsReadOrWritten() {
        assertNull(GestureDataDao.getInstance(latinIME))
    }

    @Test fun theTableIsDroppedOnUpgradeAndTheClipboardStays() {
        val ctx: Context = latinIME
        resetDatabaseInstance()
        ctx.deleteDatabase(Database.NAME)
        // a database as the previous version left it: clipboard history and a gesture row with a word, user_version 3
        ctx.openOrCreateDatabase(Database.NAME, Context.MODE_PRIVATE, null).use { db ->
            db.execSQL(ClipboardDao.CREATE_TABLE)
            db.execSQL(ClipboardDao.ADD_FILE_COLUMN)
            db.execSQL(ClipboardDao.ADD_MIME_TYPE_COLUMN)
            db.execSQL("INSERT INTO CLIPBOARD (TIMESTAMP, PINNED, TEXT) VALUES (1, 0, 'kept')")
            db.execSQL("CREATE TABLE GESTURE_DATA (ID INTEGER PRIMARY KEY, TIMESTAMP INTEGER NOT NULL, WORD TEXT NOT NULL, EXPORTED TINYINT NOT NULL DEFAULT 0, SOURCE_ACTIVE TINYINT NOT NULL DEFAULT 0, DATA TEXT)")
            db.execSQL("INSERT INTO GESTURE_DATA (TIMESTAMP, WORD, DATA) VALUES (1, 'swipedword', '[]')")
            db.version = 3
        }
        val db = Database.getInstance(ctx).writableDatabase
        assertEquals(4, db.version)
        db.rawQuery("SELECT name FROM sqlite_master WHERE name = 'GESTURE_DATA'", null).use { assertEquals(0, it.count) }
        db.rawQuery("SELECT TEXT FROM CLIPBOARD", null).use { assertTrue(it.moveToFirst()); assertEquals("kept", it.getString(0)) }
        // the word is not left in the file either (the file was compacted when it was opened; closing writes the log into the file)
        db.close()
        val bytes = ctx.getDatabasePath(Database.NAME).readBytes()
        assertFalse(String(bytes, Charsets.ISO_8859_1).contains("swipedword"))
        resetDatabaseInstance()
    }

    /** the Database singleton keeps the helper of an earlier test (and its old path) */
    private fun resetDatabaseInstance() {
        Database::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
    }
}
