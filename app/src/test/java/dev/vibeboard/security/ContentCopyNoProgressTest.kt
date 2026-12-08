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
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The copy timeout is a no-progress timeout: a slow provider that keeps delivering completes, one that stalls fails. */
@RunWith(RobolectricTestRunner::class)
class ContentCopyNoProgressTest {
    private val ctx: Context = ApplicationProvider.getApplicationContext()

    /** delivers one byte every [gapMs] for [count] bytes, then ends (or, when [stall] is set, blocks until closed) */
    private class Dripping(val count: Int, val gapMs: Long, val stall: Boolean) : InputStream() {
        private var sent = 0
        private val closed = CountDownLatch(1)
        override fun read(): Int {
            if (sent >= count) { if (stall) { closed.await(); return -1 } else return -1 }
            Thread.sleep(gapMs)
            sent++
            return 'a'.code
        }
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val c = read()
            if (c < 0) return -1
            b[off] = c.toByte()
            return 1
        }
        override fun close() { closed.countDown() }
    }

    @Test(timeout = 20000) fun aSlowButSteadyProviderCompletesBeyondTheTimeout() {
        val uri = Uri.parse("content://slow.provider/a.dict")
        shadowOf(ctx.contentResolver).registerInputStream(uri, Dripping(8, 100L, stall = false))   // about 800 ms in total
        val out = File(ctx.cacheDir, "temp_slow_test"); out.delete()
        FileUtils.copyContentUriToNewFile(uri, ctx, out, -1L, 300L)   // 300 ms without a byte is the limit, not 300 ms in total
        assertTrue(out.exists())
        assertEquals(8L, out.length())
        out.delete()
    }

    @Test(timeout = 20000) fun aProviderThatStallsAfterSomeBytesFailsAndLeavesNothing() {
        val uri = Uri.parse("content://stalling.provider/a.dict")
        shadowOf(ctx.contentResolver).registerInputStream(uri, Dripping(3, 50L, stall = true))
        val out = File(ctx.cacheDir, "temp_stall_test"); out.delete()
        val t0 = System.currentTimeMillis()
        assertFailsWith<IOException> { FileUtils.copyContentUriToNewFile(uri, ctx, out, -1L, 400L) }
        assertTrue(System.currentTimeMillis() - t0 < 10000)
        assertFalse(out.exists())
    }
}
