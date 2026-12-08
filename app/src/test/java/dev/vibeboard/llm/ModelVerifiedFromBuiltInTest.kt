// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.content.Context
import java.io.ByteArrayInputStream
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

/**
 * "Verified" comes from the app's own list of known models (hash and size) and from nothing else. A hash that a backup's own settings remember may only tell whether the model file
 * in the same zip is intact; it never makes the model verified.
 */
@RunWith(RobolectricTestRunner::class)
class ModelVerifiedFromBuiltInTest {
    private val ctx get() = RuntimeEnvironment.getApplication()
    private fun sha(b: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it) }
    private fun tmp(name: String) = File(ctx.cacheDir, name + System.nanoTime()).also { it.mkdirs() }

    @Test fun anInfoFileNamingAKnownHashWithAnotherSizeIsNotVerified() {
        val dir = tmp("info-size")
        File(dir, "model.gguf").writeBytes(ByteArray(10))
        File(dir, "model.info").writeText(ModelCatalog.default.sha256 + "\n10\n")   // the listed hash, a file that is not the listed size
        val m = assertNotNull(ModelStore.installedIn(dir))
        assertFalse(InstalledModel.isVerifiedModel(m.sha256, m.sizeBytes))
        assertFalse(m.verified, "the catalog entry matched by hash alone must not decide")
    }

    @Test fun aRestoredModelThatTheBuiltInListDoesNotKnowInstallsUnverifiedWhateverTheMemoSays() {
        val bytes = GgufTestFile.bytes(vocab = 60, seed = 4242)
        val memoSha = sha(bytes)   // the crafted settings of a backup name exactly this file: not in the built-in list
        assertFalse(InstalledModel.isVerifiedModel(memoSha, bytes.size.toLong()))
        val prefs = ctx.getSharedPreferences("verified-test-" + System.nanoTime(), Context.MODE_PRIVATE)
        prefs.edit().putString(ModelMemo.SHA, memoSha).putLong(ModelMemo.SIZE, bytes.size.toLong()).putString(ModelMemo.FILE, ModelCatalog.default.fileName).putString(ModelMemo.NAME, ModelCatalog.default.title).commit()
        val staged = assertNotNull(ModelZip.stage(ctx, ByteArrayInputStream(bytes), prefs.getString(ModelMemo.SHA, null)), "an intact file is restored")
        val store = ModelStore(tmp("restore-dir"))
        val installed = assertNotNull(store.install(staged))
        assertEquals(memoSha, installed.sha256)
        assertFalse(installed.verified, "only the built-in list verifies")
        assertNull(installed.known)
        assertFalse(LlmSetup.summary(installed) == LlmSetup.Summary.KNOWN)
    }

    @Test fun aMemoHashThatDoesNotMatchTheFileDropsTheModel() {
        val bytes = GgufTestFile.bytes(vocab = 61, seed = 99)
        assertNull(ModelZip.stage(ctx, ByteArrayInputStream(bytes), ModelCatalog.default.sha256), "the memo names a listed model, the file is another one")
        assertNull(ModelZip.stage(ctx, ByteArrayInputStream(bytes), null))
        assertNull(ModelZip.stage(ctx, ByteArrayInputStream(bytes), "f".repeat(64)))
    }

    @Test fun theBuiltInListStillVerifiesItsOwnFiles() {
        val d = ModelCatalog.default
        assertTrue(InstalledModel.isVerifiedModel(d.sha256, d.sizeBytes))
        assertTrue(InstalledModel(File("m"), d.sizeBytes, d.sha256, d).verified)
    }
}
