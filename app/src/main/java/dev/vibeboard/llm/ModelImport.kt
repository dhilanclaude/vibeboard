// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import helium314.keyboard.latin.R
import helium314.keyboard.latin.utils.getActivity
import helium314.keyboard.latin.utils.prefs
import helium314.keyboard.settings.dialogs.ConfirmationDialog
import helium314.keyboard.settings.dialogs.InfoDialog
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The model import shared by the settings screen and the setup wizard: copies the picked file into private storage
 * while hashing it (progress in [copiedBytes]), verifies size and SHA-256 against the pinned values, asks before
 * installing an unknown file, and tells the engine about the result. All state is Compose state.
 */
class ModelImport(
    private val ctx: Context,
    private val scope: CoroutineScope,
    private val storeOf: () -> ModelStore,
    /** what to tell the runtime after a model was installed or deleted (the main model by default; the comparison slot passes its own) */
    private val onChanged: () -> Unit = { LlmRuntime.modelChanged(ctx) },
    /** whether an installed model turns on what it needs ([ModelDependents]); the comparison slot does not */
    private val turnOn: Boolean = true,
) {
    private val store get() = storeOf()
    var installed by mutableStateOf(storeOf().installed())
        private set
    var copiedBytes by mutableStateOf<Long?>(null)
        private set
    /** a valid GGUF file that is not a known model, waiting for "use anyway" */
    var staged by mutableStateOf<StagedModel?>(null)
        private set
    /** the reason of the last failure, until dismissed */
    var message by mutableStateOf<String?>(null)
        private set
    /** the reason of the last failure, kept until the next import starts (the dialog is dismissed by the user) */
    var failure by mutableStateOf<String?>(null)
        private set
    /** how the last import ended: set when a model was installed, cleared when a new import starts */
    var justImported by mutableStateOf<InstalledModel?>(null)
        private set
    /** what the last import turned on (the screen that tells the user, with its undo); null when nothing changed or the user closed it */
    var turnedOn by mutableStateOf<List<TurnOnResult>?>(null)
        private set

    val busy get() = copiedBytes != null

    fun refresh() { installed = store.installed() }

    fun start(uri: Uri) {
        if (busy) return
        justImported = null
        failure = null
        scope.launch {
            copiedBytes = 0
            var got: ImportResult? = null
            val result = try { withContext(Dispatchers.IO + NonCancellable) {   // the copy finishes even when the screen is gone
                val cr = ctx.contentResolver
                var name: String? = null
                var size: Long? = null
                try {
                    cr.query(uri, null, null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            c.getColumnIndex(OpenableColumns.DISPLAY_NAME).let { if (it >= 0) name = c.getString(it) }
                            c.getColumnIndex(OpenableColumns.SIZE).let { if (it >= 0 && !c.isNull(it)) size = c.getLong(it) }
                        }
                    }
                } catch (_: Exception) {
                }
                got = try { store.stage({ cr.openInputStream(uri) ?: throw IOException("cannot open") }, name, size, { copiedBytes = it }) }
                catch (e: OutOfMemoryError) { ImportResult.Failed("not enough app memory to copy the file") }   // a phone with a tiny app heap: a message, not a crash
                got!!
            } } catch (e: CancellationException) {
                // the screen was re-created while copying (a rotation): nobody waits for the result, so no hidden copy may stay behind
                when (val r = got) { is ImportResult.Verified -> install(r.staged); is ImportResult.Unknown -> store.discard(r.staged); else -> {} }
                throw e
            }
            copiedBytes = null
            when (result) {
                is ImportResult.Verified -> install(result.staged)
                is ImportResult.Unknown -> staged = result.staged
                is ImportResult.Corrupt -> fail(result.reason)
                is ImportResult.NotAModel -> fail(result.reason)
                is ImportResult.NoSpace -> fail(result.reason)
                is ImportResult.Failed -> fail(ctx.getString(R.string.vb_llm_import_failed) + " (" + result.reason + ")")
            }
        }
    }

    fun confirmStaged() { staged?.let { staged = null; install(it) } }
    fun discardStaged() { staged?.let { store.discard(it); staged = null } }
    fun dismissMessage() { message = null }
    fun dismissTurnedOn() { turnedOn = null }

    /** after the model file was deleted elsewhere (the settings screen) */
    fun deleted() {
        store.delete(); installed = null; justImported = null; turnedOn = null
        if (turnOn) ModelMemo.forget(ctx.prefs())   // deleted on purpose: nothing to ask for again
        if (turnOn) ModelDependents.onModelRemoved(ctx)   // what the import turned on goes back; the user's own choices stay
        onChanged()
    }

    private fun fail(reason: String) { message = reason; failure = reason }

    private fun install(s: StagedModel) {
        installed = store.install(s)
        if (installed == null) fail(ctx.getString(R.string.vb_llm_import_failed))
        else {
            justImported = installed
            installed?.let { m -> if (turnOn) try { ModelMemo.remember(ctx.prefs(), m, s.sourceName) } catch (_: Throwable) {} }   // the settings remember which model this was (backups carry the settings, not the file)
            if (turnOn) try { ModelDependents.turnOn(ctx).let { r -> if (r.any { it.newly }) turnedOn = r } } catch (_: Throwable) {}   // before the runtime is told, so that it reads the new switches
        }
        onChanged()
    }
}

