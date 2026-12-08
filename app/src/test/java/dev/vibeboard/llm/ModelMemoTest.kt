// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.content.Context
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

/** Settings restored from a backup that name a language model which is not installed: the notice says which one; nothing is shown when the model is there. */
@RunWith(RobolectricTestRunner::class)
class ModelMemoTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private fun prefs() = ctx.getSharedPreferences("model-memo-test-" + System.nanoTime(), Context.MODE_PRIVATE)
    @org.junit.Before fun reset() { ModelMemo.restoreNotice = null }
    private val own =InstalledModel(File("m.gguf"), 229312224L, "ab".repeat(32), null)
    private val known = ModelProfiles.files.first().let { InstalledModel(File("k.gguf"), it.sizeBytes, it.sha256, null) }

    @Test fun aRestoredBackupWithoutTheModelNamesIt() {
        val old = prefs()
        ModelMemo.remember(old, own, "LFM2.5-350M-Q4_K_M.gguf")   // the phone the backup came from
        val restored = prefs().also { p -> p.edit().apply { old.all.forEach { (k, v) -> when (v) { is String -> putString(k, v); is Long -> putLong(k, v); is Boolean -> putBoolean(k, v) } } }.commit() }
        ModelMemo.afterRestore(restored, installed = null)
        val n = assertNotNull(ModelMemo.restoreNotice, "the dialog has something to say")
        assertEquals("LFM2.5-350M-Q4_K_M.gguf", n.name)
        assertEquals(229312224L, n.sizeBytes)
        assertEquals("LFM2.5-350M-Q4_K_M.gguf", n.file)
        assertEquals(n, ModelMemo.missing(restored, modelInstalled = false), "and so does the card on the main screen")
    }

    @Test fun aKnownModelIsNamedByItsTitle() {
        val p = prefs()
        ModelMemo.remember(p, known)
        val n = assertNotNull(ModelMemo.missing(p, false))
        assertEquals(known.displayName, n.name)
        assertEquals(known.sizeBytes, n.sizeBytes)
    }

    @Test fun nothingIsShownWhenTheModelIsInstalled() {
        val p = prefs()
        ModelMemo.remember(p, own, "m.gguf")
        ModelMemo.afterRestore(p, installed = own)
        assertNull(ModelMemo.restoreNotice)
        assertNull(ModelMemo.missing(p, modelInstalled = true))
        assertNull(ModelMemo.missing(prefs(), modelInstalled = false), "nothing was ever remembered")
    }

    @Test fun theInstalledModelWinsOverARestoredOne() {
        val p = prefs()
        ModelMemo.remember(p, own, "m.gguf")
        ModelMemo.sync(p, known)   // another model is installed here
        assertNull(ModelMemo.missing(p, modelInstalled = true))
        assertEquals(known.sha256, p.getString(ModelMemo.SHA, null))
    }

    @Test fun aModelImportedBeforeTheMemoryExistedIsRememberedByTheSync() {
        val p = prefs()
        ModelMemo.sync(p, own)
        assertEquals(own.sha256, p.getString(ModelMemo.SHA, null))
        assertEquals(229312224L, p.getLong(ModelMemo.SIZE, 0))
    }

    @Test fun deletingOnPurposeAsksForNothing() {
        val p = prefs()
        ModelMemo.remember(p, own, "m.gguf")
        ModelMemo.forget(p)
        assertNull(ModelMemo.missing(p, false))
        assertTrue(p.all.isEmpty(), "everything the memory wrote is gone")
    }

    @Test fun theWizardOffersTheModelStepAgainUntilTheNoticeIsLeft() {
        val p = prefs()
        ModelMemo.remember(p, own, "m.gguf")
        LlmSetup.markSeen(p)   // the old phone had gone through the step
        ModelMemo.acknowledge(p); p.edit().remove(ModelMemo.ACK).commit()   // the restore on the new phone: the notice is open again
        assertFalse(LlmSetup.modelStepDone(p, modelInstalled = false), "restored settings with a missing model: the step is offered again")
        assertTrue(LlmSetup.modelStepDone(p, modelInstalled = true))
        LlmSetup.markSeen(p)   // "Continue without a model"
        assertTrue(LlmSetup.modelStepDone(p, modelInstalled = false))
        assertNull(ModelMemo.missing(p, false), "and the card is gone too")
    }

    @Test fun leavingTheStepWithAModelInstalledStoresNoAcknowledgmentThatABackupWouldCarryToAPhoneWithoutIt() {
        val p = prefs()
        ModelMemo.remember(p, own, "m.gguf")
        LlmSetup.markSeen(p, modelInstalled = true)   // imported in the step, then "Continue"
        assertFalse(p.contains(ModelMemo.ACK))
        // an Android backup restore copies the preferences as they are (no afterRestore runs): the new phone has no model
        assertNotNull(ModelMemo.missing(p, modelInstalled = false), "the card asks for the model again")
        assertFalse(LlmSetup.modelStepDone(p, modelInstalled = false))
    }

    @Test fun anAcknowledgmentInsideTheFileDoesNotHideTheNotice() {
        val p = prefs()
        ModelMemo.remember(p, own, "m.gguf"); ModelMemo.acknowledge(p)
        ModelMemo.afterRestore(p, installed = null)
        assertNotNull(ModelMemo.restoreNotice)
        ModelMemo.restoreNotice = null
    }
}
