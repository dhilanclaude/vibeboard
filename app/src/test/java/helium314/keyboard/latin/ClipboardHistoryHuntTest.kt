// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.PersistableBundle
import android.view.inputmethod.EditorInfo
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.edit
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Clipboard history: what is stored and shown, and how the database treats repeated and oversized clips. */
@RunWith(RobolectricTestRunner::class)
class ClipboardHistoryHuntTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val manager get() = latinIME.clipboardHistoryManager
    private val cm get() = latinIME.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private val dao get() = ClipboardDao.getInstance(latinIME)!!

    @BeforeTest fun clean() {
        dao.clear()
        val ei = EditorInfo().apply { inputType = android.text.InputType.TYPE_CLASS_TEXT }
        latinIME.mSettings.loadSettings(latinIME, java.util.Locale.ENGLISH, InputAttributes(ei, false, latinIME.packageName))
    }

    @Test fun plainClipIsStored() { // control for the tests below
        cm.setPrimaryClip(ClipData.newPlainText("x", "plain"))
        manager.onPrimaryClipChanged()
        val sv = latinIME.mSettings.current
        assertEquals(1, dao.count(), "hist=${sv.mClipboardHistoryEnabled} incog=${sv.mIncognitoModeEnabled} nl=${sv.mInputAttributes.mNoLearning} pw=${sv.mInputAttributes.mIsPasswordField} clip=${cm.primaryClip}")
    }

    private fun sensitiveClip(text: String, mime: String = "text/plain", uri: Uri? = null): ClipData {
        val d = ClipDescription("x", arrayOf(mime))
        d.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        return ClipData(d, if (uri != null) ClipData.Item(uri) else ClipData.Item(text))
    }

    @Test fun sensitiveTextClipIsNotStored() {
        cm.setPrimaryClip(sensitiveClip("hunter2"))
        manager.onPrimaryClipChanged()
        assertEquals(0, dao.count())
    }

    @Test fun sensitiveClipIsNotInPasteChip() {
        latinIME.prefs().edit { putBoolean(dev.vibeboard.strip.PasteStrip.PREF, true) }
        cm.setPrimaryClip(ClipData.newPlainText("x", "plain text"))
        manager.onPrimaryClipChanged()
        val control = manager.vbPasteChip(EditorInfo(), false, FrameLayout(latinIME))
        assertNotNull(control, "control: an ordinary clip gets a chip")
        assertEquals("plain text", control.findViewById<TextView>(R.id.clipboard_suggestion_text).text.toString())
        cm.setPrimaryClip(sensitiveClip("hunter2"))
        manager.onPrimaryClipChanged()
        val chip = manager.vbPasteChip(EditorInfo(), false, FrameLayout(latinIME))
        val shown = chip?.findViewById<TextView>(R.id.clipboard_suggestion_text)?.text?.toString() ?: ""
        assertTrue(!shown.contains("hunter2"), shown)
    }

    @Test fun textClipIsNotMistakenForAnImageWithTheSameLabel() {
        dao.insertNewEntry(1000L, false, "Screenshot", "abc.png", listOf("image/png"), null)
        dao.addClip(2000L, false, "Screenshot")
        assertEquals(2, dao.count())
    }

    @Test fun aRereadOlderClipDoesNotMoveAnEntryBack() {
        dao.addClip(Long.MAX_VALUE / 2, false, "abc")
        dao.addClip(500L, false, "abc") // the same clip, read again when the keyboard starts
        assertEquals(Long.MAX_VALUE / 2, dao.getAt(0).timeStamp)
    }

    @Test fun anOversizedTextClipIsNotStored() {
        dao.addClip(System.currentTimeMillis(), false, "a".repeat(3_000_000))
        assertEquals(0, dao.count())
    }
}
