// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File

/**
 * `EvalMain bloom in=LIST out=FILE [bits=11.5]`: builds assets/bigvocab-en.bin, the second vocabulary of the run-together rule ([BloomSet]), from a list of words (one per line).
 * `EvalMain bloomcheck file=FILE word=W,W...` prints whether the words are in a file, and its size and word count. How the list is made: docs/engine-decoder.md, section
 * "A second, large dictionary for the run-together rule" (engine-eval/tools/bigvocab-list.py).
 */
fun bloomTool(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val input = a["in"]
    if (input != null) {
        val words = File(input).readLines().map { it.trim().lowercase() }.filter { it.isNotEmpty() }
        val set = BloomSet.build(words, (a["bits"] ?: "11.5").toDouble())
        File(a["out"] ?: error("out=FILE needed")).writeBytes(set.toBytes())
        println("BLOOM ${set.count} words, ${set.sizeBytes} bytes")
        return
    }
    val set = BloomSet.read(File(a["file"] ?: error("file=FILE needed")).readBytes())
    println("BLOOMCHECK ${set.count} words, ${set.sizeBytes} bytes")
    for (w in (a["word"] ?: "").split(',').filter { it.isNotEmpty() }) println("  $w ${set.contains(w)}")
}
