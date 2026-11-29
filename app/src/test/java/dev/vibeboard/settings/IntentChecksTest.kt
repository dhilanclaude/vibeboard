// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.settings

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.common.FileUtils
import helium314.keyboard.settings.SettingsDestination
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.io.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the exported settings activities take from an intent that another app sent: checked, and a bad one is refused, never a crash. */
@RunWith(RobolectricTestRunner::class)
class IntentChecksTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    class Hostile : ContentProvider() {
        override fun onCreate() = true
        override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?): Cursor? = null
        override fun getType(u: Uri): String? = null
        override fun insert(u: Uri, v: ContentValues?): Uri? = null
        override fun delete(u: Uri, s: String?, a: Array<String>?) = 0
        override fun update(u: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0
        override fun openFile(u: Uri, mode: String): ParcelFileDescriptor? = when (u.lastPathSegment) {
            "refuses.dict" -> throw SecurityException("not yours")
            "broken.dict" -> throw IllegalStateException("broken")
            "big.dict" -> ParcelFileDescriptor.open(File(System.getProperty("java.io.tmpdir"), "vb_big_test.bin"), ParcelFileDescriptor.MODE_READ_ONLY)
            "small.dict" -> ParcelFileDescriptor.open(File(System.getProperty("java.io.tmpdir"), "vb_small_test.bin"), ParcelFileDescriptor.MODE_READ_ONLY)
            else -> null
        }
    }

    @Test fun destinationOnlyOfKnownScreens() {
        assertEquals(SettingsDestination.VibeboardData, IntentChecks.destination(SettingsDestination.VibeboardData))
        assertNull(IntentChecks.destination("no_such_screen"))
        assertNull(IntentChecks.destination("colors/"))              // needs an argument: would crash the navigation
        assertNull(IntentChecks.destination(SettingsDestination.Debug))
        assertNull(IntentChecks.destination(null as String?))
        for (d in IntentChecks.destinations) assertFalse(d.endsWith("/"))
    }

    @Test fun extrasOfTheWrongTypeAreNoExtras() {
        assertNull(IntentChecks.destination(Intent().putExtra("vb_destination", 5)))
        assertNull(IntentChecks.destination(Intent().putExtra("vb_destination", "x/../y")))
        assertEquals("about", IntentChecks.destination(Intent().putExtra("vb_destination", "about")))
        assertFalse(IntentChecks.spellchecker(Intent().putExtra("spellchecker", "yes")))
        assertTrue(IntentChecks.spellchecker(Intent().putExtra("spellchecker", true)))
        assertNull(IntentChecks.destination(null as Intent?))
    }

    @Test fun onlyContentAddressesAreOpened() {
        assertNull(IntentChecks.dictUri(null))
        assertNull(IntentChecks.dictUri(Uri.parse("file:///data/data/x/files/secret.dict")))
        assertNull(IntentChecks.dictUri(Uri.parse("http://example.org/a.dict")))
        assertNull(IntentChecks.dictUri(Uri.parse("content:///a.dict")))
        assertNull(IntentChecks.dictUri(Uri.parse("not a uri at all")))
        assertEquals("content://some.provider/a.dict", IntentChecks.dictUri(Uri.parse("content://some.provider/a.dict")).toString())
    }

    private fun copy(name: String, max: Long): File {
        Robolectric.buildContentProvider(Hostile::class.java).create("hostile.provider")
        val out = File(ctx.cacheDir, "temp_dict_test"); out.delete()
        FileUtils.copyContentUriToNewFile(Uri.parse("content://hostile.provider/$name"), ctx, out, max)
        return out
    }

    @Test fun aProviderThatRefusesOrBreaksIsAnIoErrorNotACrash() {
        assertFailsWith<IOException> { copy("refuses.dict", IntentChecks.MAX_DICT_BYTES) }
        assertFailsWith<IOException> { copy("broken.dict", IntentChecks.MAX_DICT_BYTES) }
        assertFailsWith<IOException> { copy("nothing.dict", IntentChecks.MAX_DICT_BYTES) }     // no stream at all
        assertFailsWith<IOException> { FileUtils.copyContentUriToNewFile(Uri.parse("content://no.such.provider/a.dict"), ctx, File(ctx.cacheDir, "t"), -1L) }
    }

    @Test fun aTooBigFileIsRefusedAndRemoved() {
        File(System.getProperty("java.io.tmpdir"), "vb_big_test.bin").writeBytes(ByteArray(3000))
        assertFailsWith<IOException> { copy("big.dict", 1000L) }
        assertFalse(File(ctx.cacheDir, "temp_dict_test").exists())
    }

    @Test fun aFileWithinTheLimitIsCopied() {
        File(System.getProperty("java.io.tmpdir"), "vb_small_test.bin").writeBytes(ByteArray(500) { 7 })
        assertEquals(500L, copy("small.dict", 1000L).length())
    }
}
