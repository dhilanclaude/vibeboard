// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

/**
 * The JNI entry points of :llm's NativeLlm (llm/src/main/java/dev/vibeboard/llm/NativeLlm.kt), redeclared so that the decoder's evaluation
 * runner can load the host build of libvb_llm.so in a plain JVM without the Android library. Same class name, same signatures: the native
 * symbols are bound by name. Keep in sync with NativeLlm.kt (the list of externals below is the whole interface the runner uses).
 */
internal object NativeLlm {
    @JvmStatic external fun init(libDir: String): String
    @JvmStatic external fun load(path: String, nCtx: Int, threads: Int): String
    @JvmStatic external fun unload()
    @JvmStatic external fun setContext(text: String): DoubleArray
    @JvmStatic external fun scoreWords(words: Array<String>): DoubleArray
    @JvmStatic external fun setStrategy(strategy: Int)
    @JvmStatic external fun topTokens(k: Int, wordStartsOnly: Boolean): DoubleArray
    @JvmStatic external fun tokenPieces(ids: IntArray): Array<String>
    @JvmStatic external fun firstTokens(words: Array<String>, lead: String): IntArray
}
