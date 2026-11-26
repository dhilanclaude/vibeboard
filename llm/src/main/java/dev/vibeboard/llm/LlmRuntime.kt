// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.SharedPreferences
import java.io.File

/** Preference keys of the language model layer. Defaults: shadow on once a model is imported, rerank off. */
object LlmPrefs {
    const val SHADOW = "vb_llm_shadow"
    const val RERANK = "vb_llm_rerank"
    /** next-word suggestions from the model on the strip (default on; only has an effect when a model is installed and loaded) */
    const val PREDICTIONS = "vb_llm_predictions"
    /** 0 = automatic */
    const val THREADS = "vb_llm_threads"
    /** 0 auto, 1 batched, 2 sequential, 3 flat: how candidates are decoded (see [LlmStrategy]) */
    const val STRATEGY = "vb_llm_strategy"
    /** index into [ThreadSetup.PRESETS]: pool, worker priority and cpu confinement of the compute threads */
    const val THREAD_PRESET = "vb_llm_thread_preset"
    /** advanced, on by default: the model's compute threads sleep between pieces of work instead of spinning (ThreadSetup.POLL_WAIT / POLL_SPIN) */
    const val WAIT = "vb_llm_threads_wait"
    const val DEFAULT_THREADS = 4
    /** when the idle model is unloaded: absent = automatic (never for a model file under [SMALL_MODEL_BYTES], else after 10 minutes), "10m", "1h" or "never" */
    const val IDLE_UNLOAD = "vb_llm_idle_unload"
    const val SMALL_MODEL_BYTES = 150L * 1024 * 1024
    /** advanced, off by default: the two word-mixture weights below replace the catalog's for whatever model is loaded (see [MixWeights]); nothing is stored until the user changes it */
    const val CUSTOM_MIX = "vb_custom_mix"
    /** the custom n-gram weight (a decimal number as text, 0 to 1); absent: the loaded model's catalog value */
    const val CUSTOM_MIX_NGRAM = "vb_custom_mix_ngram"
    /** the custom model weight (a decimal number as text, 0 to 1.5); absent: the loaded model's catalog value */
    const val CUSTOM_MIX_MODEL = "vb_custom_mix_model"
    /** the custom replacement margin (a decimal number as text, 0 to 3): how far another reading must lead the typed string; absent: the default in effect (CascadeRule.MIX_MARGIN) */
    const val CUSTOM_MIX_MARGIN = "vb_custom_mix_margin"

    /** the choice the idle-unload row shows for a model file of [modelBytes] bytes: "10m", "1h" or "never" (the automatic choice resolved) */
    fun idleChoice(prefs: SharedPreferences, modelBytes: Long): String = idleChoiceOf(prefs.getString(IDLE_UNLOAD, ""), modelBytes)
    /** the same from the stored text: the automatic choice (nothing stored) is "never" for a model file under [SMALL_MODEL_BYTES], else "10m" */
    fun idleChoiceOf(stored: String?, modelBytes: Long): String = when (stored) {
        "10m", "1h", "never" -> stored
        else -> if (modelBytes in 1 until SMALL_MODEL_BYTES) "never" else "10m"
    }
    fun idleMs(choice: String): Long = when (choice) { "never" -> 0L; "1h" -> 3_600_000L; else -> 600_000L }
    /** milliseconds without use before the model is unloaded; 0 = never */
    fun idleUnloadMs(prefs: SharedPreferences, modelBytes: Long): Long = idleMs(idleChoice(prefs, modelBytes))
    /** the next choice when the row is tapped: after 10 minutes, after 1 hour, never, after 10 minutes */
    fun nextIdleChoice(choice: String) = when (choice) { "10m" -> "1h"; "1h" -> "never"; else -> "10m" }

