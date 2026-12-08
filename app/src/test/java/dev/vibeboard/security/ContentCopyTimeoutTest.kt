// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.security

import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import helium314.keyboard.latin.common.FileUtils
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A content provider that never delivers bytes must not hang the caller (the exported settings activity copies a dictionary on its main thread). */
@RunWith(RobolectricTestRunner::class)
class ContentCopyTimeoutTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    /** A stream that blocks in read() until it is closed (or forever). */
    private class Silent : InputStream() {
        val closed = CountDownLatch(1)
        override fun read(): Int { closed.await(); return -1 }
        override fun read(b: ByteArray, off: Int, len: Int): Int { closed.await(); return -1 }
        override fun close() { closed.countDown() }
    }

    @Test(timeout = 25000) fun aSilentProviderTimesOutAsAnIoError() {
        val uri = Uri.parse("content://silent.provider/a.dict")
        shadowOf(ctx.contentResolver).registerInputStream(uri, Silent())
        val out = File(ctx.cacheDir, "temp_silent_test"); out.delete()
        val t0 = System.currentTimeMillis()
        assertFailsWith<IOException> { FileUtils.copyContentUriToNewFile(uri, ctx, out, 1000L, 700L) }
        assertTrue(System.currentTimeMillis() - t0 < 15000)
        assertFalse(out.exists())
    }
}
