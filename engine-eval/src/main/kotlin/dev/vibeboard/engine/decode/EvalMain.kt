// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File
import java.util.Random

/**
 * Evaluation runner. `EvalMain run key=value ...` simulates typing and scores systems; `EvalMain merge FILE...` adds up result lines of shards.
 * Keys: data=DIR (lexicon.tsv, train.txt, dev.txt, test.txt), export=PATH (default: environment variable VB_EXPORT), split=test|dev,
 * words=N, seed=S, systems=FILE (lines: `label kind key=value ...`; default set if absent), tail=W,S (the typist's touch tail), dtail=W,S (the tail of the decoding systems' touch models; both default to TapFieldParams.TOUCH_TAIL_WEIGHT x TOUCH_TAIL_SCALE), spread=X (covariance factor, default 1), unk=0.02,
 * lexicon=100000. System kinds: literal, hit, plain1, plain2, dec. Decoder keys: lm=uni|ngram|<extra>, alpha, margin, beam, prune, edits,
 * topk, tk, moves (scale of the move probabilities), touch=personal|half|printed|group, tscale (covariance scale of the decoder's model),
 * hidden=0|1, hsprior, pot, ooctx (1: true previous words as context instead of committed ones).
 */
fun main(args: Array<String>) {
    when (args.firstOrNull()) {
        "run" -> { runShard(args.drop(1), emptyMap()); System.out.flush(); System.err.flush(); Runtime.getRuntime().halt(0) }  // halt: the native model library crashes in its exit handlers
        "merge" -> merge(args.drop(1))
        "touchval" -> touchValidation(args.drop(1))
        "tapscript" -> tapScript(args.drop(1))
        "buildasset" -> buildAsset(args.drop(1))
        "assetbench" -> assetBench(args.drop(1))
        "lmeval" -> lmEval(args.drop(1))
        "spelldiag" -> spellDiag(args.drop(1))
        "spellfit" -> spellFit(args.drop(1))
        "spelleval" -> spellEval(args.drop(1))
        "spellshow" -> spellShow(args.drop(1))
        "spellspeed" -> spellSpeed(args.drop(1))
        "typistcheck" -> typistCheck(args.drop(1))
        "selfcheck" -> selfConsistencyMain(args.drop(1))
        "phonelex" -> phoneLex(args.drop(1))
        "buildextra" -> buildExtra(args.drop(1))
        "touchcurve" -> touchCurve(args.drop(1))
        "buildchars" -> buildChars(args.drop(1))
        "keyprior" -> { keyPriorEval(args.drop(1)); System.out.flush(); Runtime.getRuntime().halt(0) }
        "keyprior-merge" -> keyPriorMerge(args.drop(1))
        "regions" -> regionAreas(args.drop(1))
        "regioncost" -> regionCost(args.drop(1))
        "regionlearned" -> regionLearned(args.drop(1))
        "regionslivers" -> regionSlivers(args.drop(1))
        "regioncost2" -> regionCost2(args.drop(1))
        "regionmin" -> regionMin(args.drop(1))
        "predict" -> predictEval(args.drop(1))
        "personal" -> personalEval(args.drop(1))
        "boundary-prep" -> boundaryPrep(args.drop(1))
        "boundary" -> boundaryEval(args.drop(1))
        "boundary-sum" -> boundarySum(args.drop(1))
        "frag" -> { fragEval(args.drop(1)); System.out.flush(); Runtime.getRuntime().halt(0) }
        "mixstore" -> { mixStoreEval(args.drop(1)); System.out.flush(); Runtime.getRuntime().halt(0) }
        "ppred" -> ppredEval(args.drop(1))
        "ppbench" -> ppredBench(args.drop(1))
        "stray" -> { strayEval(args.drop(1)); System.out.flush(); Runtime.getRuntime().halt(0) }
        "bloom", "bloomcheck" -> { bloomTool(args.toList()); System.out.flush(); Runtime.getRuntime().halt(0) }
        "bksp" -> { bkspEval(args.drop(1)); System.out.flush(); Runtime.getRuntime().halt(0) }
        "abbrev" -> { abbrevEval(args.drop(1)); System.out.flush(); Runtime.getRuntime().halt(0) }
        else -> System.err.println("usage: EvalMain run key=value... | merge FILE...")
    }
}

fun merge(files0: List<String>) {
    val csv = files0.firstOrNull() == "--csv"
    val files = if (csv) files0.drop(1) else files0
    val ms = java.util.LinkedHashMap<String, Metrics>()
    for (f in files) File(f).forEachLine { l ->
        if (!l.startsWith("RESULT\t")) return@forEachLine
        val t = l.split('\t'); val m = ms.getOrPut(t[1]) { Metrics() }
        for (kv in t[2].split(';')) { val (k, v) = kv.split('='); m.add(k, v.toDouble()) }
    }
    if (csv) println("label\ttokens\twrong\twrong_ool\tchanged\tchanged_ool\tstill_wrong\ttop3\thidden_rec\tms\tcost3\tfixed_ool\tn_correct_ool\tn_slip_ool")
    for ((label, m) in ms) println(if (csv) Eval.row(label, m) else Eval.table(label, m))
}

private fun kv(args: List<String>) = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }

fun runShard(args: List<String>, extraLms: Map<String, LanguageModel>) {
    val a = kv(args)
    val dataDir = a["data"] ?: error("data=DIR needed")
    val exportPath = a["export"] ?: System.getenv("VB_EXPORT") ?: error("export path: export=PATH or VB_EXPORT")
    val split = a["split"] ?: "test"
    val words = (a["words"] ?: "20000").toInt()
    val seed = (a["seed"] ?: "1").toLong()
    val tp = TouchOpts(a)   // tail=W,S: the typist's tail; dtail=W,S: the decoders' touch models' tail; spread=X: the covariance factor
    val unk = (a["unk"] ?: "0.02").toDouble()
    val statusFile = System.getenv("JOB_STATUS")
    fun status(s: String) { if (statusFile != null) File(statusFile).writeText(s + "\n") }

    // touch models
    val ex = ExportReader.read(exportPath)
    val ref = ex.referenceProfile()
    val geometry = ref.geometry()
    val ids = ex.profilesLike(ref)
    val sums = ex.modelSums(ref)
    // spread: 1 = the covariance as fitted; a value below 1 is an operator's calibration against their own labeled sample, given on the command line
    val spread = tp.spread
    val truth = tp.typist(geometry, sums)
    val dtruth = tp.decoder(truth, geometry, sums)   // what the decoding systems use: the typist's model itself when the tails agree
    // the typist's slips (slip=SHARE[,SAME_ROW,ABOVE,BELOW]): the simulated fingers slip, the decoders' touch models do not unless a system asks (dslip, tdump)
    val slipArg = (a["slip"] ?: "0").split(',').map { it.toDouble() }
    val typist = if (slipArg[0] > 0.0) truth.withSlip(slipArg[0], if (slipArg.size >= 4) slipArg.subList(1, 4).toDoubleArray() else TouchModel.SLIP_DIRECTIONS) else truth
    val models = HashMap<String, TouchModel>()
    fun touchModel(name: String, covScale: Double): TouchModel = models.getOrPut("$name/$covScale") {
        val o = tp.decoderOpt(spread * covScale)
        when (name) {
            "personal" -> if (covScale == 1.0) dtruth else TouchModel.fit(geometry, sums, o)
            "half" -> TouchModel.fit(geometry, ex.sampleSums(ex.sample.filterIndexed { i, r -> i % 2 == 0 && r.profile in ids }), o)
            "generic" -> tp.genericDecoder(geometry)   // what a new user gets: no data, the same generic spread for every key
            "printed" -> TouchModel.fit(geometry, sums, FitOptions(variant = TouchVariant.ISOTROPIC_CENTRES, covScale = spread * covScale, tailWeight = 0.0))
            "printedL" -> {   // printed centers for the letters, the personal model for the space bar and everything else
                val pr = TouchModel.fit(geometry, sums, FitOptions(variant = TouchVariant.ISOTROPIC_CENTRES, covScale = spread * covScale, tailWeight = 0.0))
                TouchModel(geometry, geometry.keys.map { k -> if (k.isLetter || k.isDigit) pr.param(k.code) else dtruth.param(k.code) }, 0.0, tp.dtail.second, 0.002)
            }
            "group" -> TouchModel.fit(geometry, sums, FitOptions(variant = TouchVariant.GROUP_ONLY, tailWeight = tp.dtail.first, tailScale = tp.dtail.second, covScale = spread * covScale))
            else -> error("touch=$name")
        }
    }

    // language
    status("loading")
    val lex = Lexicon.load("$dataDir/lexicon.tsv", (a["lexicon"] ?: "100000").toInt(), unk)
    val chars = charModel(a, lex, dataDir)
    val lms = HashMap<String, LanguageModel>(); lms["uni"] = UnigramLm(lex, chars); lms.putAll(extraLms)
    fun lm(name: String): LanguageModel = lms.getOrPut(name) {
        when (name) {
            "ngram" -> NgramLm(lex, chars).also { it.train("$dataDir/train.txt") }
            "real" -> RealLm(System.getProperty("vb.llm.lib") ?: error("-Dvb.llm.lib=<libvb_llm.so>"), System.getProperty("vb.llm.model") ?: error("-Dvb.llm.model=<gguf>"), (System.getProperty("vb.llm.threads") ?: "4").toInt())
            else -> if (name.startsWith("asset:")) AssetLm(NgramAsset.read(File(name.substring(6)).readBytes()), lex, chars) else error("lm=$name")
        }
    }
    val (avgLetters, avgDoubles) = textStats("$dataDir/train.txt", 50000)
    val moves = MoveModel.fromCounters(ex::counter, avgLetters, avgDoubles)
    // missw=P: every simulated typist drops one letter in a word with probability P (the typist's own counters otherwise); doubles keep their factor
    val rates = SimRates.fromCounters(ex::counter).let { r ->
        val w = a["missw"]?.toDouble()
        if (w == null) r else SimRates(r.extraWord, r.extraRepeat, r.extraAdjacent, r.extraOther, w, r.doubleFactor, r.swapWord, r.farSubWord)
    }
    val pool = OolPool.fromTrain("$dataDir/train.txt", lex)
    val text = SegLookalikes.inject(Eval.loadText("$dataDir/$split.txt", lex, pool, words, seed, (a["ool"] ?: "0.025").toDouble()), (a["lookalike"] ?: "0").toDouble(), seed, lex)
        .let { ShortWords.inject(it, (a["shortinject"] ?: "0").toDouble(), seed, lex) }   // must-stay short strings (ShortDump.kt)
    val sim = Simulator(geometry, typist, rates, lex).also { it.slipSpace = (a["slipspace"] ?: "0").toDouble(); it.omitSpace = (a["omitspace"] ?: "0").toDouble(); it.runRate = (a["runrate"] ?: "0").toDouble(); it.omitCont = (a["omitcont"] ?: "0").toDouble(); it.runLen = (a["runlen"] ?: "3").toInt()
        it.rwInject = (a["rwinject"] ?: "0").toDouble()
        it.spInject = (a["spinject"] ?: "0").toDouble()
        a["sppairs"]?.let { f -> it.spPairs = java.io.File(f).readLines().mapNotNull { l -> val p = l.split("\t"); if (p.size == 2) p[0] to p[1] else null }.groupBy({ it.first }, { it.second }) } }
    SegBook.reset(a["segbase"])
    val oolTypes: Set<String> = HashSet<String>().also { s -> for ((si, sent) in text.sentences.withIndex()) for ((k, w) in sent.withIndex()) if (text.ool[si][k]) s.add(w) }
    val rnd = Random(seed * 7919 + 17)

    // systems
    val specs: List<List<String>> = (a["systems"]?.let { File(it).readLines() } ?: listOf(
        "literal literal", "hit hit", "plain1 plain1", "plain2 plain2", "dec-uni dec lm=uni", "dec-ngram dec lm=ngram")
    ).map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }.map { it.split(Regex("\\s+")) }
    fun decParams(o: Map<String, String>): DecoderParams = DecoderParams(
            alpha = (o["alpha"] ?: "1.0").toDouble(), margin = (o["margin"] ?: "3.0").toDouble(), beam = (o["beam"] ?: "96").toInt(),
            pruneNats = (o["prune"] ?: "9.0").toDouble(), maxEdits = (o["edits"] ?: "2").toInt(), topK = (o["topk"] ?: "20").toInt(),
            touchTopK = (o["tk"] ?: "8").toInt(), potentialWeight = (o["pot"] ?: "1.0").toDouble(),
            hiddenSpacePrior = (o["hsprior"] ?: "0.0").toDouble(), spaceGateNats = (o["gate"] ?: "7.0").toDouble(), spelling = (o["spell"] ?: "0").toDouble().let { if (it > 0) SpellingModel.default(it, (o["ieei"] ?: SpellingModel.DEFAULT_IE_EI.toString()).toDouble()) else null }, allowHiddenSpace = (o["hidden"] ?: "1") == "1", shortUnknownBonus = (o["ushort"] ?: "0").toDouble(), shortUnknownMaxLen = (o["ushortlen"] ?: "4").toInt(), apostropheMargin = (o["aposmargin"] ?: "0.0").toDouble(),
            unknownMargin = o["oovmargin"]?.toDouble(),
            // chanreal=1: the spelling models also price a typed string that is a word (rule version 41 and before); chpos=0: the substitution tables without the position factors
            spellingOnRealWords = o["chanreal"] == "1", realWordMinLp = (o["chrealmin"] ?: "-1000").toDouble(),
            channel = o["chan"]?.toDouble()?.takeIf { it > 0 }?.let { SpellingChannel.fromCounts(it, (o["chblind"] ?: SpellingChannel.BLIND_RATE.toString()).toDouble(), o["chblindops"] ?: SpellingChannel.BLIND_OPS, (o["chpos"] ?: SpellingChannel.DEFAULT_POS_MODE.toString()).toInt()) },
            // segmentation (SegEval.kt): words=1..4, pomit=P(space never tapped), legacy=1 the earlier two-word extension, splitmargin=class margin of a multi-word reading
            maxWords = (o["words"] ?: "4").toInt(), pOmitSpace = (o["pomit"] ?: "0.001").toDouble(), segBeam = (o["segbeam"] ?: "8").toInt(),
            segCutsPerLayer = (o["segcuts"] ?: "2").toInt(), segTopK = (o["segtopk"] ?: "4").toInt(), segPrune = (o["segprune"] ?: "15").toDouble(), splitMargin = o["splitmargin"]?.toDouble(),
            legacyHiddenSpace = o["legacy"] == "1",
            // the run pass (rungaps=N: up to N gaps, 0: off; runpomit=P per omitted space; runmin=G the least gaps it supplies; runmintaps, runmaxtaps, runbeam, runcuts, runprune, runbudget=ms)
            runGaps = (o["rungaps"] ?: "0").toInt(), runPOmit = o["runpomit"]?.toDouble(), runMinGaps = (o["runmin"] ?: "2").toInt(), runMinTaps = (o["runmintaps"] ?: "8").toInt(),
            runMaxTaps = (o["runmaxtaps"] ?: "32").toInt(), runBeam = (o["runbeam"] ?: "32").toInt(), runCuts = (o["runcuts"] ?: "4").toInt(), runPrune = (o["runprune"] ?: "40").toDouble(),
            runBudgetMs = (o["runbudget"] ?: "25").toDouble(), runExact = o["runexact"] == "1", runNeedsMulti = o["runmulti"] == "1", runKeepLosers = o["runkeep"] == "1", runExactCuts = (o["runcutdp"] ?: "1") == "1", runTopK = (o["runtopk"] ?: "8").toInt(),
            // short words: shortmargins=E1,E2 extra margins for literals of 1, 2 letters (DecoderParams.shortMargins; default none)
            chatLetterBonus = (o["chatbonus"] ?: "0").toDouble(),
            shortMargins = o["shortmargins"]?.let { v -> doubleArrayOf(0.0) + v.split(',').map { it.toDouble() } } ?: DoubleArray(0),
            splitCommonMargin = o["splitcommon"]?.toDouble(), splitCommonMinLp = (o["splitcommonlp"] ?: "-9.5").toDouble(),
            // moves=default: the generic rates of a new user; omit=F: missed letters F times as likely (the other moves unchanged)
            moves = (if (o["moves"] == "default") MoveModel() else moves.scaled((o["moves"] ?: "1.0").toDouble())).let { m ->
                val f = (o["omit"] ?: "1").toDouble()
                val m2 = if (f == 1.0) m else MoveModel(m.pInsert, m.insRepeat, m.insAdjacent, m.insOther, minOf(0.5, m.pOmitDouble * f), m.pOmitOther * f, m.pSwap)
                // pomitother=P: the missed-letter rate the decoder assumes, absolute (a doubled letter 8 times as likely, at most 0.2, as MoveModel.fromCounters; pomitdouble=Q overrides)
                o["pomitother"]?.toDouble()?.let { po -> MoveModel(m2.pInsert, m2.insRepeat, m2.insAdjacent, m2.insOther, o["pomitdouble"]?.toDouble() ?: minOf(0.2, 8 * po), po, m2.pSwap) } ?: m2
            })
    // probe=FILE: the typed strings of FILE (SplitProbe.kt) through the first dec system of the systems file; model=1 adds the cascade with the real model
    a["probe"]?.let { f ->
        val sp = specs.first { it.getOrNull(1) == "dec" }
        val o = sp.drop(2).associate { it.substringBefore('=') to it.substringAfter('=') }
        val p = decParams(o)
        val tm = touchModel(o["touch"] ?: "personal", (o["tscale"] ?: "1.0").toDouble()).let { t0 -> val s = o["dslip"]?.toDouble() ?: 0.0; if (s > 0.0) t0.withSlip(s, TouchModel.SLIP_DIRECTIONS) else t0 }
        val d1 = Decoder(lex, tm, lm(o["lm"] ?: "uni"), p)
        val casc = if (a["model"] == "1") Cascade(d1, lm("real"), p, 1.3, 3.0, 2.0, 2.5, 4, 2.5, "unsure", 1.0, 1.0, 1.3, 3.0).also { it.mix = true } else null
        splitProbe(f, sim, d1, p, unk, if (a["model"] == "1") lm("real") else null, casc)
        System.out.flush(); Runtime.getRuntime().halt(0)
    }
    class Inst(val label: String, val sys: EvalSystem)
    val spaceCores = HashMap<String, SpaceFixCore>(); val spaceStats = Metrics()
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
                val p = decParams(o)
                // dslip=S: the decoder's touch model assumes a slip share S (the live decoder assumes 0.01)
                val tm = touchModel(o["touch"] ?: "personal", (o["tscale"] ?: "1.0").toDouble()).let { t0 -> val s = o["dslip"]?.toDouble() ?: 0.0; if (s > 0.0) t0.withSlip(s, TouchModel.SLIP_DIRECTIONS) else t0 }
                val dec = Decoder(lex, tm, CountingLm(lm(o["lm"] ?: "uni"), label), p)
                // the user's dictionaries: userf=F gives every out-of-lexicon word of the text (the words this typist keeps) the stored frequency F; usermode: both, lookup (the typed string is protected only), overlay (the words are candidates only)
                val userF = (o["userf"] ?: "0").toInt(); val userMode = o["usermode"] ?: "both"
                // userclean=1: only words that are no single typing mistake away from a lexicon word (names, slang, jargon; not the typos of the corpus)
                val userTypes = oolTypes.filter { w -> w.all { c -> c in 'a'..'z' || c == '\'' } }.filter { w -> o["userclean"] != "1" || !oneEditFromLexicon(w, lex) }
                val userTypeSet = userTypes.toHashSet()
                if (userF > 0 && userMode != "lookup") dec.userWords = UserWords.build(lex, userTypes.map { it to userF })
                val litLp = if (userF > 0 && userMode != "overlay") UserWords.lpOf(lex, userF) else null
                EvalSystem(label) { t, ctx ->
                    val lit = dec.literalOf(t.xs, t.ys)
                    val r = dec.decode(t.xs, t.ys, ctx, if (litLp != null && lit in userTypeSet) litLp else null)
                    val out = r.output
                    // cands=all: every hypothesis instead of the top 3 (the "top3" metrics then say whether the intended word was a candidate at all)
                    Pair(out, if (o["cands"] == "all") r.ranked.map { it.text } else r.top(3))
                }
            }
            "seg" -> {   // segmentation (SegEval.kt): mode=hb (a plain corrector acts, the decoder's split rule on top: rule=new|old, M= the old rule's margin) or mode=dec (the decoder acts)
                val od = o.filterKeys { it !in setOf("mode", "rule", "M", "base", "check") }
                val tm = touchModel(o["touch"] ?: "personal", (o["tscale"] ?: "1.0").toDouble())
                val dec = Decoder(lex, tm, CountingLm(lm(o["lm"] ?: "uni"), label), decParams(od))
                val chk = if (o["check"] == "1") Decoder(lex, tm, lm(o["lm"] ?: "uni"), decParams(od + ("words" to "1"))) else null
                val ss = SegSystem(label, dec, if (o["mode"] == "dec") null else PlainCorrector(lex, if (o["base"] == "plain2") 2 else 1), geometry,
                    if (o["rule"] == "old") (o["M"] ?: "10").toDouble() else null, chk)
                EvalSystem(label) { t, ctx -> ss.run(t, ctx) }
            }
            "spacefix" -> {   // space repair on top of a plain corrector (SpaceFix.kt): M=margin prior=hiddenSpacePrior base=plain1|plain2 check=1 (verify the prior equals a margin shift by decoding with it)
                val od = o.filterKeys { it !in setOf("M", "prior", "base", "check") }
                val pr = (o["prior"] ?: "0").toDouble()
                fun core(prior: Double): SpaceFixCore = spaceCores.getOrPut("${od.toSortedMap()}|${o["base"] ?: "plain1"}|$prior") {
                    val tm = touchModel(o["touch"] ?: "personal", (o["tscale"] ?: "1.0").toDouble())
                    SpaceFixCore(Decoder(lex, tm, CountingLm(lm(o["lm"] ?: "uni"), "spacefix"), decParams(od + ("hsprior" to prior.toString()))), PlainCorrector(lex, if (o["base"] == "plain2") 2 else 1), geometry)
                }
                val sfs = SpaceFixSystem(core(0.0), (o["M"] ?: "3").toDouble(), decParams(od).alpha * pr, if (o["check"] == "1") core(pr) else null, spaceStats)
                EvalSystem(label) { t, ctx -> sfs.run(t, ctx) }
            }
            "casc" -> {   // cascade: the decoder with the cheap model decides; where it is unsure the real model rescores the top few (Cascade.kt)
                val p = decParams(o)
                val tm = touchModel(o["touch"] ?: "personal", (o["tscale"] ?: "1.0").toDouble())
                val d1 = Decoder(lex, tm, lm(o["lm"] ?: "ngram"), p)
                val casc = Cascade(d1, CountingLm(lm(o["lm2"] ?: "real"), label), p, (o["alpha2"] ?: "1.3").toDouble(), (o["margin2"] ?: "3.0").toDouble(),
                    (o["apos2"] ?: "2.0").toDouble(), (o["t"] ?: "3").toDouble(), (o["k"] ?: "4").toInt(), (o["tu"] ?: o["t"] ?: "3").toDouble(), o["ask"] ?: "unsure", (o["w"] ?: "1.0").toDouble(), (o["wo"] ?: o["w"] ?: "1.0").toDouble(), (o["alphao"] ?: o["alpha2"] ?: "1.3").toDouble(), (o["margino"] ?: o["margin2"] ?: "3.0").toDouble())
                casc.mix = o["mix"] == "1"   // mix=1: the second decision by the mixture (CascadeRule.decide)
                EvalSystem(label) { t, ctx -> casc.run(t, ctx) }
            }
            "dump" -> {   // feature dump for fitting the decision rule offline (FeatureDump.kt): the decoder decides, the model scores its top k and the literal
                val p = decParams(o)
                val tm = touchModel(o["touch"] ?: "personal", (o["tscale"] ?: "1.0").toDouble())
                val d1 = Decoder(lex, tm, lm(o["lm"] ?: "ngram"), p)
                val pw = java.io.PrintWriter(java.io.FileWriter("${o["out"] ?: error("dump: out=PREFIX")}-$seed.tsv"), true)
                val fd = FeatureDump(d1, CountingLm(lm(o["lm2"] ?: "real"), label), p, (o["k"] ?: "8").toInt(), (o["t"] ?: "2.5").toDouble(),
                    (o["tu"] ?: o["t"] ?: "2.5").toDouble(), pw)
                EvalSystem(label) { t, ctx -> fd.run(t, ctx) }
            }
            "tdump" -> {   // slips (TailDump.kt): one decoder per assumed slip share (slips=S1:S2:...), the model scores the union of their sets
                val p = decParams(o)
                val tm = touchModel(o["touch"] ?: "personal", (o["tscale"] ?: "1.0").toDouble())
                val shares = (o["slips"] ?: "0").split(':').map { it.toDouble() }
                val dirs = o["sdirs"]?.split(':')?.map { it.toDouble() }?.toDoubleArray() ?: TouchModel.SLIP_DIRECTIONS
                val decs = o["chans"]?.let { cs -> val s0 = shares[0]; cs.split(':').map { c -> Decoder(lex, if (s0 > 0) tm.withSlip(s0, dirs) else tm, lm(o["lm"] ?: "ngram"), decParams(o + ("chan" to c))) } }
                    ?: shares.map { s -> Decoder(lex, if (s > 0) tm.withSlip(s, dirs) else tm, lm(o["lm"] ?: "ngram"), p) }
                val pw = java.io.PrintWriter(java.io.FileWriter("${o["out"] ?: error("tdump: out=PREFIX")}-$seed.tsv"), true)
                val td = TailDump(decs, CountingLm(lm(o["lm2"] ?: "real"), label), (o["k"] ?: "4").toInt(), lex, pw)
                EvalSystem(label) { t, ctx -> td.run(t, ctx) }
            }
            "cdump" -> {   // completions (CompleteDump.kt): what the side slots of the strip hold after each tap, today's strip against the completion layouts; no model scoring, the table only
                val p = decParams(o)
                val tm = touchModel(o["touch"] ?: "personal", (o["tscale"] ?: "1.0").toDouble())
                val d1 = Decoder(lex, tm, lm(o["lm"] ?: "ngram"), p)
                if (o["table"] != "0") lm(o["lm2"] ?: "real")   // loads the native model (the table is read from it directly)
                val cp = CompletionParams(results = (o["results"] ?: "4").toInt(), pool = (o["pool"] ?: "40").toInt(), lmWeight = (o["lmw"] ?: "1.0").toDouble(),
                    modelWeight = (o["mw"] ?: "0.75").toDouble(), dropNats = (o["drop"] ?: "14").toDouble())
                val pw = java.io.PrintWriter(java.io.FileWriter("${o["out"] ?: error("cdump: out=PREFIX")}-$seed.tsv"), true)
                val cd = CompleteDump(d1, lex, chars, geometry, o["table"] != "0", cp, pw)
                EvalSystem(label) { t, ctx -> cd.run(t, ctx) }
            }
            "mdump" -> {   // middle completion (MidDump.kt): per tap the best completion of the printed string and its lead over the other words, n-gram alone
                val p = decParams(o)
                val tm = touchModel(o["touch"] ?: "personal", (o["tscale"] ?: "1.0").toDouble())
                val d1 = Decoder(lex, tm, lm(o["lm"] ?: "ngram"), p)
                val cp = CompletionParams(results = (o["results"] ?: "10").toInt(), pool = (o["pool"] ?: "40").toInt(), lmWeight = (o["lmw"] ?: "1.0").toDouble(),
                    modelWeight = 0.0, dropNats = (o["drop"] ?: "14").toDouble(), minExtra = 0)
                val pw = java.io.PrintWriter(java.io.FileWriter("${o["out"] ?: error("mdump: out=PREFIX")}-$seed.tsv"), true)
                val md = MidDump(d1, lex, chars, geometry, cp, pw)
                EvalSystem(label) { t, ctx -> md.run(t, ctx) }
            }
            "sdump" -> {   // short words (ShortDump.kt): the feature dump with typed and intended lengths, the intended string's class and the short-unknown bonus
                val p = decParams(o)
                val tm = touchModel(o["touch"] ?: "personal", (o["tscale"] ?: "1.0").toDouble())
                val d1 = Decoder(lex, tm, lm(o["lm"] ?: "ngram"), p)
                val pw = java.io.PrintWriter(java.io.FileWriter("${o["out"] ?: error("sdump: out=PREFIX")}-$seed.tsv"), true)
                val sd = ShortDump(d1, CountingLm(lm(o["lm2"] ?: "real"), label), p, (o["k"] ?: "4").toInt(), (o["t"] ?: "2.5").toDouble(), lex, pw)
                EvalSystem(label) { t, ctx -> sd.run(t, ctx) }
            }
            "prev" -> {   // right-context check of the previous word (PrevSim.kt): the decoder decides, injected real-word errors, the model scores the previous word's alternatives with the next word
                val p = decParams(o)
                val tm = touchModel(o["touch"] ?: "personal", (o["tscale"] ?: "1.0").toDouble())
                val d1 = Decoder(lex, tm, lm(o["lm"] ?: "ngram"), p)
                val pw = java.io.PrintWriter(java.io.FileWriter("${o["out"] ?: error("prev: out=PREFIX")}-$seed.tsv"), true)
                val ps = PrevSim(d1, CountingLm(lm(o["lm2"] ?: "real"), label), lex, sim, (o["inject"] ?: "0.01").toDouble(), seed, pw)
                EvalSystem(label) { t, ctx -> ps.run(t, ctx) }
            }
            else -> error("system kind $kind")
        }
        Inst(label, LmCounts.counted(sysObj))
    }
    val metrics = insts.map { Metrics() }
    val trueCtx = a["ooctx"] == "1"
    val trueCtxLabels = specs.filter { s -> s.drop(2).contains("ooctx=1") }.map { it[0] }.toSet()
    // run
    // TOKDUMP=file: one line per system and token (label, index, intended, literal, output, ool words, hidden spaces, words, misspelling), for analyses of the outcomes per token
    val tokDump = System.getenv("TOKDUMP")?.let { java.io.PrintWriter(java.io.BufferedWriter(java.io.FileWriter(it, false)), false) }
    var done = 0; var tokensSeen = 0; var lastStatus = System.nanoTime(); val warm = minOf(400, text.sentences.sumOf { it.size } / 6)
    val total = text.sentences.sumOf { it.size }
    val oovDump = System.getenv("OOVDUMP")?.let { java.io.PrintWriter(java.io.FileWriter(it, true)) }
    var wordsDone = 0
    for ((si, sent) in text.sentences.withIndex()) {
        val toks = sim.type(sent, text.ool[si], rnd)
        val ctxs = insts.map { ArrayList<String>() }
        val trueCtxList = ArrayList<String>()
        for (tok in toks) {
            val lit = Literal.printed(geometry, tok.xs, tok.ys)
            // literals outside the lexicon: the intended word itself (a word the typist keeps) or a slip (the share the decision rule of an unknown literal is about)
            if (tok.intended.size == 1 && lit.isNotEmpty() && lex.indexOf(lit) < 0 && metrics.isNotEmpty())
                metrics[0].add(if (Eval.norm(lit) == Eval.norm(tok.text)) "litunk_intended" else "litunk_slip")
            for ((k, inst) in insts.withIndex()) {
                val t0 = System.nanoTime()
                val (out, top3) = inst.sys.run(tok, if (trueCtx || inst.label in trueCtxLabels) trueCtxList else ctxs[k])
                val dt = System.nanoTime() - t0
                ctxs[k].addAll(out.split(' ').filter { it.isNotEmpty() })
                Eval.score(metrics[k], tok, lit, out, top3, dt, tokensSeen >= warm)
                tokDump?.println("${inst.label}\t$tokensSeen\t${tok.text}\t$lit\t$out\t${tok.oolWords}\t${tok.hiddenSpaces}\t${tok.intended.size}\t${tok.misspelled ?: "-"}\t${tok.omits}")
                if (oovDump != null && tok.oolWords > 0 && tok.intended.size == 1 && Eval.norm(lit) == Eval.norm(tok.text) && tok.text.all { it in 'a'..'z' }) {
                    var md = 0.0
                    for ((i, ch) in tok.text.withIndex()) { val c = truth.shiftedCentre(ch.code); md = maxOf(md, Math.hypot(tok.xs[i] - c[0], tok.ys[i] - c[1]) / geometry.pitch) }
                    oovDump.println("${inst.label}\t${tok.text}\t${if (out == lit) "-" else out}\t%.2f".format(md))
                }
            }
            trueCtxList.addAll(tok.intended)
            tokensSeen++
            wordsDone += tok.intended.size
        }
        done++
        tokDump?.flush()
        if (System.nanoTime() - lastStatus > 5e9) {
            lastStatus = System.nanoTime()
            status("sim words $wordsDone/$total sentences $done/${text.sentences.size} seed $seed")
        }
    }
    println("INFO\tseed=$seed split=$split natural_ool=%.4f injected_ool=%.4f lexicon=${lex.size} moves_ins=%.5f omit_other=%.5f omit_double=%.4f swap=%.5f".format(
        text.naturalOolShare, text.injectedShare, moves.pInsert, moves.pOmitOther, moves.pOmitDouble, moves.pSwap))
    for ((k, inst) in insts.withIndex()) {
        println("RESULT\t${inst.label}\t" + (metrics[k].v.entries.joinToString(";") { "${it.key}=${it.value}" }) + LmCounts.suffix(inst.label))
    }
    spaceCores.values.forEach { println(it.info()) }
    SegBook.print()
    if (spaceStats.v.isNotEmpty()) println("INFO\tspacefix prior check: " + spaceStats.v)
    (lms["real"] as? RealLm)?.let { println("INFO\treal model: ${it.scoreCalls} calls, ${it.scoredWords} words scored, %.1f ms per call".format(it.nanosInModel / 1e6 / maxOf(1L, it.scoreCalls))); it.close() }
    oovDump?.close()
    status("done words $wordsDone")
}