    fun shadowEnabled(prefs: SharedPreferences, modelInstalled: Boolean) = prefs.getBoolean(SHADOW, modelInstalled)
    fun rerankEnabled(prefs: SharedPreferences) = prefs.getBoolean(RERANK, false)
    fun predictionsEnabled(prefs: SharedPreferences) = prefs.getBoolean(PREDICTIONS, true)
    fun strategy(prefs: SharedPreferences) = prefs.getInt(STRATEGY, LlmStrategy.DEFAULT).coerceIn(0, LlmStrategy.COUNT - 1)
    fun threadPreset(prefs: SharedPreferences) = prefs.getInt(THREAD_PRESET, 0).coerceIn(0, ThreadSetup.PRESETS.size - 1)
    fun wait(prefs: SharedPreferences) = prefs.getBoolean(WAIT, true)
    /** the preset chosen, with the waiting setting applied */
    fun threadSetup(prefs: SharedPreferences): ThreadSetup = ThreadSetup.PRESETS[threadPreset(prefs)].withWait(wait(prefs))
    /** what the thread count row shows: 0 = automatic, else the number (1 to 4; an older build allowed up to 6) */
    fun threadChoice(prefs: SharedPreferences) = prefs.getInt(THREADS, 0).coerceAtLeast(0)
    /** the next choice when the row is tapped: automatic, 1, 2, 3, 4, automatic */
    fun nextThreadChoice(choice: Int) = if (choice >= 4) 0 else choice.coerceAtLeast(0) + 1
    fun threads(prefs: SharedPreferences) = prefs.getInt(THREADS, 0).let { if (it <= 0) autoThreads() else it.coerceAtMost(16) }

    /**
     * Automatic thread count: the number of fast cores (maximum frequency within 75% of the fastest one), 2 to 4.
     * More threads than that put work on the slow cores and make every step wait for them. [DEFAULT_THREADS] when
     * the frequencies cannot be read.
     */
    fun autoThreads(): Int = try {
        val max = (0 until Runtime.getRuntime().availableProcessors()).mapNotNull { cpu ->
            File("/sys/devices/system/cpu/cpu$cpu/cpufreq/cpuinfo_max_freq").takeIf { it.canRead() }
                ?.readText()?.trim()?.toLongOrNull()
        }
        val fastest = max.maxOrNull()
        if (max.size < 2 || fastest == null) DEFAULT_THREADS else max.count { it * 4 >= fastest * 3 }.coerceIn(2, 4)
    } catch (_: Throwable) {
        DEFAULT_THREADS
    }
}

/**
 * Process-wide engine and model store. Nothing here costs anything while there is no model: [modelInstalled] is two
 * stat calls (cached), and the engine (with its worker thread) is only created by [get], which callers make when
 * there is a request to run. The native library is loaded by the first request that reaches the loaded model.
 * The engine unloads the model after ten idle minutes and when the service forwards [onTrimMemory].
 */
object LlmRuntime {
    class Instance(val engine: LlmEngine, val store: ModelStore)

    @Volatile private var instance: Instance? = null
    @Volatile private var installedCache: Boolean? = null

    private fun dir(app: Context) = File(app.filesDir, "llm")

    @Volatile private var staleCheckedDir: String? = null   // one directory per process in the keyboard; tests use several

    /** Told when the model changes (see [LlmEngine.ModelListener]); the glue of the app sets it once, every engine made here passes its changes on. */
    @Volatile var modelListener: LlmEngine.ModelListener? = null

    /**
     * Whether a model is imported, without creating the engine or the store. The first call in a process also removes
     * the partial file of an import that was interrupted by the app being killed (in the background, and only if there
     * is one); an import running in this process is never touched.
     */
    fun modelInstalled(context: Context): Boolean = installedCache ?: run {
        val d = dir(context.applicationContext)
        if (staleCheckedDir != d.path) { staleCheckedDir = d.path; ModelStore.cleanStaleInBackground(d) }
        ModelStore.looksInstalled(d).also { installedCache = it }
    }

    /** [prefs] are the keyboard's preferences (device protected storage), used for the thread count. */
    /** the battery account (the app sets it): CPU ns of the model threads per job, by [Purpose] */
    @Volatile var cpuListener: ((Int, Long) -> Unit)? = null
    /** the battery account, per model call: (purpose, wall ns, CPU ns of the model threads, threads in effect, poll level in effect) */
    @Volatile var callListener: ((Int, Long, Long, Int, Int) -> Unit)? = null

    fun get(context: Context, prefs: SharedPreferences? = null): Instance = instance ?: synchronized(this) {
        instance ?: create(context.applicationContext, prefs).also { instance = it }
    }

    /** the app version, for the unfinished-load count (a count written by another version does not count) */
    private fun appVersion(app: Context): String = try {
        val pi = app.packageManager.getPackageInfo(app.packageName, 0)
        pi.versionName + "/" + (if (android.os.Build.VERSION.SDK_INT >= 28) pi.longVersionCode else @Suppress("DEPRECATION") pi.versionCode.toLong())
    } catch (_: Throwable) { "" }

