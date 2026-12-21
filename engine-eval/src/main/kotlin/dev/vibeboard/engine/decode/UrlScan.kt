// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File

/**
 * `UrlScan FILE [list]`: which whitespace-separated tokens of the lines of FILE a person typing them would have put in the web-address mode ([UrlLike]), as the keyboard sees them
 * (any prefix of the token is an address), with the counts by kind and how many were whole addresses when they ended; with `list` the tokens too (public text only).
 * The false-trigger check of docs/engine-decoder.md, "URL mode".
 */
fun main(args: Array<String>) {
    val lines = File(args[0]).readLines()
    val list = args.size > 1 && args[1] == "list"
    var words = 0L; var entered = 0L; var whole = 0L; var letters = 0L; var inModeLetters = 0L; var flickers = 0L
    val byKind = HashMap<UrlLike.Kind, Int>()
    val shown = ArrayList<String>()
    for (line in lines) for (tok in line.split(' ', '\t')) {
        if (tok.isEmpty()) continue
        words++
        // the mode at every state of the token (the prefix typed so far); an entry is the mode on for two states in a row, or at the end of the token (UrlWord.update); on for one state and a longer word after it: a flicker
        val on = BooleanArray(tok.length + 2) { i -> i in 1..tok.length && UrlLike.kindOf(tok.substring(0, i), false) != UrlLike.Kind.NONE }
        var at = -1; var flick = false
        for (i in 1..tok.length) if (on[i]) { if (i == tok.length || on[i + 1]) { at = i; break } else flick = true }
        for ((i, c) in tok.withIndex()) if (c.isLetter()) { letters++; if (on[i]) inModeLetters++ }   // the letter typed in the state before it is decided in that state
        if (at < 0) { if (flick) flickers++; continue }
        entered++
        val kind = UrlLike.kindOf(tok.substring(0, at), false)
        byKind.merge(kind, 1, Int::plus)
        val w = UrlLike.wholeAddress(tok)
        if (w) whole++
        if (list && shown.size < 80) shown.add("${kind.name}\t${if (w) "whole" else "PART"}\t$tok")
    }
    println("tokens(words)=$words entered=$entered whole=$whole notWhole=${entered - whole} flickers=$flickers letters=$letters inModeLetters=$inModeLetters")
    println("by kind: " + byKind.entries.sortedBy { it.key.ordinal }.joinToString(" ") { "${it.key.name}=${it.value}" })
    shown.forEach { println(it) }
}
