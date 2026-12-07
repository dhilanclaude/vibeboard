// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.net.Uri
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * the settings activity is re-created on a configuration change (no configChanges in the manifest), which cancels the screen's coroutine scope
 * while a model is being copied. The copy runs on to the end, but nobody receives the result: the staged file stays "live" (never cleaned in this process).
 */
@RunWith(RobolectricTestRunner::class)
class ImportRotationTest {
    @Test fun aCopyCutOffByAConfigurationChangeLeavesNoHiddenCopyBehind() {
        val app = RuntimeEnvironment.getApplication()
        val dir = File(app.filesDir, "vbhunt3c-llm").apply { deleteRecursively(); mkdirs() }
        val src = File(app.cacheDir, "unknown-model.gguf").apply { writeBytes(GgufTestFile.bytes(vocab = 10, seed = 77, tensorElements = 200_000L)) }
        val store = ModelStore(dir)
        val job = Job()
        val scope = CoroutineScope(Dispatchers.Default + job)
        var calls = 0
        // the store is asked for by the import: once for the first state, then once inside the copy; the rotation comes at that moment
        val imp = ModelImport(app, scope, { if (++calls == 2) job.cancel(); store }, {}, turnOn = false)
        imp.start(Uri.fromFile(src))
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end && dir.list()?.none { it.startsWith(".import-") } != false) Thread.sleep(20)   // the copy has begun
        Thread.sleep(1500)   // and has finished
        // the person re-opens the screen: a new import object, a new store on the same folder, and the usual clean-up of leftovers
        ModelStore.cleanStale(dir)
        ModelStore(dir)
        val left = dir.list()!!.filter { it.startsWith(".import-") }
        assertTrue(left.isEmpty(), "a full hidden copy of the picked file stays on the disk for the life of the process: $left")
    }
}
