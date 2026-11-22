// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File
import java.util.Random

/**
 * Evaluation runner. `EvalMain run key=value ...` simulates typing and scores systems; `EvalMain merge FILE...` adds up result lines of shards.
 * Keys: data=DIR (lexicon.tsv, train.txt, dev.txt, test.txt), export=PATH (default: environment variable VB_EXPORT), split=test|dev,
 * words=N, seed=S, systems=FILE (lines: `label kind key=value ...`; default set if absent), tail=W,SCALE (touch model tail), unk=0.02,
 * lexicon=100000. System kinds: literal, hit, plain1, plain2, dec. Decoder keys: lm=uni|ngram|<extra>, alpha, margin, beam, prune, edits,
 * topk, tk, moves (scale of the move probabilities), touch=personal|half|printed|group, tscale (covariance scale of the decoder's model),
 * hidden=0|1, hsprior, pot, ooctx (1: true previous words as context instead of committed ones).
 */
fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        "run" -> runShard(args.drop(1), emptyMap())
        "merge" -> merge(args.drop(1))
        else -> System.err.println("usage: EvalMain run key=value... | merge FILE...")
    }
}

fun merge(files: List<String>) {
    val ms = java.util.LinkedHashMap<String, Metrics>()
    for (f in files) File(f).forEachLine { l ->
        if (!l.startsWith("RESULT\t")) return@forEachLine
        val t = l.split('\t'); val m = ms.getOrPut(t[1]) { Metrics() }
        for (kv in t[2].split(';')) { val (k, v) = kv.split('='); m.add(k, v.toDouble()) }
    }
    for ((label, m) in ms) println(Eval.table(label, m))
}

private fun kv(args: List<String>) = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }

fun runShard(args: List<String>, extraLms: Map<String, LanguageModel>) {
    val a = kv(args)
    val dataDir = a["data"] ?: error("data=DIR needed")
    val exportPath = a["export"] ?: System.getenv("VB_EXPORT") ?: error("export path: export=PATH or VB_EXPORT")
    val split = a["split"] ?: "test"
    val words = (a["words"] ?: "20000").toInt()
    val seed = (a["seed"] ?: "1").toLong()
    val (tw, ts) = (a["tail"] ?: "0.1,4").split(',').map { it.toDouble() }
    val unk = (a["unk"] ?: "0.02").toDouble()
    val statusFile = System.getenv("JOB_STATUS")
    fun status(s: String) { if (statusFile != null) File(statusFile).writeText(s + "\n") }

    // touch models
    val ex = ExportReader.read(exportPath)
    val ref = ex.referenceProfile()
    val geometry = ref.geometry()
    val ids = ex.profilesLike(ref)
    val sums = ex.sumsByTarget(ids)
    val fitOpt = FitOptions(tailWeight = tw, tailScale = ts)
    val truth = TouchModel.fit(geometry, sums, fitOpt)
    val models = HashMap<String, TouchModel>()
    fun touchModel(name: String, covScale: Double): TouchModel = models.getOrPut("$name/$covScale") {
        val o = FitOptions(tailWeight = tw, tailScale = ts, covScale = covScale)
        when (name) {
            "personal" -> if (covScale == 1.0) truth else TouchModel.fit(geometry, sums, o)
            "half" -> TouchModel.fit(geometry, ex.sampleSums(ex.sample.filterIndexed { i, r -> i % 2 == 0 && r.profile in ids }), o)
            "printed" -> TouchModel.fit(geometry, sums, FitOptions(variant = TouchVariant.ISOTROPIC_CENTRES, covScale = covScale, tailWeight = 0.0))
            "group" -> TouchModel.fit(geometry, sums, FitOptions(variant = TouchVariant.GROUP_ONLY, tailWeight = tw, tailScale = ts, covScale = covScale))
            else -> error("touch=$name")
        }
    }

    // language
    status("loading")
    val lex = Lexicon.load("$dataDir/lexicon.tsv", (a["lexicon"] ?: "100000").toInt(), unk)
    val chars = CharModel(lex.words)
    val lms = HashMap<String, LanguageModel>(); lms["uni"] = UnigramLm(lex, chars); lms.putAll(extraLms)
    fun lm(name: String): LanguageModel = lms.getOrPut(name) {
        if (name == "ngram") NgramLm(lex, chars).also { it.train("$dataDir/train.txt") } else error("lm=$name")
    }
    val (avgLetters, avgDoubles) = textStats("$dataDir/train.txt", 50000)
    val moves = MoveModel.fromCounters(ex::counter, avgLetters, avgDoubles)
    val rates = SimRates.fromCounters(ex::counter)
    val pool = OolPool.fromTrain("$dataDir/train.txt", lex)
    val text = Eval.loadText("$dataDir/$split.txt", lex, pool, words, seed, (a["ool"] ?: "0.025").toDouble())
    val sim = Simulator(geometry, truth, rates, lex)
    val rnd = Random(seed * 7919 + 17)

    // systems
    val specs: List<List<String>> = (a["systems"]?.let { File(it).readLines() } ?: listOf(
        "literal literal", "hit hit", "plain1 plain1", "plain2 plain2", "dec-uni dec lm=uni", "dec-ngram dec lm=ngram")
    ).map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.map { it.split(Regex("\\s+")) }
    class Inst(val label: String, val sys: EvalSystem)
    val insts = specs.map { s ->
        val label = s[0]; val kind = s[1]; val o = s.drop(2).associate { it.substringBefore('=') to it.substringAfter('=') }
        val sysObj: EvalSystem = when (kind) {
            "literal" -> EvalSystem(label) { t, _ -> val l = Literal.printed(geometry, t.xs, t.ys); Pair(l, listOf(l)) }
            "hit" -> { val hm = touchModel("personal", 1.0); EvalSystem(label) { t, _ -> val l = Literal.hitRegions(hm, t.xs, t.ys); Pair(l, listOf(l)) } }
            "plain1", "plain2" -> {
                val pc = PlainCorrector(lex, if (kind == "plain1") 1 else 2)
                EvalSystem(label) { t, _ -> val l = Literal.printed(geometry, t.xs, t.ys); val c = pc.correct(l); Pair(c[0], (c + l).distinct().take(3)) }
            }
            "dec" -> {
                val p = DecoderParams(
                    alpha = (o["alpha"] ?: "1.0").toDouble(), margin = (o["margin"] ?: "3.0").toDouble(), beam = (o["beam"] ?: "96").toInt(),
                    pruneNats = (o["prune"] ?: "9.0").toDouble(), maxEdits = (o["edits"] ?: "2").toInt(), topK = (o["topk"] ?: "20").toInt(),
                    touchTopK = (o["tk"] ?: "8").toInt(), potentialWeight = (o["pot"] ?: "1.0").toDouble(),
                    hiddenSpacePrior = (o["hsprior"] ?: "0.0").toDouble(), allowHiddenSpace = (o["hidden"] ?: "1") == "1",
                    moves = moves.scaled((o["moves"] ?: "1.0").toDouble()))
                val tm = touchModel(o["touch"] ?: "personal", (o["tscale"] ?: "1.0").toDouble())
                val dec = Decoder(lex, tm, lm(o["lm"] ?: "uni"), p)
                EvalSystem(label) { t, ctx -> val r = dec.decode(t.xs, t.ys, ctx); Pair(r.output, r.top(3)) }
            }
            else -> error("system kind $kind")
        }
        Inst(label, sysObj)
    }
    val metrics = insts.map { Metrics() }
    val trueCtx = a["ooctx"] == "1"
    // run
    var done = 0; var tokensSeen = 0; var lastStatus = System.nanoTime(); val warm = 400
    val total = text.sentences.sumOf { it.size }
    var wordsDone = 0
    for ((si, sent) in text.sentences.withIndex()) {
        val toks = sim.type(sent, text.ool[si], rnd)
        val ctxs = insts.map { ArrayList<String>() }
        val trueCtxList = ArrayList<String>()
        for (tok in toks) {
            val lit = Literal.printed(geometry, tok.xs, tok.ys)
            for ((k, inst) in insts.withIndex()) {
                val t0 = System.nanoTime()
                val (out, top3) = inst.sys.run(tok, if (trueCtx) trueCtxList else ctxs[k])
                val dt = System.nanoTime() - t0
                ctxs[k].addAll(out.split(' ').filter { it.isNotEmpty() })
                Eval.score(metrics[k], tok, lit, out, top3, dt, tokensSeen >= warm)
            }
            trueCtxList.addAll(tok.intended)
            tokensSeen++
            wordsDone += tok.intended.size
        }
        done++
        if (System.nanoTime() - lastStatus > 5e9) {
            lastStatus = System.nanoTime()
            status("sim words $wordsDone/$total sentences $done/${text.sentences.size} seed $seed")
        }
    }
    println("INFO\tseed=$seed split=$split natural_ool=%.4f injected_ool=%.4f lexicon=${lex.size} moves_ins=%.5f omit_other=%.5f omit_double=%.4f swap=%.5f".format(
        text.naturalOolShare, text.injectedShare, moves.pInsert, moves.pOmitOther, moves.pOmitDouble, moves.pSwap))
    for ((k, inst) in insts.withIndex()) {
        println("RESULT\t${inst.label}\t" + metrics[k].v.entries.joinToString(";") { "${it.key}=${it.value}" })
    }
    status("done words $wordsDone")
}
