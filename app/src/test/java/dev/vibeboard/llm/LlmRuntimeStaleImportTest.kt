// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import java.io.File
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/**
 * The first "is a model installed?" question of a process (what the keyboard asks on the first suggestion) removes the
 * hidden partial file of an import that was cut off by the app being killed; it does not start an engine or touch an
 * import that is running in this process.
 */
@RunWith(RobolectricTestRunner::class)
class LlmRuntimeStaleImportTest {
    private class Blocking(val reading: CountDownLatch, val release: CountDownLatch) : InputStream() {
        private var sent = false
        override fun read(): Int = throw UnsupportedOperationException()
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (!sent) { sent = true; val g = GgufTestFile.bytes(); g.copyInto(b, off); return g.size }
            reading.countDown(); release.await(); return -1
        }
    }

    @Test fun firstModelCheckRemovesStalePartialFilesButNotARunningImport() {
        val app = RuntimeEnvironment.getApplication()
        val dir = File(app.filesDir, "llm")
        val store = ModelStore(dir)   // like the settings screen: made before the leftovers appear
        File(dir, ".import-123456789").writeBytes(ByteArray(200_000))   // from a process that was killed
        val reading = CountDownLatch(1)
        val release = CountDownLatch(1)
        var staged: ImportResult? = null
        val t = Thread { staged = store.stage({ Blocking(reading, release) }, "x.gguf") }
        t.start()
        assertTrue(reading.await(5, TimeUnit.SECONDS))
        fun partials() = dir.listFiles()!!.filter { it.name.startsWith(".import-") }
        assertEquals(2, partials().size)

        LlmRuntime.modelChanged(app)   // forget what an earlier test in this JVM cached
        assertFalse(LlmRuntime.modelInstalled(app), "no model")
        val end = System.currentTimeMillis() + 5000
        while (partials().size > 1 && System.currentTimeMillis() < end) Thread.sleep(5)
        assertEquals(1, partials().size, "the stale file is gone, the running import's file is not")
        assertTrue(partials().none { it.name == ".import-123456789" })

        release.countDown()
        t.join(5000)
        assertTrue(staged is ImportResult.Unknown, staged.toString())
        assertEquals(1, partials().size)
        store.discard((staged as ImportResult.Unknown).staged)
        assertTrue(partials().isEmpty())
    }
}
