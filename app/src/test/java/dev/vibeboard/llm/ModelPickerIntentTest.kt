// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.app.Activity
import android.content.Intent
import android.net.Uri
import helium314.keyboard.latin.R
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The model import: where the system picker starts and what it lists, how the browser is opened from the setup step, and what the "model added" screen says. */
@RunWith(RobolectricTestRunner::class)
class ModelPickerIntentTest {
    @Suppress("DEPRECATION")
    private fun initial(i: Intent): Uri? = i.getParcelableExtra("android.provider.extra.INITIAL_URI")

    @Test fun thePickerStartsInDownloadsAndListsWhatAModelFileCanBe() {
        assertEquals("content://com.android.externalstorage.documents/document/primary%3ADownload", downloadsUri.toString())
        val i = pickModelIntent
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, i.action)
        assertTrue(i.hasCategory(Intent.CATEGORY_OPENABLE))
        assertEquals("*/*", i.type)
        assertEquals(downloadsUri, initial(i))
        val types = i.getStringArrayExtra(Intent.EXTRA_MIME_TYPES)!!.toList()
        // the system does not know .gguf: such a file is "application/octet-stream"; the APK (and everything else) is not listed
        assertTrue("application/octet-stream" in types)
        assertFalse("*/*" in types)
        assertFalse("application/vnd.android.package-archive" in types)
        assertFalse(types.any { it.startsWith("image/") || it.startsWith("text/") })
    }

    @Test fun showAllFilesHidesNothing() {
        val i = pickAnyFileIntent
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, i.action)
        assertNull(i.getStringArrayExtra(Intent.EXTRA_MIME_TYPES))
        assertEquals("*/*", i.type)
        assertEquals(downloadsUri, initial(i))
    }

    @Test fun theBrowserOpensInTheTaskOfTheActivityThatAsked() {
        val url = "https://example.org/releases"
        val activity = Robolectric.buildActivity(Activity::class.java).get()
        val fromActivity = browserIntent(activity, url)
        assertEquals(0, fromActivity.flags and Intent.FLAG_ACTIVITY_NEW_TASK, "Back from the browser must land on the screen that opened it")
        assertEquals(Intent.ACTION_VIEW, fromActivity.action)
        assertEquals(url, fromActivity.data.toString())
        // a context that is not an activity has no task to join
        val fromApp = browserIntent(RuntimeEnvironment.getApplication(), url)
        assertNotEquals(0, fromApp.flags and Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    @Test fun theModelAddedScreenSaysWhatIsOnNow() {
        val ctx = RuntimeEnvironment.getApplication()
        assertEquals("Turned on just now.", ctx.getString(R.string.vb_model_on_state_on))
        assertEquals("On.", ctx.getString(R.string.vb_model_on_state_already))
        assertTrue(ctx.getString(R.string.vb_model_on_state_user).startsWith("You had this off"))
        for (id in listOf(R.string.vb_model_on_text, R.string.vb_model_on_state_on, R.string.vb_model_on_state_already, R.string.vb_model_on_state_user))
            assertFalse(ctx.getString(id).contains("already", ignoreCase = true), "the screen does not say \"already\"")
    }
}
