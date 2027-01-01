// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Looper
import android.os.PersistableBundle
import android.text.InputType
import android.view.inputmethod.EditorInfo
import androidx.core.content.edit
import helium314.keyboard.latin.database.ClipboardDao
import helium314.keyboard.latin.settings.Settings
import helium314.keyboard.latin.utils.prefs
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A clip copied again moves to the top of the history, from an incognito field only with "Repeat copies in incognito fields move the clip to the top" (vb_clip_move_incognito, off by default); the clear button asks first ("Ask before clearing the clipboard", vb_clip_confirm_clear). */
@RunWith(RobolectricTestRunner::class)
class ClipMoveAndClearTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val manager get() = latinIME.clipboardHistoryManager
    private val cm get() = latinIME.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private val dao get() = ClipboardDao.getInstance(latinIME)!!
    private val noLearning = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING

    private fun field(imeOptions: Int = 0, inputType: Int = InputType.TYPE_CLASS_TEXT, confirm: Boolean? = null, move: Boolean? = null) {
        latinIME.prefs().edit {
            if (confirm == null) remove(Settings.PREF_VB_CLIP_CONFIRM_CLEAR) else putBoolean(Settings.PREF_VB_CLIP_CONFIRM_CLEAR, confirm)
            if (move == null) remove(Settings.PREF_VB_CLIP_MOVE_INCOGNITO) else putBoolean(Settings.PREF_VB_CLIP_MOVE_INCOGNITO, move)
        }
        val ei = EditorInfo().apply { this.inputType = inputType; this.imeOptions = imeOptions }
        latinIME.mSettings.loadSettings(latinIME, java.util.Locale.ENGLISH, InputAttributes(ei, false, latinIME.packageName))
    }

    private fun copy(text: String, sensitive: Boolean = false) {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1)) // every copy gets its own time stamp, as on a phone
        val d = ClipDescription("x", arrayOf("text/plain"))
        if (sensitive) d.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        cm.setPrimaryClip(ClipData(d, ClipData.Item(text)))
        manager.onPrimaryClipChanged()
    }

    private fun order() = dao.getAll().map { it.text }

    @BeforeTest fun threeClips() {
        dao.clear()
        // the test's clips are stamped with the time since boot and the retention is measured on the wall clock
        dev.vibeboard.personal.ClipRetention.write(latinIME.prefs(), 10, dev.vibeboard.personal.ClipRetention.FOREVER)
        field()
        for (t in listOf("a", "b", "c")) copy(t)
        assertEquals(listOf<String?>("c", "b", "a"), order())
    }

    @Test fun `a clip copied again moves to the top`() { copy("a"); assertEquals(listOf<String?>("a", "c", "b"), order()) }

    @Test fun `the incognito move switch is off by default`() = assertFalse(latinIME.mSettings.current.mVbClipMoveIncognito)

    @Test fun `with the switch off an incognito copy changes nothing, as before`() {
        field(imeOptions = noLearning)
        copy("a")
        assertEquals(listOf<String?>("c", "b", "a"), order())
        copy("new, from an incognito field")
        assertEquals(listOf<String?>("c", "b", "a"), order())
        field(move = false) // an ordinary field still moves a repeat, whatever the switch says
        copy("a")
        assertEquals(listOf<String?>("a", "c", "b"), order())
    }

    @Test fun `with the switch on, also from an incognito field, which still adds nothing new`() {
        field(imeOptions = noLearning, move = true)
        copy("a")
        assertEquals(listOf<String?>("a", "c", "b"), order())
        copy("new, from an incognito field")
        assertEquals(listOf<String?>("a", "c", "b"), order())
        manager.onDestroy(); manager.onCreate() // the keyboard starts again with that clip on the clipboard
        assertEquals(listOf<String?>("a", "c", "b"), order(), "nor later")
    }

    @Test fun `not from a password field, and not a clip whose sensitive mark counts, with the switch on or off`() {
        for (move in listOf(true, false)) {
            field(inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, move = move)
            copy("a")
            field(move = move)
            copy("b", sensitive = true)
            field(imeOptions = noLearning, move = move)
            copy("b", sensitive = true)
            assertEquals(listOf<String?>("c", "b", "a"), order(), "move=$move")
        }
    }

    @Test fun `a file that may only move an entry is not added and leaves no file`() {
        val uri = Uri.parse("content://test/pic")
        val d = ClipDescription("pic", arrayOf("image/png"))
        fun give() = shadowOf(latinIME.contentResolver).registerInputStream(uri, byteArrayOf(1, 2, 3).inputStream())
        give(); dao.addClipUri(10_000_000L, false, uri, d, latinIME, onlyMove = true)
        assertEquals(3, dao.count())
        assertFalse(java.io.File(latinIME.filesDir, "temp_clip").exists())
        assertEquals(0, ClipboardDao.clipFilesDir.listFiles()?.size ?: 0)
        give(); dao.addClipUri(1L, false, uri, d, latinIME)
        assertEquals("pic", order().last())
        give(); dao.addClipUri(20_000_000L, false, uri, d, latinIME, onlyMove = true)
        assertEquals("pic", order().first())
        assertEquals(4, dao.count())
    }

    private fun dialog(): AlertDialog {
        val token = Robolectric.buildActivity(android.app.Activity::class.java).setup().get().window.decorView.windowToken
        return dev.vibeboard.personal.ClearClipsDialog.create(latinIME, token) { manager.clearHistory() }.also { it.show(); shadowOf(Looper.getMainLooper()).idle() }
    }

    @Test fun `the clear button asks by default and clears nothing itself`() {
        assertTrue(latinIME.mSettings.current.mVbClipConfirmClear)
        latinIME.vbClearClipboardHistory()
        assertEquals(3, dao.count())
    }

    @Test fun `with the switch off it clears at once`() {
        field(confirm = false)
        latinIME.vbClearClipboardHistory()
        assertEquals(0, dao.count())
    }

    @Test fun `only the Clear button of the question clears`() {
        var d = dialog()
        d.getButton(AlertDialog.BUTTON_NEGATIVE).performClick(); shadowOf(Looper.getMainLooper()).idle()
        assertFalse(d.isShowing); assertEquals(3, dao.count())
        d = dialog(); d.cancel(); shadowOf(Looper.getMainLooper()).idle() // Back, or a touch outside
        assertEquals(3, dao.count())
        d = dialog()
        d.getButton(AlertDialog.BUTTON_POSITIVE).performClick(); shadowOf(Looper.getMainLooper()).idle()
        assertFalse(d.isShowing); assertEquals(0, dao.count())
    }
}
