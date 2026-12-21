// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import java.io.File
import java.util.Random
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * `EvalMain keyprior key=value ...`: simulated typing, tap by tap, under several key decision rules; with a key prior the decision of each tap
 * uses P(next key) computed from the taps of the word so far (docs/engine-decoder.md section 20). Keys: data=DIR (lexicon.tsv and the texts),
 * export=PATH (the typist's touch model; default: VB_EXPORT), asset=PATH (the bundled n-gram; absent: unigram), split=dev|test, words=N, seed=S,
 * systems=FILE (lines `label base=printed|static|edge|bayes [gamma=G cap=C core=F]`; the prior is used when gamma is given; default set if absent).
 * Output: RESULT lines (summed counts) for `EvalMain keyprior-merge FILE...`, which prints rates with standard errors over the shards.
 */
fun keyPriorEval(args: List<String>) {
    val a = args.filter { '=' in it }.associate { it.substringBefore('=') to it.substringAfter('=') }
    val dataDir = a["data"] ?: error("data=DIR")
    val ex = ExportReader.read(a["export"] ?: System.getenv("VB_EXPORT") ?: error("export=PATH"))
    val split = a["split"] ?: "dev"
    val words = (a["words"] ?: "3000").toInt()
    val seed = (a["seed"] ?: "1").toLong()
    val statusFile = System.getenv("JOB_STATUS")
    fun status(s: String) { if (statusFile != null) File(statusFile).writeText(s + "\n") }

    val ref = ex.referenceProfile()
    val geometry = ref.geometry()
    val sums = ex.modelSums(ref)
    val tp = TouchOpts(a, if ("tail" in a) "tail" else "typtail")   // tail=W,S (earlier name typtail): the typist's tail; dtail=W,S: the tail of the keyboard's model of them; spread=X
    val spread = tp.spread   // 1 = the covariance as fitted; a value below 1 is an operator's calibration against their own labeled sample
    // the typist (and the keyboard's model of them): `typist=iso` lands at the printed centers with one isotropic spread (where the earlier one-width assumption is exact)
    val typist = a["typist"] ?: "perkey"
    // `tail=P,S` (weight, variance factor; default the app's tail) is the typist's; `dtail=P,S` the tail of the keyboard's model of the typist (the decoders and the prior systems; default the app's tail); `typsd=SX,SY`: a public typist instead of the export's statistics:
    // printed centers, one width across and one up and down for every letter (pitches; the bar 1.5 x), e.g. the How We Type medians 0.21,0.232
    val typTail = tp.tail
    val typSd = a["typsd"]?.split(',')?.map { it.toDouble() }
    fun touchOf(tail: Pair<Double, Double>): TouchModel = typSd?.let { sd ->
        TouchModel(geometry, geometry.keys.map { k -> val f = if (k.code == 32) 1.5 else 1.0; KeyParams(k.code, 0.0, 0.0, Cov2(f * f * sd[0] * sd[0], 0.0, f * f * sd[1] * sd[1]), 100.0) }, tail.first, tail.second, 0.002)
    } ?: TouchModel.fit(geometry, sums, FitOptions(tailWeight = tail.first, tailScale = tail.second, covScale = spread, variant = if (typist == "iso") TouchVariant.ISOTROPIC_CENTRES else TouchVariant.PER_KEY))
    val tm = touchOf(typTail)   // the typist: draws the taps
    val dtm = if (tp.dtail == typTail) tm else touchOf(tp.dtail)   // the keyboard's model of them: the decoders and the prior systems
    status("loading")
    val lex = Lexicon.load("$dataDir/lexicon.tsv", Int.MAX_VALUE, 0.02)
    val chars = CharModel(lex.words, 1.0, 3)
    val lm: LanguageModel = a["asset"]?.let { AssetLm(NgramAsset.read(File(it).readBytes()), lex, chars) } ?: UnigramLm(lex, chars)
    val mass = SubtreeMass.of(lm, lex, chars)
    val (avgLetters, avgDoubles) = textStats("$dataDir/train.txt", 50000)
    val moves = MoveModel.fromCounters(ex::counter, avgLetters, avgDoubles)
    val rates = SimRates.fromCounters(ex::counter)
    // the live decoder's operating point (LiveParams, the one definition LiveDecoder builds its options from; channel=0: the flat spelling model), without the stray-space joins
    val liveChannel = if (a["channel"] == "0") null else SpellingChannel.DEFAULT
    val dec = Decoder(lex, dtm, lm, LiveParams.decoderParams(ngram = a["asset"] != null, moves = moves, channel = liveChannel).also { it.pStraySpace = 0.0 })
    // the same decoder with the keyboard's stray-space joins (LiveParams: P_STRAY_SPACE, JOIN_MARGIN, P_DOUBLE_SPACE, END_MARGIN): `join=1`
    val decJ = Decoder(lex, dtm, lm, LiveParams.decoderParams(ngram = a["asset"] != null, moves = moves, channel = liveChannel))
    val kp = KeyPriorParams(unknownFloor = (a["floor"] ?: "0.05").toDouble())
    // `advfloor=F`: the floor of the confidently wrong prior of `adv=1` systems (default: the same as floor=, i.e. 0.95 on the neighbor)
    val advKp = a["advfloor"]?.let { KeyPriorParams(unknownFloor = it.toDouble()) } ?: kp
    val pool = OolPool.fromTrain("$dataDir/train.txt", lex)
    // `modefile=PATH [shard=K/N]` (URL mode): raw lines (web addresses, or ordinary text with its punctuation) typed as runs of letters, one run a word; `words=` caps the words;
    // for every letter tap whether the token before it is a web address (UrlLike): the metrics u_* (inside) and o_* (outside) count the taps and the wrong keys; the context weight of the
    // systems with `urlscale=` is scaled inside
    val modeFlags = ArrayList<Array<BooleanArray>>()
    val text = a["modefile"]?.let { mf ->
        val sk = (a["shard"] ?: "0/1").substringBefore('/').toInt(); val sn = (a["shard"] ?: "0/1").substringAfter('/').toInt()
        val sents = ArrayList<List<String>>()
        var n = 0
        for ((li, line) in File(mf).readLines().withIndex()) {
            if (li % sn != sk || n >= words) continue
            val runs = ArrayList<String>(); val fl = ArrayList<BooleanArray>()
            var i = 0
            while (i < line.length) {
                if (line[i] !in 'a'..'z' && line[i] !in 'A'..'Z') { i++; continue }
                var j = i; while (j < line.length && (line[j] in 'a'..'z' || line[j] in 'A'..'Z')) j++
                val at = i
                runs += line.substring(i, j).lowercase()
                fl += BooleanArray(j - i) { p -> UrlLike.kindOfText(line.substring(0, at + p), false) != UrlLike.Kind.NONE }
                i = j
            }
            if (runs.isEmpty()) continue
            sents += runs; modeFlags += fl.toTypedArray(); n += runs.size
        }
        Eval.Text(sents, sents.map { s -> BooleanArray(s.size) { s[it] !in lex } }, 0.0, 0.0)
    } ?: Eval.loadText("$dataDir/$split.txt", lex, pool, words, seed, (a["ool"] ?: "0.025").toDouble())
    val rnd = Random(seed * 7919 + 17)
    val rnd2 = Random(seed * 31 + 5)   // the comparison's uniform points (the taps of every system stay those of the earlier runs)
    // `dump=PATH`: per tap of every field system, the eligible candidates' touch terms and floored log priors ("t" lines), and per token the intended word,
    // the literal and the decoder's output ("w" lines): the input of the simulated labels of the gamma learner (docs/engine-decoder.md, "Learning gamma")
    val dumpOut = a["dump"]?.let { java.io.PrintWriter(java.io.BufferedWriter(java.io.FileWriter(it), 1 shl 16)) }
    fun f3(v: Double) = String.format(java.util.Locale.ROOT, "%.3f", v)

    val cands = geometry.keys.filter { it.isLetter || it.isDigit || it.code == 32 }.map { it.code }.toIntArray()
    val alnum = geometry.keys.filter { it.isLetter || it.isDigit }
    val shifted = alnum.map { dtm.shiftedCentre(it.code) }
    val bar = geometry.byCode[32]!!
    val barTop = bar.cy - bar.h / 2
    // letters directly above the bar (the columns where the bar's top edge can move)
    val aboveBar = geometry.keys.filter { it.isLetter && Math.abs(it.cy + it.h / 2 - barTop) < 0.15 * it.h && it.cx + it.w / 2 > bar.cx - bar.w / 2 && it.cx - it.w / 2 < bar.cx + bar.w / 2 }.map { it.code }.toSet()
    // how often each letter and the space are typed (the lexicon's counts, generic): for the approximate space edge
    val letterFreq = DoubleArray(26).also { f -> for (i in 0 until lex.size) for (c in lex.words[i]) if (c in 'a'..'z') f[c - 'a'] += lex.counts[i].toDouble() }
    val lfSum = letterFreq.sum()
    val spaceShare = 1.0 / (1 + avgLetters)
    // `spaceup=F`: the typist's Space taps land F pitches higher (and the keyboard's model of them knows it): a robustness check of the edge
    val spaceUp = (a["spaceup"] ?: "0").toDouble() * geometry.pitch

    fun printedOf(x: Double, y: Double): Key = geometry.printedKey(x, y)
    // `edgebr=F` on a system: the weight of the base rates (how often Space and the letter are typed) in the space edge it carries inside the
    // function (1: the static base's edge, 0: where the two touch densities alone are equal)
    fun staticOf(x: Double, y: Double, base: String, br: Double = 1.0): Int {
        val pk = printedOf(x, y)
        when (base) {
            "printed" -> return pk.code
            "bayes" -> { var b = -1; var bl = Double.NEGATIVE_INFINITY; for (c in cands) { val l = dtm.logDensity(c, x, y); if (l > bl) { bl = l; b = c } }; return b }
        }
        if (pk.code == 32) return 32
        if (base == "edge" && pk.code in aboveBar && y > barTop - 0.30 * geometry.pitch) {
            val ls = br * ln(spaceShare) + dtm.logDensity(32, x, y + spaceUp)
            val ll = br * ln((1 - spaceShare) * letterFreq[pk.code - 'a'.code] / lfSum) + dtm.logDensity(pk.code, x, y)
            if (ls > ll) return 32
        }
        if (!(pk.isLetter || pk.isDigit)) return pk.code
        var bi = 0; var bd = Double.MAX_VALUE
        for (i in alnum.indices) { val dx = shifted[i][0] - x; val dy = shifted[i][1] - y; val d = dx * dx + dy * dy; if (d < bd) { bd = d; bi = i } }
        return alnum[bi].code
    }

    // the model-mixed prior (docs/engine-decoder.md, "Model-mixed key targets"): `mix=A,B [floor=F] [k=K]` on a system with a prior. The model is asked once per
    // word of a sentence after the first, with the intended words before it as the text (as the keyboard's prediction after a space reads the field; a
    // sentence is a message here, so its first word has no model prior, as at a field start), for its best K word-start tokens.
    // the single decision function (docs/engine-decoder.md, "One decision function"): `field=protected|free [gamma=G] [sigma=S] [punct=0|1]` on a system
    // with a prior; `cmp=1` also compares it, tap by tap and at one uniform point per tap, with the old rule (PriorRule with gamma cap core reach of the
    // line, static base = the line's base) under the same prior; `adv=1` gives every letter tap a confidently wrong prior (its nearest neighbor 0.95)
    class Sys(val label: String, val base: String, val rule: PriorRuleParams?, val mix: ModelMixParams? = null, val k: Int = 1024,
              val field: TapFieldParams? = null, val sigma: Double? = null, val punct: Boolean = true, val cmp: Boolean = false, val adv: Boolean = false,
              /** `axes=1`: a width across and one up and down (TapField.sharedSigmas); `edge=1`: the space bar's edge (the static base's) inside the function; `zero=1`: no context term */
              val axes: Boolean = false, val edge: Boolean = false, val zero: Boolean = false,
              /** `edgebr=F` (see [staticOf]); `join=1`: the keyboard's stray-space joins (two tokens over one Space; a word's last letter on the bar + Space) */
              val edgeBr: Double = 1.0, val join: Boolean = false, val slip: Double = 0.0,
              /** `urlscale=F` (with `modefile=`): the context weight times F at the taps typed inside a web address (URL mode, docs "URL mode"); the other taps keep the weight */
              val urlScale: Double? = null,
              /** `urlctx=0` (with `modefile=`): inside a web address the prior is made without the previous words (the word-prefix part of the table only) */
              val urlNoCtx: Boolean = false)
    val specs = (a["systems"]?.let { File(it).readLines() } ?: listOf(
        "printed base=printed", "static base=static", "edge base=edge", "bayes base=bayes",
        "g0.5c2 base=edge gamma=0.5 cap=2 core=0.5", "g1c2 base=edge gamma=1 cap=2 core=0.5", "g1c3 base=edge gamma=1 cap=3 core=0.5",
        "g1c5 base=edge gamma=1 cap=5 core=0.5", "g1.5c3 base=edge gamma=1.5 cap=3 core=0.5", "g1c3k0 base=edge gamma=1 cap=3 core=0",
        "g1c3k.7 base=edge gamma=1 cap=3 core=0.7", "full base=edge gamma=1 cap=99 core=0"))
        .map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
    val systems = specs.map { l ->
        val t = l.split(Regex("\\s+")); val o = t.drop(1).associate { it.substringBefore('=') to it.substringAfter('=') }
        Sys(t[0], o["base"] ?: "edge", o["gamma"]?.let { PriorRuleParams(it.toDouble(), (o["cap"] ?: "3").toDouble(), (o["core"] ?: "0.5").toDouble(), (o["reach"] ?: "Infinity").toDouble()) },
            o["mix"]?.let { m -> val ab = m.split(','); ModelMixParams(ab[0].toDouble(), ab[1].toDouble(), (o["floor"] ?: "0.05").toDouble()) }, (o["k"] ?: "1024").toInt(),
            o["field"]?.let { f -> TapFieldParams.of(TapMode.of(f) ?: error("field=$f"), (o["gamma"] ?: "0.5").toDouble())!!.let { p ->
                TapFieldParams(p.gamma, o["fcap"]?.toDouble() ?: p.capNats, o["fcore"]?.toDouble() ?: p.core, p.reach, o["fmin"]?.toDouble() ?: p.minProb, p.spaceFloor, p.minSigma, p.maxSigma, p.walls, p.maxAxisRatio, softReach = o["fsoft"]?.toDouble() ?: p.softReach, taper = o["ftaper"]?.toDouble() ?: p.taper, taperEnd = o["ftend"]?.toDouble() ?: p.taperEnd,
                    tailWeight = o["ttail"]?.let { t -> if (t == "1") TapFieldParams.TOUCH_TAIL_WEIGHT else t.substringBefore(',').toDouble() } ?: 0.0,
                    tailScale = o["ttail"]?.takeIf { ',' in it }?.substringAfter(',')?.toDouble() ?: TapFieldParams.TOUCH_TAIL_SCALE) } },
            o["sigma"]?.toDouble(), o["punct"] != "0", o["cmp"] == "1", o["adv"] == "1", o["axes"] == "1", o["edge"] == "1", o["zero"] == "1",
            (o["edgebr"] ?: "1").toDouble(), o["join"] == "1", (o["slip"] ?: "0").toDouble(), o["urlscale"]?.toDouble(), o["urlctx"] == "0")
    }
    // `modes=FILE` (`mnotice=P`): the comparison of key-target modes with simulated labels ([ModesSim])
    val modesSim = a["modes"]?.let { ModesSim.parse(File(it).readLines(), (a["mnotice"] ?: "0.7").toDouble(), seed) }
    val fieldOffsets = TapField.offsetsOf(dtm)
    val fieldSigma = TapField.sharedSigma(dtm)
    val zeroKey = KeyPrior(DoubleArray(KeyPrior.CODES.size) { 1.0 }, 1.0, 0)   // the cache key of the field without context
    val candsP = TapField.candidates(geometry, true); val candsN = TapField.candidates(geometry, false)
    System.err.println("FIELD sigma=%.3f P (shared width of the typist's model, before clamping)".format(fieldSigma))
    val fieldSigmas = TapField.sharedSigmas(dtm)
    // the static base's space edge as a move per letter column (px): where, on the letter's center line, the bar takes over from the letter
    fun edgeShiftOf(br: Double): Map<Int, Double> {
        val es = HashMap<Int, Double>()
        for (c in aboveBar) {
            val k = geometry.byCode[c]!!
            if (staticOf(k.cx, barTop - 0.5, "edge", br) != 32) continue
            var lo = barTop - 0.30 * geometry.pitch; var hi = barTop - 0.5    // lo: letter (or the top of the band), hi: bar
            if (staticOf(k.cx, lo, "edge", br) == 32) { es[c] = 0.30 * geometry.pitch; continue }
            repeat(40) { val m = (lo + hi) / 2; if (staticOf(k.cx, m, "edge", br) == 32) hi = m else lo = m }
            es[c] = barTop - hi
        }
        return es
    }
    val edgeShifts = HashMap<Double, Map<Int, Double>>()
    for (br in (listOf(1.0) + systems.map { it.edgeBr }).distinct()) {
        val es = edgeShiftOf(br); edgeShifts[br] = es
        System.err.println("FIELD edge br=%.2f px %s".format(br, es.entries.sortedBy { it.key }.joinToString(" ") { "${it.key.toChar()}=%.1f".format(it.value) }))
    }
    val edgeShift = edgeShifts[1.0]!!
    System.err.println("FIELD sigmas x=%.3f y=%.3f P; edge px %s; typist %s".format(fieldSigmas[0], fieldSigmas[1], edgeShift.entries.sortedBy { it.key }.joinToString(" ") { "${it.key.toChar()}=%.1f".format(it.value) }, typist))
    fun fieldFor(sys: Sys, pr: KeyPrior?, fp: TapFieldParams): TapField =
        TapField(geometry, if (sys.punct) candsP else candsN, fieldOffsets, sys.sigma ?: fieldSigmas[0].takeIf { sys.axes } ?: fieldSigma, if (sys.zero) null else pr, fp,
            sigmaYP = sys.sigma ?: fieldSigmas[1].takeIf { sys.axes } ?: fieldSigma, spaceEdge = if (sys.edge) { val es = edgeShifts[sys.edgeBr]!!; { c -> es[c] ?: 0.0 } } else null, slip = sys.slip)
    val letterKeys = geometry.keys.filter { it.isLetter }
    val areaTop = letterKeys.minOf { it.cy - it.h / 2 }; val areaBottom = bar.cy + bar.h / 2
    /** the confidently wrong prior for a tap aimed at [aim] landing at (x, y): the aim's nearest letter neighbor (to the touch) gets almost everything */
    fun advPrior(aim: Int, x: Double, y: Double): KeyPrior {
        var nb = -1; var bd = Double.MAX_VALUE
        for (k in letterKeys) if (k.code != aim) { val d = (k.cx - x) * (k.cx - x) + (k.cy - y) * (k.cy - y); if (d < bd) { bd = d; nb = k.code } }
        return peakedPrior(nb, advKp)
    }
    val whyOld = IntArray(2)
    /** compares the field's decision [kNew] with the old rule's at (x, y); counters with suffix [sfx] */
    fun compare(m: Metrics, sys: Sys, x: Double, y: Double, prior: KeyPrior, field: TapField, sfx: String) {
        val pk = printedOf(x, y)
        val kNew = field.decide(x, y, pk.code)
        val st = staticOf(x, y, sys.base)
        val old = PriorRule.decide(x, y, st, pk, prior, dtm, cands, sys.rule!!, whyOld)
        m.add("cmp_n$sfx")
        if (kNew == old) return
        m.add("cmp_differ$sfx")
        val k0 = whyOld[0]
        val d = 0.1 * geometry.pitch
        fun oldAt(xx: Double, yy: Double): Int { val p2 = printedOf(xx, yy); return PriorRule.decide(xx, yy, staticOf(xx, yy, sys.base), p2, prior, dtm, cands, sys.rule) }
        val why = when {
            kNew == ','.code || kNew == '.'.code || old == ','.code || old == '.'.code -> "punct"
            (st == 32) != (pk.code == 32) -> "spaceedge"
            k0 >= 0 && k0 != st -> "seam"                                // the old base rules (static regions, touch model) disagree here
            oldAt(x + d, y) != old || oldAt(x - d, y) != old || oldAt(x, y + d) != old || oldAt(x, y - d) != old -> "border"
            PriorRule.inCore(x, y, pk, geometry.pitch, sys.rule.core) -> "core"
            else -> "other"
        }
        m.add("cmp_$why$sfx")
    }
    val metrics = systems.map { Metrics() }
    val tokSeqs = LongArray(systems.size)
    val times = ArrayList<Long>()
    val mixTimes = ArrayList<Long>()
    val ks = systems.filter { it.mix != null }.map { it.k }.distinct()
    if (ks.isNotEmpty()) {
        System.load(a["lib"] ?: error("lib=libvb_llm.so needed for mix= systems"))
        check(dev.vibeboard.llm.NativeLlm.init("").isNotEmpty()) { "no usable CPU backend" }
        val err = dev.vibeboard.llm.NativeLlm.load(a["model"] ?: error("model=GGUF needed"), 512, (a["threads"] ?: "1").toInt())
        check(err.isEmpty()) { "model load: $err" }
        dev.vibeboard.llm.NativeLlm.setStrategy(1)
    }
    val maxK = ks.maxOrNull() ?: 0
    val modelMetrics = Metrics()
    /** per word of [sent] (index 1..): the letter table of each K in [ks]; index 0 (the sentence start) none */
    fun tablesFor(sent: List<String>): Map<Int, Array<ModelLetterTable?>> {
        if (ks.isEmpty()) return emptyMap()
        val out = ks.associateWith { arrayOfNulls<ModelLetterTable>(sent.size) }
        for (wi in 1 until sent.size) {
            val text = truecase(sent.subList(0, wi)).joinToString(" ") + " "
            val t0 = System.nanoTime()
            val st = dev.vibeboard.llm.NativeLlm.setContext(text)
            if (st.isEmpty() || st[0].toInt() != 0) { modelMetrics.add("context_failed"); continue }
            val t1 = System.nanoTime()
            val tt = dev.vibeboard.llm.NativeLlm.topTokens(maxK, true)
            if (tt.isEmpty() || tt[0].toInt() != 0) { modelMetrics.add("top_failed"); continue }
            val n = (tt.size - 1) / 2
            val ids = IntArray(n) { tt[1 + 2 * it].toInt() }; val lps = DoubleArray(n) { tt[2 + 2 * it] }
            val pieces = dev.vibeboard.llm.NativeLlm.tokenPieces(ids).toList()
            val t2 = System.nanoTime()
            for (k in ks) {
                val tb = System.nanoTime()
                out[k]!![wi] = ModelLetterTable.build(pieces, lps, k)
                modelMetrics.add("build_ns_$k", (System.nanoTime() - tb).toDouble()); modelMetrics.add("build_n_$k")
            }
            modelMetrics.add("context_ns", (t1 - t0).toDouble()); modelMetrics.add("top_ns", (t2 - t1).toDouble()); modelMetrics.add("words")
        }
        return out
    }
    val ext = DoubleArray(ModelLetterTable.ALNUM)
    val adjacent: Map<Int, IntArray> = ('a'..'z').associate { c ->
        val ka = geometry.byCode[c.code]!!
        c.code to ('a'..'z').filter { b -> b != c && geometry.byCode[b.code]!!.let { kb -> Math.abs(kb.cx - ka.cx) < 1.6 * geometry.pitch && Math.abs(kb.cy - ka.cy) < 1.2 * ka.h } }.map { it.code }.toIntArray()
    }

    fun draw(code: Int): DoubleArray {
        var p = tm.sample(code, rnd)
        if (code == 32 && spaceUp != 0.0) p = doubleArrayOf(p[0], p[1] - spaceUp)
        for (r in 0 until 3) { val k = printedOf(p[0], p[1]); if (k.isLetter || k.isDigit || k.code == 32) return p; p = tm.sample(code, rnd); if (code == 32 && spaceUp != 0.0) p = doubleArrayOf(p[0], p[1] - spaceUp) }
        return p
    }
    fun aims(word: String): IntArray {   // the simulator's mistakes (Simulator.aims)
        val letters = word.filter { it in 'a'..'z' }.map { it.code }.toMutableList()
        if (letters.size >= 2 && rnd.nextDouble() < rates.swapWord) {
            val c = (0 until letters.size - 1).filter { letters[it] != letters[it + 1] }
            if (c.isNotEmpty()) { val i = c[rnd.nextInt(c.size)]; val t = letters[i]; letters[i] = letters[i + 1]; letters[i + 1] = t }
        }
        if (letters.size >= 2 && rnd.nextDouble() < rates.missedWord) {
            val w = DoubleArray(letters.size) { if (it > 0 && letters[it] == letters[it - 1]) rates.doubleFactor else 1.0 }
            var u = rnd.nextDouble() * w.sum(); var r = 0
            while (r < w.size - 1 && u >= w[r]) { u -= w[r]; r++ }
            letters.removeAt(r)
        }
        if (letters.isNotEmpty() && rnd.nextDouble() < rates.extraWord) {
            val pos = rnd.nextInt(letters.size + 1); val prev = if (pos > 0) letters[pos - 1] else letters[0]
            val u = rnd.nextDouble() * (rates.extraRepeat + rates.extraAdjacent + rates.extraOther)
            letters.add(pos, when { u < rates.extraRepeat -> prev; u < rates.extraRepeat + rates.extraAdjacent -> adjacent[prev]!!.let { it[rnd.nextInt(it.size)] }; else -> 'a'.code + rnd.nextInt(26) })
        }
        return letters.toIntArray()
    }

    var wordsDone = 0; var lastStatus = System.nanoTime(); var priorCalls = 0L
    for ((si, sent) in text.sentences.withIndex()) {
        // the finger's touches: (aimed code, x, y, word index or -1 for a space)
        val tr = ArrayList<DoubleArray>()
        for ((wi, w) in sent.withIndex()) {
            for ((pos, c) in aims(w).withIndex()) { val p = draw(c); tr += doubleArrayOf(c.toDouble(), p[0], p[1], wi.toDouble(), pos.toDouble()) }
            if (wi < sent.size - 1) { val p = draw(32); tr += doubleArrayOf(32.0, p[0], p[1], -1.0, -1.0) }
        }
        val ool = text.ool[si]
        val cache = HashMap<String, KeyPrior>()
        val tables = tablesFor(sent)
        val mixCache = HashMap<String, KeyPrior>()
        for ((s, sys) in systems.withIndex()) {
            val fieldCache = java.util.IdentityHashMap<KeyPrior, TapField>()
            val urlFieldCache = java.util.IdentityHashMap<KeyPrior, TapField>()
            val modeFields = java.util.IdentityHashMap<KeyPrior, Array<TapField>>()
            var modeTap: Array<TapField>? = null
            val m = metrics[s]
            val out = ArrayList<String>(); val lit = ArrayList<String>()
            val tx = ArrayList<Double>(); val ty = ArrayList<Double>(); val ts = StringBuilder(); var start = 0
            val wordOk = BooleanArray(sent.size) { true }
            var tokWi = -1
            val toSpaceW = BooleanArray(sent.size); val spLostW = BooleanArray(sent.size)
            // the last token, ended by the Space tap at (sx, sy): its taps and its words in [out] (for the joins of `join=1`)
            class Tok(val xs: DoubleArray, val ys: DoubleArray, val at: Int, val count: Int, val sx: Double, val sy: Double)
            var last: Tok? = null
            fun flush(sx: Double = Double.NaN, sy: Double = Double.NaN) {
                if (ts.isEmpty()) {
                    // a Space right after the Space that ended a one-word token: the word-end reading (its last letter tapped on the bar)
                    val p = last
                    if (sys.join && sx.isFinite() && p != null && p.count == 1 && p.at + 1 == out.size) {
                        val jr = decJ.decodeLetterEnd(p.xs, p.ys, null, out[p.at], p.sx, p.sy, out.subList(0, p.at).toList())
                        m.add("end_n")
                        val jt = jr?.text
                        if (jr != null && jt != null && jr.join) { m.add("ends"); out.removeAt(p.at); out.addAll(jt.split(' ').filter { it.isNotEmpty() }) }
                    }
                    last = null
                    return
                }
                val xs = tx.toDoubleArray(); val ys = ty.toDoubleArray()
                val r = dec.decode(xs, ys, out.takeLast(2), null, ts.toString())
                lit.add(ts.toString())
                modesSim?.token(sys.label, m, sent.getOrNull(tokWi), ts.toString(), r.output)
                if (dumpOut != null) { dumpOut.println("w $s ${tokSeqs[s]} ${sent.getOrNull(tokWi) ?: "-"} ${lit.last()} ${r.output.replace(' ', '_')}"); tokSeqs[s]++ }
                tx.clear(); ty.clear(); ts.setLength(0)
                val p = last
                if (sys.join && p != null && p.count == 1 && p.at + 1 == out.size && !r.output.contains(' ')) {
                    // two tokens over one Space: their best reading as one word against two (Decoder.decodeJoin, the keyboard's margin)
                    val jr = decJ.decodeJoin(p.xs, p.ys, null, out[p.at], p.sx, p.sy, xs, ys, null, r.output, out.subList(0, p.at).toList())
                    m.add("join_n")
                    val jt = jr?.text
                    if (jr != null && jt != null && jr.join) {
                        m.add("joins"); out.removeAt(p.at); out.addAll(jt.split(' ').filter { it.isNotEmpty() })
                        last = null
                        return
                    }
                }
                val at = out.size
                out.addAll(r.output.split(' ').filter { it.isNotEmpty() })
                last = if (sx.isFinite()) Tok(xs, ys, at, out.size - at, sx, sy) else null
            }
            var lastWi = 0
            for ((i, t) in tr.withIndex()) {
                val aim = t[0].toInt(); val x = t[1]; val y = t[2]; val wi = t[3].toInt(); val pos = t[4].toInt()
                if (wi >= 0) lastWi = wi
                val inMode = wi >= 0 && modeFlags.isNotEmpty() && modeFlags[si][wi].let { it.isNotEmpty() && it[minOf(pos, it.size - 1)] }
                if (ts.isEmpty()) { start = i; tokWi = wi }
                val st = staticOf(x, y, sys.base)
                var k = st
                if (sys.rule != null) {
                    val ctx = if (sys.urlNoCtx && inMode) emptyList() else out.takeLast(2)
                    val key = "$start|${ts.length}|$ts|${ctx.joinToString(" ")}"
                    val ngPrior = cache.getOrPut(key) {
                        val t0 = System.nanoTime()
                        val p = dec.keyPrior(tx.toDoubleArray(), ty.toDoubleArray(), ctx, mass, kp, ts.toString())
                        val dt = System.nanoTime() - t0
                        priorCalls++
                        if (priorCalls > 300 && times.size < 200000) times.add(dt)
                        m.add("prior_len_${minOf(ts.length, 8)}"); m.add("prior_ns_${minOf(ts.length, 8)}", dt.toDouble())
                        p
                    }
                    val mix = sys.mix
                    val prior = if (mix == null) ngPrior else {
                        // the word being typed: the aimed word of a letter, the last one for a space
                        val table = tables[sys.k]?.getOrNull(lastWi)
                        if (table == null) ngPrior else mixCache.getOrPut("$key|${sys.k}|${mix.ngram}|${mix.model}|${mix.floor}|$lastWi") {
                            val t0 = System.nanoTime()
                            val p = ModelKeyPrior.mix(ngPrior, table, ts, mix, ext)
                            val dt = System.nanoTime() - t0
                            if (mixTimes.size < 200000) mixTimes.add(dt)
                            m.add("mix_calls"); if (p !== ngPrior) m.add("mix_used")
                            p
                        }
                    }
                    val fp = sys.field
                    val adv = sys.adv && aim != 32
                    if (fp == null) k = PriorRule.decide(x, y, st, printedOf(x, y), if (adv) advPrior(aim, x, y) else prior, dtm, cands, sys.rule)
                    else {
                        // the comma and period keys get the prior the app gives them without a model reading: the n-gram word end, floored
                        val pr = PunctuationPrior.apply(if (adv) advPrior(aim, x, y) else prior, ts.isEmpty(), null)
                        val field = if (adv) fieldFor(sys, pr, fp) else if (inMode && sys.urlScale != null) urlFieldCache.getOrPut(prior) { fieldFor(sys, pr, fp.withGamma(fp.gamma * sys.urlScale)) } else fieldCache.getOrPut(if (sys.zero) zeroKey else prior) { fieldFor(sys, pr, fp) }
                        k = field.decide(x, y, printedOf(x, y).code)
                        if (modesSim != null && !adv && !sys.zero) modeTap = modeFields.getOrPut(prior) { Array(modesSim.params.size) { fieldFor(sys, pr, modesSim.params[it]) } }
                        if (dumpOut != null && !adv) {
                            val pc = printedOf(x, y)
                            val sb = StringBuilder(128)
                            sb.append("t ").append(s).append(' ').append(tokSeqs[s]).append(' ').append(aim).append(' ').append(k).append(' ').append(pc.code).append(' ')
                            val cs = if (sys.punct) candsP else candsN
                            var mlp = Double.NEGATIVE_INFINITY
                            for (c in cs) if (field.isCandidate(c)) mlp = maxOf(mlp, ln(maxOf(pr.prob(c), 1e-4)))
                            sb.append(if (PriorRule.inCore(x, y, pc, geometry.pitch, 0.5)) 1 else 0).append(' ').append(f3(mlp)).append(' ')
                            var bl = Double.NEGATIVE_INFINITY
                            for (c in cs) if (field.isCandidate(c) && (c == pc.code || PriorRule.near(geometry, c, x, y, fp.reach))) bl = maxOf(bl, field.logTouch(c, x, y))
                            var first = true
                            for (c in cs) {
                                if (!field.isCandidate(c) || !(c == pc.code || PriorRule.near(geometry, c, x, y, fp.reach))) continue
                                val lt = field.logTouch(c, x, y)
                                if (lt < bl - 12.0) continue
                                if (!first) sb.append(',')
                                first = false
                                sb.append(c).append(':').append(f3(lt)).append(':').append(f3(ln(maxOf(pr.prob(c), 1e-4))))
                            }
                            dumpOut.println(sb)
                        }
                        if (sys.cmp) {
                            compare(m, sys, x, y, pr, field, "")
                            // one uniform point of the letter rows and the space bar's row under the same prior: the area view of the differences
                            val ux = rnd2.nextDouble() * geometry.widthPx; val uy = areaTop + rnd2.nextDouble() * (areaBottom - areaTop)
                            compare(m, sys, ux, uy, pr, field, "_area")
                        }
                    }
                    if (adv) {
                        // where the tap landed: distance from the aimed key's center in pitches
                        val ak = geometry.byCode[aim]!!
                        val dist = Math.hypot(x - ak.cx, y - ak.cy) / geometry.pitch
                        val bin = if (dist < 0.2) "0" else if (dist < 0.35) "1" else "2"
                        m.add("adv_taps_$bin"); if (k != aim) m.add("adv_wrong_$bin")
                        if (st == aim && k != aim) m.add("adv_flip_bad_$bin")
                    }
                    if (k == ','.code || k == '.'.code) m.add("to_punct")
                }
                val isOol = wi >= 0 && ool[wi]
                val sfx = if (wi < 0) "" else if (isOol) "_ool" else "_lex"
                if (aim != 32 && !isOol) {
                    // word starts (where the n-gram knows least) and words after the first (where the model has a prior)
                    if (pos == 0) { m.add("taps_first_lex"); if (k != aim) m.add("wrong_first_lex"); if (k != st) { if (st == aim) m.add("flip_bad_first_lex") else if (k == aim) m.add("flip_good_first_lex") } }
                    if (wi >= 1) { m.add("taps_ctx_lex"); if (k != aim) m.add("wrong_ctx_lex") }
                }
                if (aim == 32) {
                    m.add("taps_space")
                    if (k != 32) { m.add("space_lost"); spLostW[lastWi] = true; if (lastWi + 1 < sent.size) spLostW[lastWi + 1] = true }
                    if (y < barTop) m.add("sp_above")
                    if (k != st) { m.add("flips"); if (st == 32) m.add("flip_bad_space") else if (k == 32) m.add("flip_good_space") }
                } else {
                    m.add("taps$sfx")
                    if (modeFlags.isNotEmpty()) {
                        val pre = if (inMode) "u" else "o"
                        m.add(pre + "_taps" + sfx); if (k != aim) m.add(pre + "_wrong" + sfx)
                        if (pos == 0) { m.add(pre + "_first_taps"); if (k != aim) m.add(pre + "_first_wrong") }
                        if (k != st) { if (st == aim) m.add(pre + "_flip_bad") else if (k == aim) m.add(pre + "_flip_good") }
                    }
                    if (k != aim) { m.add("wrong$sfx"); wordOk[wi] = false }
                    if (k == 32) { m.add("to_space$sfx"); toSpaceW[wi] = true }
                    if (k != st) { m.add("flips"); if (st == aim) m.add("flip_bad$sfx") else if (k == aim) m.add("flip_good$sfx") }
                    if (ts.isEmpty() && k != st) m.add("flips_first")
                }
                if (k == 32) flush(x, y) else if (k in 'a'.code..'z'.code || k in '0'.code..'9'.code) {
                    tx += x; ty += y; ts.append(k.toChar())
                    modeTap?.let { fs -> modesSim?.tap(x, y, printedOf(x, y), geometry.pitch, aim, k, fs) }
                }
                modeTap = null
            }
            flush()
            // words: end to end (the decoder's output) and literal (the keys as decided), aligned to the intended words
            val okE = alignOk(sent, out); val okL = alignOk(sent, lit)
            for (w in sent.indices) {
                val sx = if (ool[w]) "_ool" else "_lex"
                m.add("words$sx")
                if (!okE[w]) m.add("e2e_wrong$sx")
                if (!okL[w]) m.add("lit_wrong$sx")
                if (!wordOk[w]) m.add("word_tap_wrong$sx")
                if (toSpaceW[w]) { m.add("w_tospace"); if (!okE[w]) m.add("e2e_tospace") }
                if (spLostW[w]) { m.add("w_splost"); if (!okE[w]) m.add("e2e_splost") }
                if (!toSpaceW[w] && !spLostW[w]) { m.add("w_clean"); if (!okE[w]) m.add("e2e_clean") }
            }
        }
        wordsDone += sent.size
        if (System.nanoTime() - lastStatus > 5e9) { lastStatus = System.nanoTime(); status("keyprior words $wordsDone/${text.sentences.sumOf { it.size }} seed $seed") }
    }
    dumpOut?.close()
    times.sort()
    if (times.isNotEmpty()) println("TIME\tcalls=${times.size}\tmean_us=%.1f\tp50_us=%.1f\tp95_us=%.1f\tp99_us=%.1f".format(times.average() / 1e3, times[times.size / 2] / 1e3, times[times.size * 95 / 100] / 1e3, times[times.size * 99 / 100] / 1e3))
    mixTimes.sort()
    if (mixTimes.isNotEmpty()) println("TIMEMIX\tcalls=${mixTimes.size}\tmean_us=%.2f\tp50_us=%.2f\tp95_us=%.2f\tp99_us=%.2f".format(mixTimes.average() / 1e3, mixTimes[mixTimes.size / 2] / 1e3, mixTimes[mixTimes.size * 95 / 100] / 1e3, mixTimes[mixTimes.size * 99 / 100] / 1e3))
    if (modelMetrics.v.isNotEmpty()) println("MODEL\t" + modelMetrics.v.entries.joinToString(";") { "${it.key}=${it.value}" })
    modesSim?.report()?.forEach { println(it) }
    for ((s, sys) in systems.withIndex()) println("RESULT\t${sys.label}\t" + metrics[s].v.entries.joinToString(";") { "${it.key}=${it.value}" })
}

/** Which intended words come out exactly, under a word-level edit-distance alignment of [got] to [want]. */
fun alignOk(want: List<String>, got: List<String>): BooleanArray {
    val n = want.size; val m = got.size
    val d = Array(n + 1) { IntArray(m + 1) }
    for (i in 0..n) d[i][0] = i
    for (j in 0..m) d[0][j] = j
    for (i in 1..n) for (j in 1..m) d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + if (want[i - 1] == got[j - 1]) 0 else 1)
    val ok = BooleanArray(n)
    var i = n; var j = m
    while (i > 0 && j > 0) {
        if (want[i - 1] == got[j - 1] && d[i][j] == d[i - 1][j - 1]) { ok[i - 1] = true; i--; j-- }
        else if (d[i][j] == d[i - 1][j - 1] + 1) { i--; j-- }
        else if (d[i][j] == d[i - 1][j] + 1) i-- else j--
    }
    return ok
}