/** `EvalMain touchval export=PATH`: held-out likelihood of the touch model variants on the real tap sample. */
fun touchValidation(args: List<String>) {
    val a = kv(args)
    val ex = ExportReader.read(a["export"] ?: System.getenv("VB_EXPORT") ?: error("export path"))
    val ref = ex.referenceProfile(); val ids = ex.profilesLike(ref)
    println("INFO taps in sample (reference-geometry profiles, letters): ${ex.sample.count { it.profile in ids && it.target in 'a'.code..'z'.code }}")
    for (r in TouchValidation.run(ex)) println(String.format("%-36s held-out log-lik per tap: all %6.3f  left thumb %6.3f  right thumb %6.3f  (n=%d)", r.variant, r.llAll, r.llLeft, r.llRight, r.n))
    val (tw, ts) = TouchOpts.tailOf(a["tail"])
    val t = TouchValidation.keyDecision(ex, FitOptions(tailWeight = tw, tailScale = ts))
    println(String.format("key decision, wrong per 1000 labelled taps (5-fold): nearest printed centre %.1f, nearest shifted centre %.1f, maximum likelihood %.1f", t.first, t.second, t.third))
    // fitted offsets by row and hand, from the statistics cells
    val geo = ref.geometry()
    val m = TouchModel.fit(geo, ex.modelSums(ref), FitOptions(tailWeight = tw, tailScale = ts))
    for (row in 1..3) for (hand in 0..1) {
        val ks = geo.keys.filter { it.isLetter && geo.row(it) == row && geo.hand(it) == hand }
        val ps = ks.map { m.param(it.code) }
        val n = ps.sumOf { it.n }
        println(String.format("offset row %d %s: dx %+.2f dy %+.2f sd_x %.2f sd_y %.2f (n=%.0f)", row, if (hand == 0) "L" else "R",
            ps.sumOf { it.ox * it.n } / n, ps.sumOf { it.oy * it.n } / n, Math.sqrt(ps.sumOf { it.cov.a * it.n } / n), Math.sqrt(ps.sumOf { it.cov.d * it.n } / n), n))
    }
    val sp = m.param(32)
    println(String.format("space: dx %+.2f dy %+.2f sd_x %.2f sd_y %.2f (n=%.0f)", sp.ox, sp.oy, Math.sqrt(sp.cov.a), Math.sqrt(sp.cov.d), sp.n))
}

