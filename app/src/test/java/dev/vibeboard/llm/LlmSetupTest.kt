// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.content.Context
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** The optional language model step of the setup wizard, and the entry on the main settings screen. */
@RunWith(RobolectricTestRunner::class)
class LlmSetupTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private fun prefs() = ctx.getSharedPreferences("llm-setup-test-" + System.nanoTime(), Context.MODE_PRIVATE)

    @Test fun theStepIsOfferedOnceAndNotWhenAModelIsImported() {
        val p = prefs()
        assertTrue(LlmSetup.offerStep(p, modelInstalled = false))
        assertTrue(LlmSetup.offerStep(p, modelInstalled = false), "still offered until it was opened and left")
        assertFalse(LlmSetup.offerStep(p, modelInstalled = true), "never when a model is there")
        LlmSetup.markSeen(p)                                   // skipped or done
        assertFalse(LlmSetup.offerStep(p, modelInstalled = false), "shown once")
        assertFalse(LlmSetup.offerStep(p, modelInstalled = true))
    }

    @Test fun aTripToTheDownloadPageReopensTheModelStepUntilItIsShownAgain() {
        val p = prefs()
        assertFalse(LlmSetup.browserTripPending(p, modelInstalled = false))
        LlmSetup.markBrowserTrip(p)
        assertTrue(LlmSetup.browserTripPending(p, modelInstalled = false), "the setup opens at the step with the import button")
        assertFalse(LlmSetup.browserTripPending(p, modelInstalled = true), "not when the model is already there")
        LlmSetup.endBrowserTrip(p)                             // the step was shown again
        assertFalse(LlmSetup.browserTripPending(p, modelInstalled = false))
        assertEquals(emptySet<String>(), p.all.keys, "nothing stays stored")
        LlmSetup.endBrowserTrip(p)                             // harmless when nothing is stored
    }

    @Test fun skippingChangesNothingElse() {
        val p = prefs()
        LlmSetup.markSeen(p)
        assertEquals(setOf(LlmSetup.PREF_SEEN), p.all.keys, "only the seen flag is written")
        assertFalse(LlmPrefs.shadowEnabled(p, modelInstalled = false), "the measurement switch stays off without a model")
    }

    @Test fun summaryIsNoneKnownOrUnverified() {
        val f = File("m.gguf")
        assertEquals(LlmSetup.Summary.NONE, LlmSetup.summary(null))
        assertEquals(LlmSetup.Summary.KNOWN, LlmSetup.summary(InstalledModel(f, 1, "a".repeat(64), ModelCatalog.default)))
        assertEquals(LlmSetup.Summary.UNVERIFIED, LlmSetup.summary(InstalledModel(f, 1, "b".repeat(64), null)))
    }

    @Test fun stateAfterAnImportIsReadWithoutCreatingAnEngine() {
        val dir = File(ctx.filesDir, "llm-setup-" + System.nanoTime())
        assertEquals(null, ModelStore.installedIn(dir), "nothing created, nothing found")
        assertFalse(dir.exists(), "reading the state creates no directory")
        val bytes = "GGUF".toByteArray() + ByteArray(2000) { it.toByte() }
        val sha = java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
        val pinned = PinnedModel("t", "Test model", "t.gguf", bytes.size.toLong(), sha, "https://example.invalid/t")
        val store = ModelStore(dir, listOf(pinned))
        val r = store.stage({ bytes.inputStream() }, "t.gguf", bytes.size.toLong())
        assertTrue(r is ImportResult.Verified)
        assertNotNull(store.install(r.staged))
        val after = ModelStore.installedIn(dir, listOf(pinned))
        assertEquals("Test model", after?.known?.title)
        assertEquals(LlmSetup.Summary.KNOWN, LlmSetup.summary(after))
        assertFalse(LlmSetup.offerStep(prefs(), modelInstalled = ModelStore.looksInstalled(dir)), "no step once imported")
    }

    @Test fun theOfferedFileIsTheCatalogDefaultWithAPinnedLink() {
        val m = ModelCatalog.default
        assertEquals("LFM2.5-350M-Q4_K_M.gguf", m.fileName)
        assertTrue(m.downloadUrl.startsWith("https://huggingface.co/") && m.downloadUrl.endsWith(m.fileName))
        assertTrue(m.downloadUrl.contains(ModelCatalog.COMMIT))
    }
}
