// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.net.Uri
import android.os.Looper
import java.io.File
import org.junit.Before
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import kotlin.test.Test
import kotlin.test.assertNotNull
import kotlin.test.assertNotSame
import kotlin.test.assertNull
import kotlin.test.assertSame

/**
 * The model import must outlive the activity being re-created (a rotation right after picking the file lost the result: the wizard still offered "Continue without a model" with
 * the model installed) and must be dropped when its screen is left for good, so that an old result is not shown the next time.
 */
@RunWith(RobolectricTestRunner::class)
class ModelImportHolderTest {
    private val app get() = RuntimeEnvironment.getApplication()
    @Before fun clean() { ModelImportHolder.clear() }

    private fun make(store: ModelStore) = { scope: kotlinx.coroutines.CoroutineScope -> ModelImport(app, scope, { store }, {}, turnOn = false) }

    @Test fun theSameImportComesBackAfterARecreationAndTheResultOfACopyThatRanAcrossItIsThere() {
        val dir = File(app.filesDir, "vbhunt18b-llm").apply { deleteRecursively(); mkdirs() }
        val src = File(app.cacheDir, "unknown-model18b.gguf").apply { writeBytes(GgufTestFile.bytes(vocab = 10, seed = 78, tensorElements = 200_000L)) }
        val store = ModelStore(dir)
        val first = ModelImportHolder.get("wizard", make(store))
        ModelImportHolder.hold("wizard")
        first.start(Uri.fromFile(src))
        // the rotation: the old screen goes, the new one asks at once
        ModelImportHolder.release("wizard", recreating = true)
        val second = ModelImportHolder.get("wizard", make(store))
        ModelImportHolder.hold("wizard")
        assertSame(first, second, "the new screen sees the import that is running")
        val end = System.currentTimeMillis() + 10_000
        while (System.currentTimeMillis() < end && second.staged == null) { shadowOf(Looper.getMainLooper()).idle(); Thread.sleep(20) }
        assertNotNull(second.staged, "the result of the copy (an unknown file waiting for the question) reaches the screen that is shown after the rotation")
        ModelImportHolder.release("wizard", recreating = false)
    }

    @Test fun anImportIsDroppedWhenItsScreenIsLeftForGood() {
        val store = ModelStore(File(app.filesDir, "vbhunt18b-llm2").apply { deleteRecursively(); mkdirs() })
        val a = ModelImportHolder.get("live", make(store))
        ModelImportHolder.hold("live")
        ModelImportHolder.hold("live")   // a second row of the same screen
        ModelImportHolder.release("live", recreating = false)
        assertSame(a, ModelImportHolder.get("live", make(store)), "still used by the other row")
        ModelImportHolder.release("live", recreating = false)
        assertNotSame(a, ModelImportHolder.get("live", make(store)), "left for good: a new import, no old result")
    }

    @Test fun anImportKeptForARecreationIsDroppedWhenNobodyComesBack() {
        val store = ModelStore(File(app.filesDir, "vbhunt18b-llm3").apply { deleteRecursively(); mkdirs() })
        val a = ModelImportHolder.get("comparison", make(store))
        ModelImportHolder.hold("comparison")
        ModelImportHolder.release("comparison", recreating = true)
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ModelImportHolder.RECREATION_GRACE_MS + 100))
        assertNotSame(a, ModelImportHolder.get("comparison", make(store)))
    }
}