fun selfConsistencyMain(args: List<String>) {
    val a = kv(args)
    val ex = ExportReader.read(a["export"] ?: System.getenv("VB_EXPORT") ?: error("export path"))
    val (w, s) = TouchOpts.tailOf(a["tail"])   // spread=A,B,... scans the covariance factors (default 1 only: the model as fitted)
    for (cs in (a["spread"] ?: "1").split(',').map { it.toDouble() }) {
        val (real, sim) = selfConsistency(ex, FitOptions(tailWeight = w, tailScale = s, covScale = cs))
        println(String.format("tail %s,%s spread %s: wrong-key per 1000 taps, real labelled sample %.1f, taps drawn from the model fitted to the cells %.1f", w, s, cs, real, sim))
    }
}

/**
 * `EvalMain tapscript data=DIR out=FILE seed=S words=N [split=test]`: writes simulated typing as a script for replay on a real keyboard, one JSON
 * object per line: {"id", "text" (the intended sentence; apostrophes are in the text but never tapped: the layout has no apostrophe key),
 * "taps": [{"k": aimed key ("a".."z", "space"), "dx", "dy": landing offset from that key's center in key widths}]}. The taps are exactly the
 * simulated fingers: every injected error, in order; a space that landed on a letter is still a "space" tap with its offset. Every sentence ends with a
 * Space tap on the bar. Same simulator and fitted touch model as the evaluation. Synthetic data derived from the user's touch model: never committed.
 */
