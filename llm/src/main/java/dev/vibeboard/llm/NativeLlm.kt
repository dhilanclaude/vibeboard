// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

/**
 * Raw JNI entry points (vb_llm_jni.cpp). Two model slots per process (see [select]). Only [LlmEngine]'s worker thread may call them,
 * except [cancel], which is lock-free on the native side.
 */
internal object NativeLlm {
    @Volatile private var loadAttempted = false
    @Volatile private var loaded = false

    /** Loads libvb_llm.so once; false (never an exception) on devices without a matching ABI. */
    @Synchronized
    fun ensureLibrary(): Boolean {
        if (!loadAttempted) {
            loadAttempted = true
            loaded = try {
                // the native code is built for API 23 (posix_madvise); on older devices the model layer stays off
                if (android.os.Build.VERSION.SDK_INT in 1..22) throw UnsupportedOperationException()   // 0 = JVM unit test
                System.loadLibrary("vb_llm")
                true
            } catch (_: Throwable) {
                false
            }
        }
        return loaded
    }

    @JvmStatic external fun init(libDir: String): String
    @JvmStatic external fun load(path: String, nCtx: Int, threads: Int): String
    @JvmStatic external fun unload()
    @JvmStatic external fun isLoaded(): Boolean
    @JvmStatic external fun setThreads(n: Int)
    @JvmStatic external fun cancel()
    @JvmStatic external fun clearCancel()
    /** the calling thread uses model slot [slot] (0 live, 1 comparison) from now on; cancelSlot / clearCancelSlot name the slot (callable from any thread) */
    @JvmStatic external fun select(slot: Int)
    @JvmStatic external fun cancelSlot(slot: Int)
    @JvmStatic external fun clearCancelSlot(slot: Int)
    @JvmStatic external fun setContext(text: String): DoubleArray
    @JvmStatic external fun scoreWords(words: Array<String>): DoubleArray
    @JvmStatic external fun consistency(text: String, chunk: Int): DoubleArray
    @JvmStatic external fun setStrategy(strategy: Int)
    @JvmStatic external fun setMemo(contexts: Int)
    @JvmStatic external fun setPriming(text: String): String
    @JvmStatic external fun stateOps(): DoubleArray
    @JvmStatic external fun configureThreads(pool: Boolean, batchThreads: Int, singleThreads: Int, poll: Int, cpuMask: Long): String
    @JvmStatic external fun probeDecode(reps: Int): DoubleArray
    @JvmStatic external fun nextWords(k: Int, prefix: String): Array<String>
    @JvmStatic external fun nextWordScores(): DoubleArray
    @JvmStatic external fun topTokens(k: Int, wordStartsOnly: Boolean): DoubleArray
    /** the probability that the next token after the context begins with a space and an emoji, -1 where not known */
    @JvmStatic external fun emojiStart(): Double
    @JvmStatic external fun tokenPieces(ids: IntArray): Array<String>
    @JvmStatic external fun firstTokens(words: Array<String>, lead: String): IntArray
}