    private fun create(app: Context, prefs: SharedPreferences?): Instance {
        val store = ModelStore(dir(app))
        val p = prefs ?: app.getSharedPreferences(app.packageName + "_preferences", Context.MODE_PRIVATE)
        idlePrefs = p
        val engine = LlmEngine(
            NativeBackend(),
            app.applicationInfo.nativeLibraryDir ?: "",
            LlmEngine.Settings(threads = LlmPrefs.threads(p), strategy = LlmPrefs.strategy(p), thread = LlmPrefs.threadSetup(p), appVersion = appVersion(app)),
        )
        engine.modelListener = LlmEngine.ModelListener { g -> modelListener?.onModelChanged(g) }
        engine.cpuListener = { purpose, nanos -> cpuListener?.invoke(purpose, nanos) }
        engine.callListener = { purpose, wall, cpu, threads, poll -> callListener?.invoke(purpose, wall, cpu, threads, poll) }
        seenFingerprint = ModelStore.fingerprint(dir(app))
        applyModel(engine, store.installed())
        return Instance(engine, store)
    }

    /** a short stable marker of the installed model for the export (numbers only): the first 8 hex digits of its SHA-256 as a number, 0 for none */
    @Volatile @JvmStatic var modelMarker: Long = 0L
        private set
    @JvmStatic fun markerOf(sha256: String?): Long = sha256?.take(8)?.toLongOrNull(16) ?: 0L

    /** the profile first (the rule reads it at once), then the engine: a model of another identity at the same path is a different model to it */
    private fun applyModel(engine: LlmEngine, m: InstalledModel?) {
        modelMarker = markerOf(m?.sha256)
        ModelProfiles.active = m?.profile ?: ModelProfiles.LFM_350M
        ModelProfiles.activeIdentity = modelMarker
        engine.setModel(m?.file?.path, m?.verified == true, m?.identity, m?.profile?.priming)
        idlePrefs?.let { engine.setIdleUnload(LlmPrefs.idleUnloadMs(it, m?.file?.length() ?: 0L)) }   // the idle unload setting (a small model stays loaded by default)
    }

    @Volatile private var idlePrefs: SharedPreferences? = null
    @Volatile private var seenFingerprint: String? = null

    /**
     * For a place that runs often (the start of a field): two to four stat calls tell whether the model files changed since this process last looked,
     * which they do when another process (the settings) imported or deleted a model. If so, [modelChanged] runs.
     */
    fun refreshIfFileChanged(context: Context) {
        val fp = ModelStore.fingerprint(dir(context.applicationContext))
        val before = seenFingerprint
        if (fp == before) return
        seenFingerprint = fp
        if (before != null) modelChanged(context)
    }

    /**
     * Forward ComponentCallbacks2.onTrimMemory of the input method service: drops the model when the system is short
     * of memory. Not for TRIM_MEMORY_UI_HIDDEN and the like: the keyboard is hidden all the time.
     */
    fun onTrimMemory(level: Int) {
        if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) instance?.engine?.onTrimMemory()
    }

    fun onLowMemory() { instance?.engine?.onTrimMemory() }

    /** The service is being destroyed: unloads the model and stops the worker; the next [get] creates a new engine. */
    fun shutdown(waitMs: Long = 1000) {
        val i = synchronized(this) { instance.also { instance = null } } ?: return
        i.engine.shutdown(waitMs)
    }

    /** The store for imports from screens that do not need the engine (the setup wizard): no engine, no thread. */
    fun storeFor(context: Context): ModelStore = instance?.store ?: ModelStore(dir(context.applicationContext))

    /** The imported model (read from its small info file), or null; creates nothing. */
    fun installedModel(context: Context): InstalledModel? = ModelStore.installedIn(dir(context.applicationContext))

    /** Call after importing or deleting a model. */
    fun modelChanged(context: Context) {
        installedCache = null
        val d = dir(context.applicationContext)
        seenFingerprint = ModelStore.fingerprint(d)
        val i = instance
        if (i == null) {   // no engine yet: it will see the new model when it is created; the rule's weights are the new model's from now on
            val inst = ModelStore.installedIn(d)
            ModelProfiles.active = inst?.profile ?: ModelProfiles.LFM_350M
            ModelProfiles.activeIdentity = markerOf(inst?.sha256)
            return
        }
        applyModel(i.engine, i.store.installed())
    }
}
