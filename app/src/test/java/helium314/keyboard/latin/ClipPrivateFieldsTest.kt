// SPDX-License-Identifier: GPL-3.0-only
package helium314.keyboard.latin

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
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
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** "Keep clips copied in incognito fields" (vb_clip_private_fields, off by default): a clip copied in an incognito or no-learning field goes into the history only with it on; never from a password field or a clip marked sensitive. */
@RunWith(RobolectricTestRunner::class)
class ClipPrivateFieldsTest {
    private val latinIME = Robolectric.setupService(LatinIME::class.java)
    private val manager get() = latinIME.clipboardHistoryManager
    private val cm get() = latinIME.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
    private val dao get() = ClipboardDao.getInstance(latinIME)!!

    @BeforeTest fun clean() { dao.clear() }

    private fun field(keep: Boolean, inputType: Int = InputType.TYPE_CLASS_TEXT, imeOptions: Int = 0, incognitoSwitch: Boolean = false) {
        latinIME.prefs().edit { putBoolean(Settings.PREF_VB_CLIP_PRIVATE_FIELDS, keep); putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, incognitoSwitch) }
        val ei = EditorInfo().apply { this.inputType = inputType; this.imeOptions = imeOptions }
        latinIME.mSettings.loadSettings(latinIME, java.util.Locale.ENGLISH, InputAttributes(ei, false, latinIME.packageName))
    }

    private fun copy(text: String, sensitive: Boolean = false) {
        org.robolectric.shadows.ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1)) // every copy gets its own time stamp, as on a phone (the test clock stands still otherwise)
        val d = ClipDescription("x", arrayOf("text/plain"))
        if (sensitive) d.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
        cm.setPrimaryClip(ClipData(d, ClipData.Item(text)))
        manager.onPrimaryClipChanged()
    }

    private val noLearning = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING

    @Test fun `off by default`() {
        latinIME.prefs().edit { remove(Settings.PREF_VB_CLIP_PRIVATE_FIELDS) }
        latinIME.mSettings.loadSettings(latinIME, java.util.Locale.ENGLISH, InputAttributes(EditorInfo(), false, latinIME.packageName))
        assertFalse(latinIME.mSettings.current.mVbClipPrivateFields)
    }

    @Test fun `an incognito field records nothing with the switch off, as before`() {
        field(keep = false, imeOptions = noLearning)
        copy("from an incognito tab")
        assertEquals(0, dao.count())
        field(keep = false, incognitoSwitch = true)
        copy("with the incognito switch")
        assertEquals(0, dao.count())
    }

    @Test fun `with the switch on, a clip copied in an incognito or no-learning field is kept`() {
        field(keep = true, imeOptions = noLearning)
        assertEquals(true, latinIME.mSettings.current.mInputAttributes.mNoLearning, "the field is a no-learning field")
        copy("from an incognito tab")
        assertEquals(1, dao.count())
        field(keep = true, incognitoSwitch = true)
        assertEquals(true, latinIME.mSettings.current.mIncognitoModeEnabled, "the keyboard is in incognito")
        copy("with the incognito switch")
        assertEquals(2, dao.count())
    }

    @Test fun `with the switch on, a password field and a clip marked sensitive still record nothing`() {
        field(keep = true, inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, imeOptions = noLearning)
        copy("a password")
        assertEquals(0, dao.count())
        field(keep = true, imeOptions = noLearning)
        copy("a sensitive clip", sensitive = true)
        assertEquals(0, dao.count())
        field(keep = true)
        copy("an ordinary clip") // control
        assertEquals(1, dao.count(), "stamp ${cm.primaryClipDescription?.timestamp} kept ${latinIME.prefs().getLong(dev.vibeboard.personal.PrivateClipMark.PREF, 0L)}")
    }
}
