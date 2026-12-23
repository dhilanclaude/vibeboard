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

    private fun field(keep: Boolean, inputType: Int = InputType.TYPE_CLASS_TEXT, imeOptions: Int = 0, incognitoSwitch: Boolean = false, app: String? = null,
                      ignoreSensitive: Boolean? = null, apps: String? = null) {
        latinIME.prefs().edit {
            putBoolean(Settings.PREF_VB_CLIP_PRIVATE_FIELDS, keep); putBoolean(Settings.PREF_ALWAYS_INCOGNITO_MODE, incognitoSwitch)
            if (ignoreSensitive == null) remove(Settings.PREF_VB_CLIP_IGNORE_SENSITIVE) else putBoolean(Settings.PREF_VB_CLIP_IGNORE_SENSITIVE, ignoreSensitive)
            if (apps == null) remove(Settings.PREF_VB_CLIP_SENSITIVE_APPS) else putString(Settings.PREF_VB_CLIP_SENSITIVE_APPS, apps)
        }
        val ei = EditorInfo().apply { this.inputType = inputType; this.imeOptions = imeOptions; this.packageName = app }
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

    private val firefox = "org.mozilla.firefox"

    @Test fun `ignore the sensitive mark is off by default, with Password Store listed and checked`() {
        field(keep = true, imeOptions = noLearning, app = firefox)
        assertFalse(latinIME.mSettings.current.mVbClipIgnoreSensitive)
        assertEquals(dev.vibeboard.personal.SensitiveClipApps.PASSWORD_STORE.toSet(), latinIME.mSettings.current.mVbClipKeptMarks)
        copy("from a private tab", sensitive = true)
        assertEquals(0, dao.count(), "off: a sensitive clip stays out, as before")
    }

    private fun usageAccess(on: Boolean) = org.robolectric.Shadows.shadowOf(latinIME.getSystemService(Context.APP_OPS_SERVICE) as android.app.AppOpsManager)
        .setMode(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), latinIME.packageName,
            if (on) android.app.AppOpsManager.MODE_ALLOWED else android.app.AppOpsManager.MODE_IGNORED)

    /** [pkg] is brought to the front now (the app on screen when the next clip is copied) */
    private fun onScreen(pkg: String) = org.robolectric.Shadows.shadowOf(latinIME.getSystemService(Context.USAGE_STATS_SERVICE) as android.app.usage.UsageStatsManager)
        .addEvent(pkg, System.currentTimeMillis() - 100, dev.vibeboard.personal.ForegroundApp.RESUMED)

    @Test fun `with it on, a sensitive clip is kept, except from a checked app, never from a password field`() {
        // the test's clips are stamped with the time since boot and the retention is measured on the wall clock: with no limit, the steps of this test keep their clips
        dev.vibeboard.personal.ClipRetention.write(latinIME.prefs(), 10, dev.vibeboard.personal.ClipRetention.FOREVER)
        usageAccess(true)
        // Firefox's private tab: an incognito field and a clip marked sensitive; needs both switches
        onScreen(firefox)
        field(keep = true, imeOptions = noLearning, app = firefox, ignoreSensitive = true)
        copy("from a private tab", sensitive = true)
        assertEquals(1, dao.count())
        field(keep = false, imeOptions = noLearning, app = firefox, ignoreSensitive = true)
        copy("from a private tab, incognito fields not kept", sensitive = true)
        assertEquals(1, dao.count(), "the incognito field still needs its own switch")
        // Password Store on screen, as listed by default (checked): its mark counts, even though nothing was typed in it (the last field is Firefox's)
        for (p in dev.vibeboard.personal.SensitiveClipApps.PASSWORD_STORE) {
            onScreen(p)
            field(keep = false, app = firefox, ignoreSensitive = true)
            copy("a password from $p, box checked by default", sensitive = true)
            assertEquals(1, dao.count(), p)
        }
        // unchecked by the person: kept, whatever field the keyboard served last
        onScreen("app.passwordstore.agrahn")
        field(keep = false, app = firefox, ignoreSensitive = true, apps = "app.passwordstore.agrahn=0,dev.msfjarvis.aps=1")
        copy("a password, box unchecked", sensitive = true)
        assertEquals(2, dao.count())
        // the field's app does not count: Firefox on screen, a field of Password Store (checked) last served
        onScreen(firefox)
        field(keep = false, app = "app.passwordstore.agrahn", ignoreSensitive = true, apps = "app.passwordstore.agrahn=1")
        copy("copied in Firefox", sensitive = true)
        assertEquals(3, dao.count())
        // a password field: never
        field(keep = true, inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD, app = firefox, ignoreSensitive = true)
        copy("typed in a password field", sensitive = true)
        assertEquals(3, dao.count())
    }

    @Test fun `with it on but without usage access, every sensitive clip stays out`() {
        usageAccess(false)
        onScreen(firefox)
        field(keep = true, imeOptions = noLearning, app = firefox, ignoreSensitive = true)
        copy("from a private tab", sensitive = true)
        assertEquals(0, dao.count(), "no app known: the mark counts")
        copy("an ordinary clip") // control
        assertEquals(1, dao.count())
    }
}
