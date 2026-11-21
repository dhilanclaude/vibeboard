// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import android.content.ComponentCallbacks2
import android.content.Context
import android.content.SharedPreferences
import android.content.res.Configuration
import java.io.File

/** Preference keys of the language model layer. Defaults: shadow on once a model is imported, rerank off. */
object LlmPrefs {
    const val SHADOW = "vb_llm_shadow"
    const val RERANK = "vb_llm_rerank"
    /** 0 = automatic */
    const val THREADS = "vb_llm_threads"
    const val DEFAULT_THREADS = 4

    fun shadowEnabled(prefs: SharedPreferences, modelInstalled: Boolean) = prefs.getBoolean(SHADOW, modelInstalled)
    fun rerankEnabled(prefs: SharedPreferences) = prefs.getBoolean(RERANK, false)
    fun threads(prefs: SharedPreferences) = prefs.getInt(THREADS, 0).let { if (it <= 0) DEFAULT_THREADS else it.coerceAtMost(16) }
}

/**
 * Process-wide engine and model store. Created on first use; the engine unloads the model on low-memory callbacks
 * and after ten idle minutes, so keeping this around costs nothing while the model is not used.
 */
object LlmRuntime {
    class Instance(val engine: LlmEngine, val store: ModelStore)

    @Volatile private var instance: Instance? = null

    fun get(context: Context): Instance = instance ?: synchronized(this) {
        instance ?: create(context.applicationContext).also { instance = it }
    }

    private fun create(app: Context): Instance {
        val store = ModelStore(File(app.filesDir, "llm"))
        val prefs = app.getSharedPreferences(app.packageName + "_preferences", Context.MODE_PRIVATE)
        val engine = LlmEngine(
            NativeBackend(),
            app.applicationInfo.nativeLibraryDir ?: "",
            LlmEngine.Settings(threads = LlmPrefs.threads(prefs)),
        )
        engine.setModel(store.installed()?.file?.path)
        app.registerComponentCallbacks(object : ComponentCallbacks2 {
            override fun onTrimMemory(level: Int) {
                // not UI_HIDDEN: the keyboard is hidden all the time
                if (level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW || level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
                    level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND) engine.onTrimMemory()
            }
            override fun onLowMemory() = engine.onTrimMemory()
            override fun onConfigurationChanged(newConfig: Configuration) {}
        })
        return Instance(engine, store)
    }

    /** Call after importing or deleting a model. */
    fun modelChanged(context: Context) {
        val i = get(context)
        i.engine.setModel(i.store.installed()?.file?.path)
    }
}
