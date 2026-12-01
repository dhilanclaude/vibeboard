// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.llm

import dev.vibeboard.engine.decode.ScoreLayout
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The header size of NativeLlm.scoreWords' answer is assumed in three places: the native code (vb_llm_jni.cpp), NativeBackend (this module)
 * and ScoreLayout in :engine, which every evaluation tool reads through. They must agree. (The round trip with a real model is in
 * NativeBackendHostTest.)
 */
class ScoreLayoutDriftTest {
    @Test fun nativeCodeBackendAndSharedLayoutAgreeOnTheHeaderSize() {
        val src = File("src/main/cpp/vb_llm_jni.cpp").readText()
        val fn = src.substring(src.indexOf("Java_dev_vibeboard_llm_NativeLlm_scoreWords"))
        val init = fn.substring(fn.indexOf("std::vector<double> out = {") + "std::vector<double> out = {".length).substringBefore("};")
        val nativeHeader = init.split(",").count { it.isNotBlank() }
        val loop = fn.substringAfter("for (size_t i = 0; i < w.size(); i++)").substringBefore("return doubles")
        assertEquals(ScoreLayout.PER_WORD, Regex("out\\.push_back").findAll(loop).count(), "per-word numbers in the native code")
        assertEquals(nativeHeader, ScoreLayout.HEADER, "native header size v ScoreLayout.HEADER")
        val f = NativeBackend::class.java.getDeclaredField("SCORE_HEADER").also { it.isAccessible = true }
        assertEquals(nativeHeader, f.getInt(null), "native header size v NativeBackend.SCORE_HEADER")
        val g = NativeBackend::class.java.getDeclaredField("SCORE_STRIDE").also { it.isAccessible = true }
        assertEquals(ScoreLayout.PER_WORD, g.getInt(null), "per-word numbers v NativeBackend.SCORE_STRIDE")
        assertTrue(nativeHeader > 0)
    }
}