/**
 * `EvalMain keyprior-merge [base=LABEL] FILE...`: per system, rates per 1000 taps / per 100 words as the mean over the shard files, with the
 * standard error over shards; the difference to [base] (default "edge") with its paired standard error (same taps in every system).
 */
fun keyPriorMerge(args: List<String>) {
    val base = args.firstOrNull { it.startsWith("base=") }?.substringAfter('=') ?: "edge"
    val files = args.filter { !it.startsWith("base=") }
    val shards = files.map { f ->
        val m = LinkedHashMap<String, Metrics>()
        File(f).forEachLine { l -> if (l.startsWith("RESULT\t")) { val t = l.split('\t'); val mm = Metrics(); for (kv in t[2].split(';')) { val (k, v) = kv.split('='); mm.add(k, v.toDouble()) }; m[t[1]] = mm } }
        m
    }.filter { it.isNotEmpty() }
    if (shards.isEmpty()) return
    val labels = shards[0].keys.toList()
    // name, numerator, denominator(s), scale
    val rates = listOf(
        Triple("wrong/1000 lex", "wrong_lex", listOf("taps_lex")), Triple("wrong/1000 ool", "wrong_ool", listOf("taps_ool")),
        Triple("flipbad/1000", "flip_bad_lex+flip_bad_ool", listOf("taps_lex", "taps_ool")), Triple("flipbad/1000 ool", "flip_bad_ool", listOf("taps_ool")),
        Triple("flipgood/1000", "flip_good_lex+flip_good_ool", listOf("taps_lex", "taps_ool")),
        Triple("spacelost/1000sp", "space_lost", listOf("taps_space")), Triple("tospace/1000", "to_space_lex+to_space_ool", listOf("taps_lex", "taps_ool")),
        Triple("wrong/1000 first", "wrong_first_lex", listOf("taps_first_lex")), Triple("flipbad/1000 first", "flip_bad_first_lex", listOf("taps_first_lex")),
        Triple("wrong/1000 ctx", "wrong_ctx_lex", listOf("taps_ctx_lex")),
        Triple("wrong/100w", "wrong_lex+wrong_ool", listOf("words_lex", "words_ool")),
        Triple("oolword_tap_wrong%", "word_tap_wrong_ool", listOf("words_ool")),
        Triple("lit_wrong% lex", "lit_wrong_lex", listOf("words_lex")), Triple("lit_wrong% ool", "lit_wrong_ool", listOf("words_ool")),
        Triple("e2e_wrong% lex", "e2e_wrong_lex", listOf("words_lex")), Triple("e2e_wrong% ool", "e2e_wrong_ool", listOf("words_ool")),
        Triple("e2e_wrong% all", "e2e_wrong_lex+e2e_wrong_ool", listOf("words_lex", "words_ool")),
        // the space edge: words hit by a letter read as Space / by a lost Space, and how many of them end wrong; the joins; Space taps above the printed edge
        Triple("w_tospace/1000w", "w_tospace", listOf("words_lex", "words_ool")), Triple("e2e% of tospace w", "e2e_tospace", listOf("w_tospace")),
        Triple("w_splost/1000w", "w_splost", listOf("words_lex", "words_ool")), Triple("e2e% of splost w", "e2e_splost", listOf("w_splost")),
        Triple("e2e% clean w", "e2e_clean", listOf("w_clean")),
        Triple("e2e_tospace/1000w", "e2e_tospace", listOf("words_lex", "words_ool")), Triple("e2e_splost/1000w", "e2e_splost", listOf("words_lex", "words_ool")),
        Triple("joins/1000w", "joins", listOf("words_lex", "words_ool")), Triple("ends/1000w", "ends", listOf("words_lex", "words_ool")),
        Triple("spabove/1000sp", "sp_above", listOf("taps_space")))
    fun value(m: Metrics, num: String, den: List<String>, name: String): Double {
        val n = num.split('+').sumOf { m[it] }; val d = den.sumOf { m[it] }
        val sc = if (name.contains("/1000")) 1000.0 else 100.0
        return if (d > 0) sc * n / d else Double.NaN
    }
    fun meanSe(xs: List<Double>): Pair<Double, Double> {
        val v = xs.filter { !it.isNaN() }; if (v.isEmpty()) return Double.NaN to Double.NaN
        val mu = v.average(); val sd = if (v.size > 1) sqrt(v.sumOf { (it - mu) * (it - mu) } / (v.size - 1)) else Double.NaN
        return mu to sd / sqrt(v.size.toDouble())
    }
    println("shards=${shards.size} taps/shard~%.0f words/shard~%.0f".format(shards.map { (it[labels[0]]!!["taps_lex"] + it[labels[0]]!!["taps_ool"]) }.average(), shards.map { it[labels[0]]!!["words_lex"] + it[labels[0]]!!["words_ool"] }.average()))
    println("system\t" + rates.joinToString("\t") { it.first })
    for (lab in labels) {
        val cells = rates.map { (name, num, den) ->
            val (mu, se) = meanSe(shards.map { value(it[lab]!!, num, den, name) })
            val dd = if (lab != base && shards.all { it.containsKey(base) }) meanSe(shards.map { value(it[lab]!!, num, den, name) - value(it[base]!!, num, den, name) }) else null
            "%.2f±%.2f".format(mu, se) + (dd?.let { " (%+.2f±%.2f)".format(it.first, it.second) } ?: "")
        }
        println(lab + "\t" + cells.joinToString("\t"))
    }
    // the single decision function's extra counters (systems with field= and cmp=1 / adv=1): rates over the summed counts of all shards
    val extra = listOf("to_punct" to listOf("taps_lex", "taps_ool", "taps_space"))
    for (lab in labels) {
        val tot = Metrics(); for (sh in shards) for ((k, v) in sh[lab]!!.v) tot.add(k, v)
        val parts = ArrayList<String>()
        for ((num, den) in extra) { val d = den.sumOf { tot[it] }; if (tot[num] > 0 && d > 0) parts += "$num/1000=%.2f".format(1000 * tot[num] / d) }
        for (sfx in listOf("", "_area")) if (tot["cmp_n$sfx"] > 0) {
            val n = tot["cmp_n$sfx"]; val df = tot["cmp_differ$sfx"]
            parts += "cmp$sfx differ=%.3f%%".format(100 * df / n) + listOf("seam", "spaceedge", "punct", "border", "core", "other").joinToString("") { w ->
                " $w=%.1f%%".format(if (df > 0) 100 * tot["cmp_$w$sfx"] / df else 0.0) }
        }
        for (b in listOf("0", "1", "2")) if (tot["adv_taps_$b"] > 0) parts += "adv_d$b wrong/1000=%.1f flipbad/1000=%.1f (n=%.0f)".format(1000 * tot["adv_wrong_$b"] / tot["adv_taps_$b"], 1000 * tot["adv_flip_bad_$b"] / tot["adv_taps_$b"], tot["adv_taps_$b"])
        if (parts.isNotEmpty()) println("EXTRA\t$lab\t" + parts.joinToString("; "))
    }
    // cost of the prior by taps so far (first system with a prior)
    val withPrior = labels.firstOrNull { l -> shards[0][l]!!.v.keys.any { it.startsWith("prior_len_") } }
    if (withPrior != null) println("prior_us_by_len\t" + (0..8).joinToString(" ") { k -> val n = shards.sumOf { it[withPrior]!!["prior_len_$k"] }; val t = shards.sumOf { it[withPrior]!!["prior_ns_$k"] }; "$k:%.0f".format(if (n > 0) t / n / 1e3 else Double.NaN) })
}