/**
 * Keeps each [ModelImport] alive while the activity is re-created (a rotation) and drops it when the screen that uses it is left for good. The import's state (progress, the result,
 * "what the import turned on") lives in the instance and its copy runs in [scope], which outlives the activity: with a scope and an instance owned by the composition, a rotation
 * right after picking the file finished the copy in an instance nobody looked at any more, and the new screen still offered "Continue without a model" with the model installed.
 * Main thread only.
 */
object ModelImportHolder {
    private class Entry(val import: ModelImport) { var users = 0 }
    private val entries = HashMap<String, Entry>()
    /** the copies run here: it is not cancelled with the screen */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    /** the import held for [key], made by [make] the first time */
    fun get(key: String, make: (CoroutineScope) -> ModelImport): ModelImport = entries.getOrPut(key) { Entry(make(scope)) }.import

    /** a screen starts using the import of [key] */
    fun hold(key: String) { entries[key]?.let { it.users++ } }

    /**
     * a screen stops using it. When the last one stops the import is dropped, except for a re-creation of the activity: then it is kept for a few seconds, for the screen that
     * comes back at once (and dropped if nobody does, so that an old result is not shown the next time the screen is opened).
     */
    fun release(key: String, recreating: Boolean) {
        val e = entries[key] ?: return
        e.users--
        if (e.users > 0) return
        if (!recreating) { entries.remove(key); return }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ if (entries[key] === e && e.users <= 0) entries.remove(key) }, RECREATION_GRACE_MS)
    }

    const val RECREATION_GRACE_MS = 5000L

    /** for tests */
    internal fun clear() { entries.clear() }
}

@Composable
private fun heldImport(key: String, make: (Context, CoroutineScope) -> ModelImport): ModelImport {
    val ctx = LocalContext.current
    val import = remember(key) { ModelImportHolder.get(key) { scope -> make(ctx.applicationContext, scope) } }
    androidx.compose.runtime.DisposableEffect(key) {
        ModelImportHolder.hold(key)
        onDispose { ModelImportHolder.release(key, recreating = ctx.getActivity()?.isChangingConfigurations == true) }
    }
    return import
}

@Composable
fun rememberModelImport(store: ModelStore): ModelImport = heldImport("wizard") { app, scope -> ModelImport(app, scope, { store }) }

/** The import into the comparison slot of the second model; it follows the slot when the roles are swapped. */
@Composable
fun rememberComparisonImport(): ModelImport =
    heldImport("comparison") { app, scope -> ModelImport(app, scope, { LlmRuntime.comparisonStoreFor(app) }, { LlmRuntime.comparisonChanged(app) }, turnOn = false) }

/** The import of the main model that follows the live slot when the roles are swapped. */
@Composable
fun rememberLiveImport(): ModelImport =
    heldImport("live") { app, scope -> ModelImport(app, scope, { LlmRuntime.get(app, app.prefs()).store }) }

/** The "use anyway" question and the failure message of [import]. */
@Composable
fun ModelImportDialogs(import: ModelImport) {
    import.staged?.let { s ->
        ConfirmationDialog(
            onDismissRequest = { import.discardStaged() },
            onConfirmed = { import.confirmStaged() },
            title = { androidx.compose.material3.Text(stringResource(R.string.vb_llm_unknown_title)) },
            content = { androidx.compose.material3.Text(stringResource(R.string.vb_llm_unknown_message, mb(s.sizeBytes), s.sha256)) },
            confirmButtonText = stringResource(R.string.vb_llm_use_anyway),
        )
    }
    import.message?.let { InfoDialog(it) { import.dismissMessage() } }
    import.turnedOn?.let { ModelTurnedOnDialog(import, it) }
}

fun mb(bytes: Long) = "%.0f MB".format(bytes / 1048576.0)