fun tapScript(args: List<String>) {
    val a = kv(args)
    val dataDir = a["data"] ?: error("data=DIR needed")
    val out = a["out"] ?: error("out=FILE needed")
    val seed = (a["seed"] ?: "1").toLong()
    val target = (a["words"] ?: "800").toInt()
    val ex = ExportReader.read(a["export"] ?: System.getenv("VB_EXPORT") ?: error("export path"))
    val ref = ex.referenceProfile()
    val geometry = ref.geometry()
    val tp = TouchOpts(a)
    val truth = tp.typist(geometry, ex.modelSums(ref))
    val lex = Lexicon.load("$dataDir/lexicon.tsv", 100000, 0.02)
    val pool = OolPool.fromTrain("$dataDir/train.txt", lex)
    val text = Eval.loadText("$dataDir/${a["split"] ?: "test"}.txt", lex, pool, 20 * target, seed, 0.025)
    val sim = Simulator(geometry, truth, SimRates.fromCounters(ex::counter), lex)
    val rnd = Random(seed * 7919 + 17)
    fun keyName(c: Int) = if (c == 32) "space" else c.toChar().toString()
    var words = 0; var sentences = 0; var tokens = 0; var wrongTokens = 0; var tapsTotal = 0
    File(out).bufferedWriter().use { w ->
        for ((si, sent) in text.sentences.withIndex()) {
            if (sent.size !in 6..14 || words >= target) continue
            val trace = ArrayList<DoubleArray>()
            val toks = sim.type(sent, text.ool[si], rnd, trace)
            trace.add(doubleArrayOf(32.0, 0.0, 0.0).also { val p = sim.finalSpace(rnd); it[1] = p[0]; it[2] = p[1] })
            for (t in toks) { tokens++; if (Eval.norm(Literal.printed(geometry, t.xs, t.ys)) != Eval.norm(t.text)) wrongTokens++ }
            val sb = StringBuilder("{\"id\":$sentences,\"text\":\"${sent.joinToString(" ")}\",\"taps\":[")
            for ((i, t) in trace.withIndex()) {
                val k = geometry.byCode[t[0].toInt()]!!
                if (i > 0) sb.append(',')
                sb.append("{\"k\":\"").append(keyName(t[0].toInt())).append("\",\"dx\":").append(String.format(java.util.Locale.US, "%.3f", (t[1] - k.cx) / geometry.pitch))
                    .append(",\"dy\":").append(String.format(java.util.Locale.US, "%.3f", (t[2] - k.cy) / geometry.pitch)).append('}')
            }
            sb.append("]}")
            w.write(sb.toString()); w.newLine()
            words += sent.size; sentences++; tapsTotal += trace.size
        }
    }
    println(String.format("tapscript %s: %d sentences, %d words, %d taps; %d tokens (a missed space merges two words), literal wrong before correction: %.1f%% of tokens",
        out, sentences, words, tapsTotal, tokens, 100.0 * wrongTokens / tokens))
}

/** Whether [w] differs from a word of [lex] by one substitution, deletion, insertion or swap of neighbors (a typo of it, as far as the lexicon can tell). */
fun oneEditFromLexicon(w: String, lex: Lexicon): Boolean {
    val abc = "abcdefghijklmnopqrstuvwxyz"
    for (i in w.indices) {
        if (lex.indexOf(w.removeRange(i, i + 1)) >= 0) return true
        for (c in abc) { if (c != w[i] && lex.indexOf(w.substring(0, i) + c + w.substring(i + 1)) >= 0) return true }
        if (i + 1 < w.length && lex.indexOf(w.substring(0, i) + w[i + 1] + w[i] + w.substring(i + 2)) >= 0) return true
    }
    for (i in 0..w.length) for (c in abc) if (lex.indexOf(w.substring(0, i) + c + w.substring(i)) >= 0) return true
    return false
}
