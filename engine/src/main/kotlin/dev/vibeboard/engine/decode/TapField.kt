// SPDX-License-Identifier: GPL-3.0-only
package dev.vibeboard.engine.decode

import kotlin.math.abs
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** How the tap decision uses the context (the "Key targets" setting). */
enum class TapMode {
    /** the printed cells (or the personal hit regions): no context */
    OFF,
    /** the single decision function with the protected core and the cap as limits on its prior term */
    PROTECTED,
    /** the single decision function without core and cap (a sure key may cover its neighbors); the space bar's floor stays; beyond one pitch a smooth penalty ([TapFieldParams.softReach]) */
    FREE,
    /** between the two: the context lead capped at [TapFieldParams.BALANCED_CAP] nats (6) and the central 40 % of a key decided without context (stored "balanced"; last in the enum so that no stored ordinal moves) */
    BALANCED;

    /** the stored value of the setting */
    val pref: String get() = name.lowercase()

    companion object {
        fun of(s: String?): TapMode? = entries.firstOrNull { it.pref == s }
    }
}

/**
 * The parameters of [TapField]. [gamma]: the exponent of the next-key probability. [capNats]: the prior term of a key is never more than this many nats
 * below that of the most likely candidate (Protected 3, Balanced 5; infinite: no limit). [core]: inside this central fraction of the printed key's cell
 * ([PriorRule.inCore]) no other key's prior term may exceed the printed key's (Protected 0.5, Balanced 0.4; 0: no core). [reach]: only the printed key and keys whose cell
 * lies within this many letter pitches of the touch can be chosen. [minProb]: every candidate's probability is floored at this inside the prior term.
 * [spaceFloor]: the space bar's probability is floored at this inside the prior term (Free: the bar can never vanish). [minSigma], [maxSigma]: the range
 * (letter pitches) of the shared touch width. Generic values, not fitted to anyone's typing.
 */
class TapFieldParams(
    val gamma: Double = 0.5,
    val capNats: Double = Double.POSITIVE_INFINITY,
    val core: Double = 0.0,
    val reach: Double = 1.0,
    val minProb: Double = 1e-4,
    val spaceFloor: Double = 0.0,
    val minSigma: Double = 0.15,
    val maxSigma: Double = 0.35,
    /** a key past a function key (its cell meets the printed one only across a corner a function key completes) cannot take a touch (an experiment: off) */
    val walls: Boolean = false,
    /** the vertical touch width is kept within this factor of the horizontal one (a guard: equal key shapes, bounded anisotropy) */
    val maxAxisRatio: Double = 1.5,
    /**
     * 0: a key whose cell is farther than [reach] pitches from the touch cannot take it (a hard cut). Above 0: such a key pays (d - reach)^2 / (2 softReach^2)
     * nats (d: the touch's distance to its cell, pitches) and is left out only beyond [SOFT_MAX] nats. The hard cut left slivers of a third key where it ran
     * across the region of a sure key (Free).
     */
    val softReach: Double = 0.0,
    /**
     * 0: [core] as a hard box. Above 0: a smooth core instead: inside the printed key's cell another key's lead in the context term over the printed key is
     * multiplied by w(u), u = ((2dx/w)^4 + (2dy/h)^4)^(1/4) (1 on the cell's edge midpoints, above 1 toward its corners), w = 0 for u <= taper, rising as a
     * smoothstep to 1 at u = [taperEnd]: the middle keeps the decision without context, and the rule is continuous within and across cells (no steps in the borders).
     */
    val taper: Double = 0.0,
    /** where the smooth core reaches its full weight (u; at most 1, on the cell's edge midpoints) */
    val taperEnd: Double = 1.0,
    /**
     * The touch term's tail (the option "Touch term with a tail", off by default; docs/engine-decoder.md "A touch term with a tail"). 0: one Gaussian per
     * key with the shared widths (the function before). Above 0: a key's touch term is the mixture of a narrow Gaussian (weight 1 - [tailWeight]) and a
     * wide one (weight [tailWeight], variance [tailScale] times the shared one), the narrow variance chosen so that the mixture keeps the shared variance
     * (the touch model's parametrization, [TouchModel.tailWeight] / [TouchModel.tailScale]). At most [MAX_TAIL_WEIGHT].
     */
    val tailWeight: Double = 0.0,
    val tailScale: Double = TOUCH_TAIL_SCALE,
    /**
     * The number row by touch alone. The key prior knows nothing reliable about digits: they enter it only through the flat share of an unknown word
     * ([KeyPriorParams.flatDigits]), which sits at the floor whenever the language source is confident, e.g. at the start of a field. With this on, a
     * touch whose touch-best eligible key is a digit goes to that digit, and any other touch is decided among the keys that are not digits, with the
     * context term and the mode's limits as before: the borders between the number row and every other key are those of the decision without context
     * (the learned centers included), and the context moves area only among the other keys. Off: digits take part in the context term at their floor,
     * and a confident prior for the top letter row takes their cells down to the core (the state of 0.3.1-rc2; docs section "The number row by touch").
     */
    val digitsByTouch: Boolean = false,
    /**
     * With [digitsByTouch]: the most a key that is not a digit may gain over the digits through the context term in that choice (nats; its context term
     * less the digits', clamped to [0, this]: a digit never gains area through the context). 0: the touch term alone. The choice among the other keys
     * keeps the full context term.
     */
    val digitLead: Double = 0.0,
    /** at a word start (no tap of the word yet), Balanced's cap and, if the mode has no core, Balanced's smooth core (Free: on; see [TapField]) */
    val restLimits: Boolean = false,
    /**
     * Comma and period decided by touch, as the number row is (2026-12-01; docs section "Comma and period by touch"). With this on, a touch whose touch-best eligible key among
     * the digits, comma and period is one of them goes to it, and any other touch is decided among the remaining keys (letters, the space bar) as before; the context
     * may not turn a touch into a comma or a period, and the space bar or a letter that gains over a comma or period through the context gains at most
     * [digitLead] nats (its context term less that mark's own, clamped to [0, digitLead]). The borders of the two keys with the bar, with the letters above and with the bottom
     * row's function keys are those of the decision without context (the learned centers included) moved by at most that lead: the language source puts about 84 % on the
     * bar after a word and 4-6 % on the marks (it knows no punctuation), so a lead of 3 nats at a high context weight cut the marks to a sliver on the bar's side.
     * Needs [digitLead] above 0 to give the context any say; 0: the touch term alone. Off: comma and period take part in the context like letters (0.3.2-dev10 and before).
     */
    val punctByTouch: Boolean = false,
    /**
     * With [punctByTouch]: the space bar can never take a touch inside the printed cell of comma or period (the cell with the learned centers' shift, as the decision uses it),
     * whatever the context (the user's rule of 2026-12-01, docs section "The space bar and the marks"). The language source puts about 84 % on the bar after a word and 4-6 % on
     * the marks, so with the context's nudge (up to [digitLead] nats) the bar took the inner third of the marks' cells. With this, a touch inside such a cell that the decision of
     * 0.3.2-dev11 gave to the bar goes to that mark; every touch that decision gave to another key is decided exactly as before (the letters above and the function keys keep
     * their borders with the marks, the bounded lead included), and so are the bar's own cell, its borders with the letters, its learned top edge and everything outside the
     * two cells. Off: the decision of 0.3.2-dev11.
     */
    val barOffMarks: Boolean = false,
    /**
     * With [punctByTouch] and a key prior that carries the language model's word-end odds ([KeyPrior.modelMarks]): the most (nats) a mark may LEAD the keys beside it through
     * the context. A key that is not decided by touch gains over a mark at most [digitLead] and at least minus the mark's allowance: allowance = ln(p / (1 - p)) of the
     * model's probability p of that mark, 0 where p is at most one half, at most this value (docs section "Comma and period odds from the language model"). 0: marks never lead
     * (the rule of 0.3.2-dev16, the bundled odds' rule); a prior without model odds never gives an allowance either.
     */
    val markLead: Double = 0.0,
    /**
     * With [punctByTouch] and a context (a key prior): the least (nats) that comma and period may LEAD the keys beside them through the context, whatever the prior is (the user's
     * decision of 2026-12-01, docs section "Comma and period can grow when likely"). The allowance of a mark is the larger of this and the model odds' own ([markLead]). A key that is
     * not decided by touch gains over a mark at most [digitLead] and at least minus the allowance, so a mark the context finds likelier than the letter beside it by up to this many
     * nats takes the touches near their shared border; a letter the context favors over the mark keeps the border it has (the lead only moves a border towards the mark). 0: marks never
     * lead (the rule of 0.3.2-dev31). With no context (no prior) nothing changes either way; with [digitLead] 0 (the touch term alone) the allowance is not used.
     */
    val markAllowance: Double = 0.0,
    /**
     * With [punctByTouch] and a context (a key prior): the base-rate lead inside the group {space bar, comma, period} (docs section "The base-rate rule for comma and period odds"). The space
     * bar's context lead over a mark (in the choice among the keys decided by touch) is gamma [ (ln P(bar) - ln B(bar)) - (ln P(mark) - ln B(mark)) ] clamped to [minus this, plus this] nats,
     * P the prior (the language model's word-end odds when the switch "Comma and period odds from the language model" is on and the answer is there, else the bundled odds) and B the
     * base share of the key at that kind of position ([BASE_START] at a word start, [BASE_INSIDE] after a letter), so a key is judged by how much likelier the context finds it than it
     * usually is, not by its raw share (the bar's is 20 times the comma's). No threshold on any probability. Replaces, for the bar against a mark, the clamp to [minus the mark's allowance, digitLead];
     * every other pair (a letter, a digit, a function key against a mark; the marks among themselves) is decided as before. 0: off.
     */
    val groupLead: Double = 0.0,
    /**
     * No slivers (docs section "No slivers in Free"). Where the context is sure of the keys beside a key, the borders slide into its cell (about 6 px a nat) and a neighbor's slip share covers its center
     * from about 4 nats on; the key is left a strip a few millimeters wide, or a crumb (two nearly parallel lines on the screen), that nobody can hit; Free has neither a cap nor a core, so nothing stopped it.
     * With this above 0 (key pitches) a letter that does not win at its own center or whose region is narrower than this along the row or across it is covered by its neighbors completely, as a key the
     * context is more sure of is anyway: the strip goes to them and nothing else moves. Only without a core and without a smooth core (Free, not at rest). 0: off (the decision before 0.4.2-dev240).
     */
    val sliverMin: Double = 0.0,
) {
    /** whether the touch term has the tail */
    val tail: Boolean get() = tailWeight > 0.0

    /** these parameters with the touch term's tail ([TOUCH_TAIL_WEIGHT] x [TOUCH_TAIL_SCALE]) on or off, everything else the same */
    fun withTail(on: Boolean): TapFieldParams = if (on == tail) this else TapFieldParams(gamma, capNats, core, reach, minProb, spaceFloor, minSigma, maxSigma, walls,
        maxAxisRatio, softReach, taper, taperEnd, if (on) TOUCH_TAIL_WEIGHT else 0.0, TOUCH_TAIL_SCALE, digitsByTouch, digitLead, restLimits, punctByTouch, barOffMarks, markLead, markAllowance, groupLead, sliverMin)
    /** these parameters with the context lead capped at [c] nats, everything else the same (the comparison of key-target modes compares Balanced's cap at 5 and at 6 on the same taps) */
    fun withCap(c: Double): TapFieldParams = if (c == capNats) this else TapFieldParams(gamma, c, core, reach, minProb, spaceFloor, minSigma, maxSigma, walls,
        maxAxisRatio, softReach, taper, taperEnd, tailWeight, tailScale, digitsByTouch, digitLead, restLimits, punctByTouch, barOffMarks, markLead, markAllowance, groupLead, sliverMin)
    /** these parameters with [TapFieldParams.digitsByTouch] [on] or off, everything else the same (the comparison with the rule before) */
    fun withDigitsByTouch(on: Boolean): TapFieldParams = if (on == digitsByTouch) this else TapFieldParams(gamma, capNats, core, reach, minProb, spaceFloor, minSigma, maxSigma, walls,
        maxAxisRatio, softReach, taper, taperEnd, tailWeight, tailScale, on, digitLead, restLimits, punctByTouch, barOffMarks, markLead, markAllowance, groupLead, sliverMin)
    /** these parameters with [TapFieldParams.restLimits] [on] or off, everything else the same (the comparison with the rule before) */
    fun withRestLimits(on: Boolean): TapFieldParams = if (on == restLimits) this else TapFieldParams(gamma, capNats, core, reach, minProb, spaceFloor, minSigma, maxSigma, walls,
        maxAxisRatio, softReach, taper, taperEnd, tailWeight, tailScale, digitsByTouch, digitLead, on, punctByTouch, barOffMarks, markLead, markAllowance, groupLead, sliverMin)
    /** these parameters with the context weight [g], everything else the same ("Trust taps more in acronyms" multiplies it, [AcronymLike.CONTEXT_FACTOR]) */
    fun withGamma(g: Double): TapFieldParams = if (g == gamma) this else TapFieldParams(g, capNats, core, reach, minProb, spaceFloor, minSigma, maxSigma, walls,
        maxAxisRatio, softReach, taper, taperEnd, tailWeight, tailScale, digitsByTouch, digitLead, restLimits, punctByTouch, barOffMarks, markLead, markAllowance, groupLead, sliverMin)
    /** these parameters with the mark lead [l] of [markLead], everything else the same */
    fun withMarkLead(l: Double): TapFieldParams = if (l == markLead) this else TapFieldParams(gamma, capNats, core, reach, minProb, spaceFloor, minSigma, maxSigma, walls,
        maxAxisRatio, softReach, taper, taperEnd, tailWeight, tailScale, digitsByTouch, digitLead, restLimits, punctByTouch, barOffMarks, l, markAllowance, groupLead, sliverMin)
    /** these parameters with the group lead [l] of [groupLead], everything else the same */
    fun withGroupLead(l: Double): TapFieldParams = if (l == groupLead) this else TapFieldParams(gamma, capNats, core, reach, minProb, spaceFloor, minSigma, maxSigma, walls,
        maxAxisRatio, softReach, taper, taperEnd, tailWeight, tailScale, digitsByTouch, digitLead, restLimits, punctByTouch, barOffMarks, markLead, markAllowance, l, sliverMin)
    /** these parameters with the mark allowance [a] of [markAllowance], everything else the same */
    fun withMarkAllowance(a: Double): TapFieldParams = if (a == markAllowance) this else TapFieldParams(gamma, capNats, core, reach, minProb, spaceFloor, minSigma, maxSigma, walls,
        maxAxisRatio, softReach, taper, taperEnd, tailWeight, tailScale, digitsByTouch, digitLead, restLimits, punctByTouch, barOffMarks, markLead, a, groupLead, sliverMin)
    /** these parameters with the lead [l] of [digitLead], everything else the same */
    fun withDigitLead(l: Double): TapFieldParams = if (l == digitLead) this else TapFieldParams(gamma, capNats, core, reach, minProb, spaceFloor, minSigma, maxSigma, walls,
        maxAxisRatio, softReach, taper, taperEnd, tailWeight, tailScale, digitsByTouch, l, restLimits, punctByTouch, barOffMarks, markLead, markAllowance, groupLead, sliverMin)
    /** these parameters with [TapFieldParams.punctByTouch] [on] or off, everything else the same (the comparison with the rule before) */
    fun withPunctByTouch(on: Boolean): TapFieldParams = if (on == punctByTouch) this else TapFieldParams(gamma, capNats, core, reach, minProb, spaceFloor, minSigma, maxSigma, walls,
        maxAxisRatio, softReach, taper, taperEnd, tailWeight, tailScale, digitsByTouch, digitLead, restLimits, on, on, markLead, markAllowance, groupLead, sliverMin)

    /** these parameters with [TapFieldParams.barOffMarks] [on] or off, everything else the same (the comparison with the decision before) */
    fun withBarOffMarks(on: Boolean): TapFieldParams = if (on == barOffMarks) this else TapFieldParams(gamma, capNats, core, reach, minProb, spaceFloor, minSigma, maxSigma, walls,
        maxAxisRatio, softReach, taper, taperEnd, tailWeight, tailScale, digitsByTouch, digitLead, restLimits, punctByTouch, on, markLead, markAllowance, groupLead, sliverMin)

    /** these parameters with the sliver width [w] of [sliverMin], everything else the same (the comparison with the decision before, tests) */
    fun withSliverMin(w: Double): TapFieldParams = if (w == sliverMin) this else TapFieldParams(gamma, capNats, core, reach, minProb, spaceFloor, minSigma, maxSigma, walls,
        maxAxisRatio, softReach, taper, taperEnd, tailWeight, tailScale, digitsByTouch, digitLead, restLimits, punctByTouch, barOffMarks, markLead, markAllowance, groupLead, w)

    companion object {
        /** the operating point of "Protected": today's limits (gamma 0.5, cap 3 nats, core 0.5, reach 1) */
        fun protected(gamma: Double = 0.5, digitsByTouch: Boolean = DIGITS_BY_TOUCH, punctByTouch: Boolean = PUNCT_BY_TOUCH) = TapFieldParams(gamma = gamma, capNats = 3.0, core = 0.5, reach = 1.0, digitsByTouch = digitsByTouch, digitLead = DIGIT_LEAD, punctByTouch = punctByTouch, barOffMarks = punctByTouch && BAR_OFF_MARKS, markAllowance = if (punctByTouch && MARK_CONTEXT_LEAD) MARK_ALLOWANCE else 0.0)
        /** the operating point of "Free": no core, no cap, the space bar floored at 2 %, the reach smooth beyond one pitch ([FREE_SOFT_REACH]) */
        fun free(gamma: Double = 0.5, digitsByTouch: Boolean = DIGITS_BY_TOUCH, restLimits: Boolean = FREE_REST_LIMITS, punctByTouch: Boolean = PUNCT_BY_TOUCH) = TapFieldParams(gamma = gamma, reach = 1.0, spaceFloor = 0.02, softReach = FREE_SOFT_REACH, sliverMin = FREE_SLIVER_MIN, digitsByTouch = digitsByTouch, digitLead = DIGIT_LEAD, restLimits = restLimits, punctByTouch = punctByTouch, barOffMarks = punctByTouch && BAR_OFF_MARKS, markAllowance = if (punctByTouch && MARK_CONTEXT_LEAD) MARK_ALLOWANCE else 0.0)
        /**
         * The operating point of "Balanced": reach 1; the space bar's probability floored at 2 %; the context term's lead capped at [BALANCED_CAP] nats; and a
         * small core, [BALANCED_CORE]: a tap within the central 40 % of a printed key's width and height (0.2 key widths from its center) never leaves that
         * key for the context. Without the two limits, a context weight above about 0.65 let a confidently predicted key take whole neighbors (up to the
         * hard one-pitch reach, leaving slivers where it cut): the slip tail holds the touch evidence of a clean hit to about 5-6 nats, while the context
         * term opened gamma x ln 10^4 (9.2 nats at gamma 1, 18 at 2). Section "Free keeps every key's middle" of docs/engine-decoder.md.
         */
        fun balanced(gamma: Double = 0.5, digitsByTouch: Boolean = DIGITS_BY_TOUCH, punctByTouch: Boolean = PUNCT_BY_TOUCH) = TapFieldParams(gamma = gamma, capNats = BALANCED_CAP, reach = 1.0, spaceFloor = 0.02, taper = BALANCED_CORE, taperEnd = BALANCED_TAPER_END, digitsByTouch = digitsByTouch, digitLead = DIGIT_LEAD, punctByTouch = punctByTouch, barOffMarks = punctByTouch && BAR_OFF_MARKS, markAllowance = if (punctByTouch && MARK_CONTEXT_LEAD) MARK_ALLOWANCE else 0.0)
        /** Free with the hard one-pitch cut (builds before the smooth reach; tests and the simulation) */
        fun freeWithoutCore(gamma: Double = 0.5) = TapFieldParams(gamma = gamma, reach = 1.0, spaceFloor = 0.02)
        /** the central fraction of a printed key that Balanced keeps for that key (see [balanced]) */
        const val BALANCED_CORE = 0.4
        /** [TapFieldParams.digitsByTouch] in every mode with context: the number row is decided by touch alone (docs section "The number row by touch") */
        const val DIGITS_BY_TOUCH = true
        /** [TapFieldParams.digitLead] of the modes (nats) */
        const val DIGIT_LEAD = 2.0
        /** [TapFieldParams.punctByTouch] in every mode with context: comma and period are decided by touch like the number row (the user's decision of 2026-12-01, "for now"; docs section "Comma and period by touch"); the bound on the context is [DIGIT_LEAD] */
        const val PUNCT_BY_TOUCH = true
        /** [TapFieldParams.barOffMarks] with [PUNCT_BY_TOUCH]: the space bar never takes a touch inside the printed cell of comma or period (the user's rule of 2026-12-01; docs section "The space bar and the marks") */
        const val BAR_OFF_MARKS = true
        /** [TapFieldParams.markAllowance] in every mode with [PUNCT_BY_TOUCH]: comma and period may lead the keys beside them through the context (the user's decision of 2026-12-01; docs section "Comma and period can grow when likely") */
        const val MARK_CONTEXT_LEAD = true
        /** the allowance (nats) that [MARK_CONTEXT_LEAD] gives comma and period: the same as the others' lead over a mark, [DIGIT_LEAD] (measured at 1, 2, 3 and without a limit; 2 gains nearly all of it) */
        const val MARK_ALLOWANCE = 2.0
        /**
         * The base shares of the space bar, the comma and the period ([TapFieldParams.groupLead]): the share of each key among the keys typed at that kind of position in public typed text (1,500
         * sentences; docs section "The base-rate rule"). At a word start the corpus has none of them after a letter-less state, so the shares are the prior's own floors there.
         */
        const val BASE_START_SPACE = 0.02
        const val BASE_START_COMMA = 0.00959
        const val BASE_START_PERIOD = 0.00959
        const val BASE_INSIDE_SPACE = 0.19694
        const val BASE_INSIDE_COMMA = 0.00972
        const val BASE_INSIDE_PERIOD = 0.01722
        /** [TapFieldParams.restLimits] of Free */
        const val FREE_REST_LIMITS = true
        /** where Balanced's smooth core reaches the full (capped) context term: u = 0.6 (0.3 key widths from the center along an axis) */
        const val BALANCED_TAPER_END = 0.6
        /**
         * the largest lead of one key's context term over another's in Balanced (nats; about 400 to 1), at the evidence of a clean hit (see [balanced]):
         * 6 rather than 5 from the public-text simulation (a typist with the touch shape of public taps, How We Type: about 1.3 fewer wrong keys per
         * 1,000 taps at context weight 1; a moderate typist 0.6, a Gaussian one 0.1), with every key keeping its center and an area (FreeCoreTest, TapFieldTailTest; docs section 113)
         */
        const val BALANCED_CAP = 6.0
        /** Free's smooth reach (pitches): half a pitch past the one-pitch reach costs 2 nats, one pitch 8 */
        const val FREE_SOFT_REACH = 0.25
        /** Free's sliver guard ([sliverMin], key pitches): a letter whose region would be narrower than this has none (0.5 of a key, 3.2 mm on a phone: a region that holds no disk of a third of a key is always covered, one that holds a disk of this width never); docs section "No slivers in Free" */
        const val FREE_SLIVER_MIN = 0.5
        /** the context term of a letter given no region ([sliverMin]): far below any other score */
        const val SLIVER_DEAD = -1e4
        /** a letter is looked at by the sliver guard only if an adjacent letter leads it through the context by at least this many nats: a neighbor's slip share (1 to 1.5 %, 4.2 to 4.6 nats) starts to cover a key's center there, and the borders slide about 6 px a nat */
        const val SLIVER_DEFICIT = 2.5
        /** beyond this reach penalty (nats) a key is not looked at */
        const val SOFT_MAX = 40.0
        /**
         * The tail of the touch term ([TapFieldParams.tailWeight], [TapFieldParams.tailScale]): 4 % of the taps from a component whose variance is 4 times the
         * shared one (sd 2 times; the narrow part's sd then 0.94 times). Public tap data (How We Type, Jiang et al. CHI 2020: 30 people, one finger and two
         * thumbs, about 25,000 letter taps labeled by the target sentence, so the labels do not depend on any decision rule) have heavy tails (kurtosis 7
         * against 3) that a width depending on the time since the previous tap does not explain (0.0005 nats per tap); predicting the aimed key against its
         * touch-nearest neighbor (base rates as the prior), the single Gaussian scores 0.148 nats per tap, this tail 0.095, the best fit (4 % x 8) 0.089 (held
         * out by person the best fit gains 0.059). The lighter scale is chosen for robustness and shape: in the public simulation it is better than the single
         * Gaussian, or within noise of it, for each of three simulated typists (heavy-tailed, Gaussian, moderate), where 4 % x 8 loses for the Gaussian typist, and it leaves Balanced's regions
         * in one piece in nearly every synthetic layout (docs/engine-decoder.md "A touch term with a tail").
         */
        const val TOUCH_TAIL_WEIGHT = 0.04
        const val TOUCH_TAIL_SCALE = 4.0
        /** the largest tail weight the function takes */
        const val MAX_TAIL_WEIGHT = 0.2
        fun of(mode: TapMode, gamma: Double = 0.5, tail: Boolean = false): TapFieldParams? = when (mode) {
            TapMode.OFF -> null
            TapMode.PROTECTED -> protected(gamma).withTail(tail)
            TapMode.FREE -> free(gamma).withTail(tail)
            TapMode.BALANCED -> balanced(gamma).withTail(tail)
        }
    }
}

/**
 * The single tap decision: for a touch at (x, y) whose printed cell is that of key P, the key k maximizing
 *
 *     log p(x | k) + T(k),     T(k) = gamma * ln P(k | context)   (with the limits of [TapFieldParams])
 *
 * among P and the candidate keys whose cell lies within [TapFieldParams.reach] pitches of the touch (with [TapFieldParams.walls], an experiment left off:
 * if that key lies past a function key (no shared border
 * with P's cell, and a function key among their common neighbors: m beside Backspace, l above Backspace), P keeps the touch). p(x | k) is a Gaussian (with the option [TapFieldParams.tailWeight]: a narrow and a wide Gaussian mixed, the same shared variance) with
 * the shared widths [sigmaP] across and [sigmaYP] up and down (letter pitches; the same for every key, the vertical one kept within
 * [TapFieldParams.maxAxisRatio] of the horizontal one) around the key's center moved by the user's learned offset; a key wider than a letter (the space
 * bar, a wide period) has its center stretched into a horizontal segment (its width minus one pitch), so that with no prior the border between two keys
 * of a row, or between two rows of equal height, is the printed border. Equal shapes make every border a straight line (a parabola between a letter and
 * the bar) that slides with the difference of the two keys' prior terms: the regions are convex pieces cut only by the neighborhood and
 * by the core.
 *
 * The space bar's learned top edge ([spaceEdge], px per letter above the bar, from the personal hit regions' statistics) is part of the bar's touch term:
 * on the printed center line of such a letter the bar's term gets the constant that puts the border between the bar and that letter, with no
 * prior, at the moved edge, and between those lines the constant is interpolated linearly (zero at the outer sides of the outermost columns), so that
 * every border with the bar stays a continuous line. So the same function, with the context term zero, gives the bar about the area the hit regions
 * give it, and with a prior the edge slides with the two keys' prior terms like every other border. Guards: at most 0.3 pitch up, never down, never
 * closer than a quarter pitch below the letter's learned center.
 *
 * Keys that are not candidates (Shift, Backspace, Enter, 123, emoji, any key of a non-letter layout) are never chosen and, with [decide], never lose area: a
 * touch in their printed cell stays theirs (with the option "Key targets over function keys" such a touch is decided by [decideFunction], or for the emoji key
 * by [decide] on the function [withKey] gives, in which it competes as a key in its own cell, docs section 215). Immutable; any thread.
 */
class TapField(
    val geometry: KeyboardGeometry,
    /** the candidates (letters, digits, the space bar, comma, period) */
    val codes: IntArray,
    /** the learned offset (px, x and y) of a candidate's center; null: none */
    centreOffset: (Int) -> DoubleArray?,
    sigmaP: Double,
    /** null: no prior (every term 0) */
    val prior: KeyPrior?,
    val params: TapFieldParams,
    /** the vertical touch width (letter pitches); by default [sigmaP]: one width for both axes */
    sigmaYP: Double = sigmaP,
    /** how far the space bar's top edge moves up into the column of a letter key above it (px; null or 0: the printed edge) */
    spaceEdge: ((Int) -> Double)? = null,
    /**
     * the touch model's slip share ([TouchModel.slip], section "Slips"): a letter's touch term is the mixture of its own Gaussian and, with this share,
     * its adjacent letters' Gaussians by [slipDirections] ([TouchModel.slipNeighbours]); kept at most [MAX_SLIP]. 0: the function before.
     */
    slip: Double = 0.0,
    slipDirections: DoubleArray = TouchModel.SLIP_DIRECTIONS,
    /**
     * function keys that compete as keys (docs section 215): code -> the probability that the next press is that key, in place of the prior's (which knows only
     * characters). Such a key is one more candidate, scored as a letter (touch term around its learned center, [centreOffset]; context term from this
     * probability, with the mode's cap; the core of a printed key), but it is never a key through which two others count as neighbors (the walls stay as
     * without it). Null: none.
     */
    val extraProb: Map<Int, Double>? = null,
) {
    /** the slip share in use (at most [MAX_SLIP]) */
    val slip: Double = slip.coerceIn(0.0, MAX_SLIP)

    private val made = arrayOf<Any?>(centreOffset, sigmaP, sigmaYP, spaceEdge, slipDirections)
    /** this function with another prior and everything else the same (a web-address field's function keys: the no-context function with a flat prior) */
    @Suppress("UNCHECKED_CAST")
    fun withPrior(p: KeyPrior?): TapField = TapField(geometry, codes, made[0] as (Int) -> DoubleArray?, made[1] as Double, p, params, made[2] as Double,
        made[3] as ((Int) -> Double)?, slip, made[4] as DoubleArray, extraProb)
    /**
     * this function with the function key [code] competing as a key (docs section 215): its probability [p] and its learned center offset ([ox], [oy] px); everything
     * else the same. A touch printed on that key is then decided by [decide] with [code] as the printed key; [decide] returns [code] where it keeps the touch.
     */
    @Suppress("UNCHECKED_CAST")
    fun withKey(code: Int, p: Double, ox: Double, oy: Double, cell: Key? = null): TapField {
        val off = made[0] as (Int) -> DoubleArray?
        val o = doubleArrayOf(ox, oy)
        // a key the geometry lacks (the app's decision geometry has letters, marks, space and a few edge keys) is added with its printed [cell]
        val g = if (geometry.byCode.containsKey(code) || cell == null) geometry else withCell(geometry, Key(code, cell.cx, cell.cy, cell.w, cell.h))
        return TapField(g, if (code in codes) codes else codes + code, { c -> if (c == code) o else off(c) }, made[1] as Double, prior, params, made[2] as Double,
            made[3] as ((Int) -> Double)?, slip, made[4] as DoubleArray, (extraProb ?: emptyMap()) + (code to p))
    }
    private val slipTo: Array<IntArray>
    private val slipLn: Array<DoubleArray>
    /** the largest ln of a slip neighbour's weight, per candidate (negative infinity: none): the first stage of [below] */
    private val slipMaxLn: DoubleArray
    private val lnStay: Double = ln(1 - this.slip)
    // the touch term's tail (TapFieldParams.tailWeight; 0: the single Gaussian): weights and variance factors of the narrow and the wide part
    private val tailW: Double = params.tailWeight.coerceIn(0.0, TapFieldParams.MAX_TAIL_WEIGHT)
    private val tailS: Double = max(1.0, params.tailScale)
    private val coreV: Double = if (tailW > 0) max(0.15, (1 - tailW * tailS) / (1 - tailW)) else 1.0
    private val lnCoreV = ln(coreV); private val lnTailS = ln(tailS)
    private val lnTailW = if (tailW > 0) ln(tailW) else Double.NEGATIVE_INFINITY
    /** ln of the narrow part's weight: for a key without slips and for one with them (the slip share comes out of the narrow part, as in TouchModel) */
    private val lnCoreW0 = ln(1 - tailW)
    private val lnCoreWSlip = ln(max(1e-12, 1 - tailW - this.slip))
    /** the horizontal touch width (letter pitches) */
    val sigma: Double = sigmaP.coerceIn(params.minSigma, params.maxSigma)
    /** the vertical touch width (letter pitches) */
    val sigmaY: Double = sigmaYP.coerceIn(params.minSigma, params.maxSigma).coerceIn(sigma / params.maxAxisRatio, sigma * params.maxAxisRatio)
    private val n = codes.size
    private val pitch = geometry.pitch
    private val keys = Array(n) { geometry.byCode[codes[it]] ?: error("no key ${codes[it]}") }
    private val x0 = DoubleArray(n); private val x1 = DoubleArray(n); private val yc = DoubleArray(n)
    /** which candidates are digits, and whether the number row is decided by touch alone ([TapFieldParams.digitsByTouch], with digits among the candidates) */
    private val isDigit = BooleanArray(n) { keys[it].isDigit }
    /** the function keys competing as keys ([extraProb]): candidates only where they are the printed key; elsewhere the touch goes to the best of the others (docs section 215) */
    private val isExtra = BooleanArray(n) { extraProb?.containsKey(codes[it]) == true }
    /** comma and period (the candidates by code) */
    private val isPunct = BooleanArray(n) { codes[it] == ','.code || codes[it] == '.'.code }
    /** the keys decided by touch ([TapFieldParams.digitsByTouch]: the digits; [TapFieldParams.punctByTouch]: comma and period) and whether there are any */
    private val apart = BooleanArray(n) { (params.digitsByTouch && isDigit[it]) || (params.punctByTouch && isPunct[it]) }
    private val digitsApart: Boolean = apart.any { it }
    /** the context term of the digits (all equal: their prior is the flat share; the largest if not), set with the terms */
    private var digitTerm = 0.0
    /** the context term an apart key is measured against: the digits'"'"' (all equal), a mark'"'"'s own */
    private val apartRef = DoubleArray(n)
    /** the allowance of each mark to lead (nats; [TapFieldParams.markLead]); 0 for every other key and without model odds */
    private val markAllow = DoubleArray(n)
    /** the group lead ([TapFieldParams.groupLead]) is in play: the cap, and ln B of each candidate (space, comma, period; 0 for the others) at this prior's kind of position */
    private val gOn: Boolean = params.groupLead > 0.0 && params.punctByTouch && params.digitLead > 0.0 && prior != null
    private val gCap: Double = params.groupLead
    private val gLnB = DoubleArray(n)
    /** the space bar's context lead over the mark [m] in the group (the base-rate correction of both keys' priors), before the clamp */
    private fun groupDiff(bar: Int, m: Int): Double = params.gamma * ((lnP[bar] - gLnB[bar]) - (lnP[m] - gLnB[m]))
    /** the context lead of the key [i] over the touch-best key [b] decided by touch (a mark or a digit); [ref] its context term */
    private fun leadOver(i: Int, b: Int, ref: Double): Double =
        if (gOn && i == spaceIdx && isPunct[b]) min(gCap, max(-gCap, groupDiff(i, b))) else min(params.digitLead, max(-markAllow[b], tdec[i] - ref))
    /**
     * At rest (a word start: the prior was computed from no tap of the word) with [TapFieldParams.restLimits], the mode borrows Balanced's limits: the
     * context lead capped at [TapFieldParams.BALANCED_CAP] and, when the mode has no core of its own, Balanced's smooth core. A word-start prior is broad
     * (no key is near-certain there), so no key may cover a neighbor before a key of the word is pressed.
     */
    private val atRest: Boolean = params.restLimits && prior != null && prior.touches == 0
    private val capE: Double = if (atRest) min(params.capNats, TapFieldParams.BALANCED_CAP) else params.capNats
    private val restCore: Boolean = atRest && params.taper == 0.0 && params.core == 0.0
    private val taperE: Double = if (restCore) TapFieldParams.BALANCED_CORE else params.taper
    private val taperEndE: Double = if (restCore) TapFieldParams.BALANCED_TAPER_END else params.taperEnd
    /** the cap on the context lead this field applies (nats; [TapFieldParams.capNats], or Balanced's at rest with [TapFieldParams.restLimits]): the learner of the context weight models the decision with it */
    val capInEffect: Double get() = capE
    /** the prior term of each candidate (cap applied, core not: that depends on the touch) */
    private val term = DoubleArray(n)
    /** the context term the decision uses: [term], except for a letter that has no region at all ([TapFieldParams.sliverMin]; [TapFieldParams.SLIVER_DEAD]) */
    private val tdec = DoubleArray(n)
    /** how many letters this field gave no region because it would have been a sliver ([TapFieldParams.sliverMin]; diagnostics, tests) */
    var slivers: Int = 0
        private set
    /** the floored log prior of each candidate the context term is made of (NaN without a prior) and the largest of them (the learner of gamma reads them) */
    private val lnP = DoubleArray(n) { Double.NaN }
    var maxLnPrior: Double = Double.NaN
        private set
    private val inv: Double
    private val invY: Double
    /** the space bar's candidate index (-1: none) and the knots of its edge term: x ([colL]; [colR] the same array) and the added term */
    private val spaceIdx: Int
    /** with [TapFieldParams.barOffMarks] (and the bar a candidate): the candidates comma and period, whose printed cells the bar can never take; else none */
    private val markIdx: IntArray
    private val colL: DoubleArray; private val colR: DoubleArray; private val colAdd: DoubleArray
    /** the largest term the bar's learned edge can add (0 without an edge): part of the upper bound [touchUpper] */
    private val edgeMax: Double
    private val index = HashMap<Int, Int>(n * 2)
    /** per candidate: the candidates that can be eligible for a touch near its cell (itself first) */
    private val nearList: Array<IntArray>
    private val slack = 0.5 * geometry.pitch
    private val pair: Array<BooleanArray>

    init {
        val sPx = sigma * pitch; val sYPx = sigmaY * pitch
        inv = 1.0 / (2 * sPx * sPx); invY = 1.0 / (2 * sYPx * sYPx)
        for (i in 0 until n) {
            index[codes[i]] = i
            val k = keys[i]
            val o = centreOffset(codes[i])
            val ox = o?.get(0) ?: 0.0; val oy = o?.get(1) ?: 0.0
            val half = max(0.0, (k.w - pitch) / 2)
            x0[i] = k.cx - half + ox; x1[i] = k.cx + half + ox; yc[i] = k.cy + oy
        }
        // the bar's learned edge, inside its touch term: per letter column the constant that equalizes bar and letter at the moved edge (no prior)
        spaceIdx = index[KeyPrior.SPACE] ?: -1
        markIdx = if (params.barOffMarks && params.punctByTouch && spaceIdx >= 0) (0 until n).filter { isPunct[it] }.toIntArray() else IntArray(0)
        // knots: (x, term) at each column's center line, zero at the outer ends of the outermost columns; linear in between, zero outside (a term
        // continuous in x, so that every border with the bar is a continuous line: a step at a column's side would cut pieces off the letters there)
        val kx = ArrayList<Double>(); val kv = ArrayList<Double>()
        if (spaceIdx >= 0 && spaceEdge != null) {
            val bar = keys[spaceIdx]; val barTop = bar.cy - bar.h / 2
            val bl = bar.cx - bar.w / 2; val br = bar.cx + bar.w / 2
            val cols = ArrayList<DoubleArray>()   // center x, term, left, right
            for (i in 0 until n) {
                val k = keys[i]
                if (!(k.isLetter || k.isDigit) || Math.abs(k.cy + k.h / 2 - barTop) > 3.0) continue
                val l = max(k.cx - k.w / 2, bl); val r = min(k.cx + k.w / 2, br)
                if (r - l < 0.2 * k.w) continue
                // a guard as in the hit regions: never more than 0.3 pitch up (SpaceParams.MAX_SHIFT_P), never down
                val shift = spaceEdge(codes[i]).coerceIn(0.0, 0.30 * pitch)
                // and never closer than a quarter pitch below the letter's learned center: the letter keeps its own center and the taps around it
                val yb = max(barTop - shift, yc[i] + 0.25 * pitch)
                val add = if (shift > 0.0 && yb < barTop) max(0.0, ownTouch(rawTouch(i, k.cx, yb)) - ownTouch(rawTouch(spaceIdx, k.cx, yb))) else 0.0
                cols += doubleArrayOf(k.cx, add, l, r)
            }
            cols.sortBy { it[0] }
            if (cols.any { it[1] > 0.0 }) {
                kx += cols.first()[2]; kv += 0.0
                for (c in cols) { kx += c[0]; kv += c[1] }
                kx += cols.last()[3]; kv += 0.0
            }
        }
        colL = kx.toDoubleArray(); colAdd = kv.toDoubleArray(); colR = colL
        edgeMax = if (colAdd.isEmpty()) 0.0 else max(0.0, colAdd.max())
        val nb = if (this.slip > 0) slipNeighboursOf(geometry, codes, slipDirections) else null
        slipTo = Array(n) { i -> nb?.get(i)?.first ?: IntArray(0) }
        slipLn = Array(n) { i -> nb?.get(i)?.second?.let { s -> DoubleArray(s.size) { ln(this.slip * s[it]) } } ?: DoubleArray(0) }
        slipMaxLn = DoubleArray(n) { i -> if (slipLn[i].isEmpty()) Double.NEGATIVE_INFINITY else slipLn[i].max() }
        if (prior != null) {
            val lp = DoubleArray(n)
            var maxLp = Double.NEGATIVE_INFINITY
            for (i in 0 until n) {
                var p = max(extraProb?.get(codes[i]) ?: prior.prob(codes[i]), params.minProb)
                if (codes[i] == KeyPrior.SPACE && params.spaceFloor > 0) p = max(p, params.spaceFloor)
                lp[i] = ln(p); maxLp = max(maxLp, lp[i])
            }
            for (i in 0 until n) term[i] = max(params.gamma * (lp[i] - maxLp), -capE)
            digitTerm = (0 until n).filter { isDigit[it] }.maxOfOrNull { term[it] } ?: 0.0
            if (params.markLead > 0.0 && params.punctByTouch && prior.modelMarks) for (i in 0 until n) if (isPunct[i]) { val p = prior.prob(codes[i]); if (p > 0.5) markAllow[i] = min(params.markLead, ln(p / (1 - p))) }
            // comma and period may lead the keys beside them by at least the allowance whatever the prior says (docs "Comma and period can grow when likely"); the model odds' own allowance may be larger
            if (params.markAllowance > 0.0 && params.punctByTouch && params.digitLead > 0.0) for (i in 0 until n) if (isPunct[i]) markAllow[i] = max(markAllow[i], params.markAllowance)
            for (i in 0 until n) apartRef[i] = if (isDigit[i]) digitTerm else term[i]
            System.arraycopy(lp, 0, lnP, 0, n); maxLnPrior = maxLp
            if (gOn) { val st = prior.touches == 0
                for (i in 0 until n) gLnB[i] = when (codes[i]) {
                    KeyPrior.SPACE -> ln(if (st) TapFieldParams.BASE_START_SPACE else TapFieldParams.BASE_INSIDE_SPACE)
                    ','.code -> ln(if (st) TapFieldParams.BASE_START_COMMA else TapFieldParams.BASE_INSIDE_COMMA)
                    '.'.code -> ln(if (st) TapFieldParams.BASE_START_PERIOD else TapFieldParams.BASE_INSIDE_PERIOD)
                    else -> 0.0 } }
        }
        // the neighbor lists depend only on the layout: computed once per geometry and candidate set (a snapshot per key press reuses them)
        val t = topologyOf(geometry, codes, keys, index, params.reach + params.softReach * sqrt(2 * TapFieldParams.SOFT_MAX), extraProb?.keys ?: emptySet())
        nearList = t.near; pair = t.pair
        System.arraycopy(term, 0, tdec, 0, n)
        if (params.sliverMin > 0.0 && prior != null && params.core == 0.0 && taperE == 0.0) markSlivers()
    }

    /**
     * [TapFieldParams.sliverMin]: the letters whose region would be a sliver get no region. A letter is looked at only if some adjacent letter leads it through the context by at least
     * [TapFieldParams.SLIVER_DEFICIT] nats (a key is squeezed between neighbors the context is sure of; with less the borders cannot slide far enough). It is healthy if its region holds a disk about as wide as the
     * least width (a point where it wins and so does it on a circle around; found with the decision itself, so the slip share, the reach and the space bar's edge are all in it: [holdsADisk]); a letter
     * that does not has no region: it is covered by its neighbors completely, as a key the context is more sure of is anyway. Covering a letter widens its neighbors' regions, so the letters are looked at
     * again, the weakest first, until none changes (three rounds at most). The check of region maps over many contexts is [dev.vibeboard.engine.decode.Thin].
     */
    private fun markSlivers() {
        val wMin = params.sliverMin * pitch
        val letters = (0 until n).filter { keys[it].isLetter }
        val order = letters.sortedBy { term[it] }
        for (round in 0 until 3) {
            var changed = false
            for (i in order) {
                if (tdec[i] == TapFieldParams.SLIVER_DEAD) continue
                var deficit = 0.0
                for (j in nearList[i]) if (j != i && keys[j].isLetter && tdec[j] != TapFieldParams.SLIVER_DEAD) deficit = max(deficit, term[j] - term[i])
                if (deficit < TapFieldParams.SLIVER_DEFICIT) continue
                if (!holdsADisk(i, wMin / 2 - 0.7 * SLIVER_STEP * pitch)) { tdec[i] = TapFieldParams.SLIVER_DEAD; slivers++; changed = true }
            }
            if (!changed) break
        }
    }

    /** the decision at ([x], [y]) printed on the key under it (the nearest one outside every cell) */
    private fun decideAt(x: Double, y: Double): Int = decide(x, y, geometry.printedKey(x, y).code)

    /**
     * whether the region of letter [i] holds a disk of radius [r] px: a point (its learned center first, then the points of a grid of [SLIVER_STEP] pitches over its cell and a quarter pitch around it,
     * nearest to the center first) where it wins and so does it at eight points on the circle of radius [r] around. A region that has a disk of radius [r] + [SLIVER_STEP] x 0.7 pitch always has such a point;
     * one without a disk of radius [r] never does. The common, healthy case ends at the first point.
     */
    private fun holdsADisk(i: Int, r: Double): Boolean {
        val cx = (x0[i] + x1[i]) / 2; val cy = yc[i]; val code = codes[i]; val k = keys[i]
        val step = SLIVER_STEP * pitch
        fun disk(x: Double, y: Double): Boolean {
            if (decideAt(x, y) != code) return false
            for (a in 0 until 8) if (decideAt(x + r * RING_X[a], y + r * RING_Y[a]) != code) return false
            return true
        }
        if (disk(cx, cy)) return true
        val halfW = k.w / 2 + 0.25 * pitch; val halfH = k.h / 2 + 0.25 * pitch
        val nx = (halfW / step).toInt(); val ny = (halfH / step).toInt()
        val pts = ArrayList<DoubleArray>((2 * nx + 1) * (2 * ny + 1))
        for (gx in -nx..nx) for (gy in -ny..ny) { val x = k.cx + gx * step; val y = k.cy + gy * step; pts += doubleArrayOf((x - cx) * (x - cx) + (y - cy) * (y - cy), x, y) }
        pts.sortBy { it[0] }
        for (p in pts) if (disk(p[1], p[2])) return true
        return false
    }

    fun isCandidate(code: Int): Boolean = index.containsKey(code)

    /** the center (x of the segment start, y; for a wide key the segment is [x0, x1]) the function uses for [code], px: (left, right, y); null for a non-candidate (debugging, tests) */
    fun centreOf(code: Int): DoubleArray? = index[code]?.let { doubleArrayOf((x0[it] + x1[it]) / 2, yc[it], x0[it], x1[it]) }

    /** the floored log prior of [code] inside the context term (NaN without a prior or for a key that is not a candidate) */
    fun lnPrior(code: Int): Double = index[code]?.let { lnP[it] } ?: Double.NaN

    /** whether a touch at ([x], [y]) lies in the core of the key [printed] (false without a core in the params or for a non-candidate) */
    fun inCore(x: Double, y: Double, printed: Int): Boolean = index[printed]?.let { (params.core > 0 && PriorRule.inCore(x, y, keys[it], pitch, params.core)) || (taperE > 0 && taperWeight(keys[it], x, y) == 0.0) } == true

    /** the prior term of [code] (no core limit), 0 for a key that is not a candidate */
    fun term(code: Int): Double = index[code]?.let { term[it] } ?: 0.0

    /** log p(x | [code]) up to the constant shared by all keys (natural log, per px^2 omitted); NEGATIVE_INFINITY for a non-candidate */
    fun logTouch(code: Int, x: Double, y: Double): Double = index[code]?.let { logTouchIdx(it, x, y) } ?: Double.NEGATIVE_INFINITY

    private fun rawTouch(i: Int, x: Double, y: Double): Double {
        val dx = if (x < x0[i]) x0[i] - x else if (x > x1[i]) x - x1[i] else 0.0
        val dy = y - yc[i]
        return -dx * dx * inv - dy * dy * invY
    }

    /** a key's own touch term from its Gaussian exponent [l]: [l] itself without the tail, else the narrow and the wide part mixed (narrow weight ln [lnCore]) */
    private fun ownTouch(l: Double, lnCore: Double = lnCoreW0): Double {
        if (tailW <= 0) return l
        val a = lnCore - lnCoreV + l / coreV; val b = lnTailW - lnTailS + l / tailS
        return if (a >= b) a + Math.log1p(Math.exp(b - a)) else b + Math.log1p(Math.exp(a - b))
    }

    /**
     * An upper bound of [logTouchIdx] that needs no exponential or logarithm of a sum: every term of the sum at most the largest term, and a sum of n terms at most
     * ln n above its largest; the bar's edge term at most [edgeMax]. [decide] skips a candidate whose bound (plus its context term, less its reach penalty) is below the
     * best score so far: such a candidate could not have become the best, so the decision is the same as without the skip (docs/engine-decoder.md, "Battery").
     */
    private fun touchUpperTight(i: Int, x: Double, y: Double): Double {
        val l = rawTouch(i, x, y)
        val to = slipTo[i]
        if (tailW > 0) {
            val lc = if (to.isEmpty()) lnCoreW0 else lnCoreWSlip
            var mx = max(lc - lnCoreV + l / coreV, lnTailW - lnTailS + l / tailS)
            if (to.isNotEmpty()) {
                val sl = slipLn[i]
                for (k in to.indices) { val t = sl[k] - lnCoreV + rawTouch(to[k], x, y) / coreV; if (t > mx) mx = t }
            }
            return mx + LN_N[2 + to.size] + (if (to.isEmpty() && i == spaceIdx) edgeMax else 0.0)
        }
        if (to.isNotEmpty()) {
            var mx = lnStay + l
            val sl = slipLn[i]
            for (k in to.indices) { val t = sl[k] + rawTouch(to[k], x, y); if (t > mx) mx = t }
            return mx + LN_N[1 + to.size]
        }
        return l + (if (i == spaceIdx) edgeMax else 0.0)
    }

    /**
     * Whether the upper bound of candidate [i]'s touch term at ([x], [y]) plus [add] is below [limit] by more than [PRUNE_EPS]: then its score cannot reach [limit]. Two stages: the
     * first takes the slip neighbours' Gaussians at their peak (their largest constant term, no distance), the second their real distances ([touchUpperTight]).
     */
    private fun below(i: Int, x: Double, y: Double, add: Double, limit: Double): Boolean {
        val to = slipTo[i]
        if (to.isEmpty()) return touchUpperTight(i, x, y) + add + PRUNE_EPS < limit
        val l = rawTouch(i, x, y)
        val ub1 = if (tailW > 0) max(max(lnCoreWSlip - lnCoreV + l / coreV, lnTailW - lnTailS + l / tailS), slipMaxLn[i] - lnCoreV) + LN_N[2 + to.size]
                  else max(lnStay + l, slipMaxLn[i]) + LN_N[1 + to.size]
        if (ub1 + add + PRUNE_EPS < limit) return true
        return touchUpperTight(i, x, y) + add + PRUNE_EPS < limit
    }

    private fun logTouchIdx(i: Int, x: Double, y: Double): Double {
        val l = rawTouch(i, x, y)
        val to = slipTo[i]
        if (tailW > 0) {
            // with the tail: the key's narrow and wide parts and, with the slip share, its adjacent letters' narrow parts (TouchModel's composition)
            var m = ownTouch(l, if (to.isEmpty()) lnCoreW0 else lnCoreWSlip)
            if (to.isNotEmpty()) {
                var s = 1.0
                val sl = slipLn[i]
                for (k in to.indices) {
                    val t = sl[k] - lnCoreV + rawTouch(to[k], x, y) / coreV
                    if (t > m) { s = s * Math.exp(m - t) + 1.0; m = t } else s += Math.exp(t - m)
                }
                return m + ln(s)
            }
            return withEdge(i, x, m)
        }
        if (to.isNotEmpty()) {
            // the letter's own Gaussian and, with the slip share, its adjacent letters' (the same widths, so the shared constant cancels)
            var m = lnStay + l; var s = 1.0
            val sl = slipLn[i]
            for (k in to.indices) {
                val t = sl[k] + rawTouch(to[k], x, y)
                if (t > m) { s = s * Math.exp(m - t) + 1.0; m = t } else s += Math.exp(t - m)
            }
            return m + ln(s)
        }
        return withEdge(i, x, l)
    }

    /** [l] plus the space bar's learned edge term at [x] when [i] is the bar (the knots' linear interpolation), else [l] */
    private fun withEdge(i: Int, x: Double, l: Double): Double {
        if (i != spaceIdx || colL.isEmpty() || x <= colL[0] || x >= colL[colL.size - 1]) return l
        var c = 1
        while (x > colL[c]) c++
        return l + colAdd[c - 1] + (colAdd[c] - colAdd[c - 1]) * (x - colL[c - 1]) / (colL[c] - colL[c - 1])
    }

    /** the knots of the bar's learned edge term: (x px, term) (tests, the key-target view); empty when the edge does not move */
    fun spaceColumns(): List<DoubleArray> = colL.indices.map { doubleArrayOf(colL[it], colAdd[it]) }

    /**
     * The key for a touch at ([x], [y]) (keyboard px) whose printed cell is that of [printed]. [why] (null or size >= 2): why[0] identifies the discrete
     * inputs of the decision at this point (which neighbors were eligible, whether the core applied), why[1] the chosen code; within a block of
     * points with equal why[0] the decision is an argmax of smooth scores (the key-target view samples it on that basis). For a non-candidate [printed]:
     * [printed], why = -1, -1. With [TapFieldParams.digitsByTouch] the side of the number row is part of why[0]: on each side the decision is an argmax
     * of smooth scores (on the digits' side the touch term alone).
     */
    fun decide(x: Double, y: Double, printed: Int, why: IntArray? = null): Int = decide(x, y, printed, why, 0.0, 0.0)

    /**
     * [decide] with a margin on the period ([periodMargin]) and on the comma ([commaMargin]) (nats, 0 or more; the mark guard, docs/engine-decoder.md "The mark guard"): the mark's touch score is
     * lowered by it where the touch is decided among the keys decided by touch, so the mark must beat the key beside it by that much more, else that key decides. A mark with a margin does not take the space
     * bar's share of its printed cell by the bar rule (the bar may then keep a touch inside the mark's cell: that is what the margin asks for). Both 0: exactly [decide].
     */
    fun decide(x: Double, y: Double, printed: Int, why: IntArray?, periodMargin: Double, commaMargin: Double): Int {
        val d = decideWithBar(x, y, printed, why, periodMargin, commaMargin)
        if (markIdx.isEmpty() || d != KeyPrior.SPACE) return d
        val mk = markCellAt(x, y)
        if (mk < 0) return d
        if ((codes[mk] == '.'.code && periodMargin > 0.0) || (codes[mk] == ','.code && commaMargin > 0.0)) return d
        // inside the printed cell of comma or period: the bar's share of the cell goes to the mark (TapFieldParams.barOffMarks); every other key's share is what it was
        if (why != null) { why[0] = why[0] xor (1 shl 24); why[1] = codes[mk] }
        return codes[mk]
    }

    /** [decide] before the bar rule (the decision of 0.3.2-dev11) */
    private fun decideWithBar(x: Double, y: Double, printed: Int, why: IntArray?, periodMargin: Double = 0.0, commaMargin: Double = 0.0): Int {
        val pi: Int = index[printed] ?: run { if (why != null) { why[0] = -1; why[1] = -1 }; return printed }
        val pk = keys[pi]
        // a touch given to [printed] from further outside its cell than the slack (keyboard margins): every candidate is looked at
        val far = x < pk.cx - pk.w / 2 - slack || x > pk.cx + pk.w / 2 + slack || y < pk.cy - pk.h / 2 - slack || y > pk.cy + pk.h / 2 + slack
        val list = if (far) null else nearList[pi]
        val m = list?.size ?: n
        // the keys decided by touch (the number row; with punctByTouch comma and period): if the eligible one of them whose touch term (less the reach penalty) is highest
        // beats every other key (each with its context lead over that key's own context term clamped at digitLead), the touch is its; otherwise it is decided among the
        // keys that are not decided by touch, as before. The prior knows nothing reliable about digits, and the language source puts the marks far below the bar (see the parameters).
        if (digitsApart) {
            var bdT = Double.NEGATIVE_INFINITY; var bdI = -1
            var dm = (1 shl 27) or (if (far) 1 shl 28 else 0)
            for (q in -1 until m) {
                val i = if (q < 0) pi else if (list != null) list[q] else q
                if (q >= 0 && i == pi) continue
                val pen = if (i == pi) 0.0 else reachPenalty(i, x, y)
                if (pen < 0) continue
                if (i != pi) dm = dm xor ((i + 1) * 0x9E3779B1.toInt() ushr 4)
                if (apart[i] && (bdI < 0 || !below(i, x, y, -pen, bdT))) { val s = logTouchIdx(i, x, y) - pen - (if (codes[i] == '.'.code) periodMargin else if (codes[i] == ','.code) commaMargin else 0.0); if (s > bdT) { bdT = s; bdI = i } }
            }
            if (bdI >= 0) {
                // the touch-best key of the number row / marks takes the touch if no other key's score reaches its touch term: every other key is only compared with [bdT], and the first
                // one above it ends the loop; a key whose upper bound is not above it is not scored (the same outcome as the maximum over all of them, with no exponentials for most)
                val ref = apartRef[bdI]; var apartWins = true
                for (q in -1 until m) {
                    val i = if (q < 0) pi else if (list != null) list[q] else q
                    if ((q >= 0 && i == pi) || apart[i] || (isExtra[i] && i != pi)) continue
                    val pen = if (i == pi) 0.0 else reachPenalty(i, x, y)
                    if (pen < 0) continue
                    val lo = leadOver(i, bdI, ref)
                    if (below(i, x, y, lo - pen, bdT)) continue
                    if (logTouchIdx(i, x, y) - pen + lo > bdT) { apartWins = false; break }
                }
                if (apartWins) { if (why != null) { why[0] = dm; why[1] = codes[bdI] }; return codes[bdI] }
            }
        }
        // printed on a key decided by touch but going to the other side (learned centers moved a letter's up): the others compete without that key's core
        val pDigit = digitsApart && apart[pi]
        val core = !pDigit && params.core > 0 && PriorRule.inCore(x, y, pk, pitch, params.core)
        val wP = if (!pDigit && taperE > 0) taperWeight(pk, x, y) else 1.0
        val tP = tdec[pi]
        var best = if (pDigit) -1 else pi; var bs = if (pDigit) Double.NEGATIVE_INFINITY else logTouchIdx(pi, x, y) + tP
        var mask = (if (core) 1 shl 30 else 0) or (if (far) 1 shl 28 else 0) or (if (digitsApart) 1 shl 26 else 0)
        for (q in 0 until m) {
            val i = if (list != null) list[q] else q
            if (i == pi || (digitsApart && apart[i]) || isExtra[i]) continue   // a function key competing as a key wins only in its own cell (docs section 215)
            val pen = reachPenalty(i, x, y)
            if (pen < 0) continue
            mask = mask xor ((i + 1) * 0x9E3779B1.toInt() ushr 4)
            var t = tdec[i]
            if (core && t > tP) t = tP else if (wP < 1.0 && t > tP) t = tP + wP * (t - tP)
            if (below(i, x, y, t - pen, bs)) continue   // cannot beat the best so far (the mask above is already updated): same decision, no exponentials
            val s = logTouchIdx(i, x, y) + t - pen
            if (s > bs) { bs = s; best = i }
        }
        if (best < 0) best = pi   // cannot happen (the touch-best key is eligible and not a digit); kept total
        // a key past a function key (meeting P's cell only at a corner a function key completes) never takes the touch: P keeps it
        if (params.walls && !pDigit && best != pi && !pair[pi][best]) { best = pi; mask = mask or (1 shl 29) }
        if (why != null) { why[0] = mask; why[1] = codes[best] }
        return codes[best]
    }

    /**
     * The key for a touch at ([x], [y]) printed on the function key with the cell [cell] (not a candidate): the code of the candidate that takes it, or
     * [KEEP]. The function key scores with the same touch term as a candidate (its center stretched to a segment when it is wide) and no context; a
     * candidate that shares a border with it (digits left out) with its touch term and its lead: gamma (ln P(k) - ln [share] - ln [shareFactor]) plus the learned correction [bias],
     * with no cap (docs section 212; it was 2 nats until then), times the weight of the smooth core around the function key's middle ([TapFieldParams.BALANCED_CORE], in every
     * mode), in which the key keeps the touch whatever the candidates' learned centers say. A candidate takes only in the half of the key that faces it. A leader that does
     * not have the nearest point of its own cell would take a piece cut off from its region: the key that has that point takes the touch instead, its region going on into the
     * function key as into a letter beside it (no islands, no corner kept). A candidate the context does not expect leads by a negative amount, and a candidate's own cell is never
     * touched by this function: the function keys only lose area. Without a prior: [KEEP]. [why] as in [decide]. [odds] (null or size >= 1): the best
     * candidate's score less the function key's without [bias] (nats; negative infinity when none is in play), for the learner of the correction.
     */
    /**
     * [biasUp]: the correction of a neighbor ABOVE the function key (its center above the key's top edge), learned from the slips that went to such a key; such a
     * neighbor gets the larger of it and [bias], so it never takes less than before. [aimY]: where the presses meant for the key land, as a fraction of the cell's height
     * below its printed center (0 or more, [FunctionKeys.aimY]); the key's own touch term is the smaller of the one around the printed center and the one around that
     * point, so the key only ever loses area by it (its top, when it is pressed low). [odds]: [0] the best neighbor's odds, and when it has room [1] the best neighbor above's.
     *
     * [inset] (null, or by [FunctionKeys.Side] ordinal): how far each edge has moved in, as a fraction of the cell's height (top, bottom) or width (left, right), learned from where the
     * slips toward that side and the meant presses land ([FunctionKeys.inset]). A touch within it goes to the key that has the points just across that edge, straight out from the touch (in a
     * corner where two insets meet, across the nearer edge), as [decide] gives them: that key's region goes on straight into the inset, so what it takes is one piece with it and the
     * rest of the function key stays one piece (each touch in the inset is joined straight to the point across, which has the same key). The point is [ACROSS] pitches out; where it is
     * no candidate's (another function key, a digit, outside the keyboard) the touch is decided as without the inset. At most [FunctionKeys.INSET_MAX] a side, so the middle stays the key's.
     */
    fun decideFunction(x: Double, y: Double, cell: Key, share: Double, bias: Double, why: IntArray? = null, odds: DoubleArray? = null, biasUp: Double = bias, aimY: Double = 0.0, inset: DoubleArray? = null, shareFactor: Double = 1.0): Int {
        if (why != null) { why[0] = -2; why[1] = -2 }
        if (odds != null) { odds[0] = Double.NEGATIVE_INFINITY; if (odds.size > 1) odds[1] = Double.NEGATIVE_INFINITY }
        if (prior == null) return KEEP
        val w = taperWeight(cell, x, y, TapFieldParams.BALANCED_CORE, TapFieldParams.BALANCED_TAPER_END)
        if (w <= 0.0) return KEEP
        val half = max(0.0, (cell.w - pitch) / 2)
        val dx = max(max(cell.cx - half - x, x - cell.cx - half), 0.0); val dy = y - cell.cy
        var sf = ownTouch(-dx * dx * inv - dy * dy * invY)
        if (aimY > 0.0) { val dyA = y - (cell.cy + aimY * cell.h); sf = min(sf, ownTouch(-dx * dx * inv - dyA * dyA * invY)) }
        val lnShare = ln(max(share, FunctionKeys.MIN_SHARE))
        // the model's word on the key itself (the emoji key's [FunctionKeys.emojiFactor], docs section 211), weighed as the share is: like a correction, with no cap
        val own = if (shareFactor > 0.0 && shareFactor != 1.0) -params.gamma * ln(shareFactor) else 0.0
        val top = cell.cy - cell.h / 2
        // inside a learned inset the touch goes to the key across that edge ([decideInset])
        val fx = (x - cell.cx) / cell.w; val fy = (y - cell.cy) / cell.h
        val cutSides = if (inset == null) 0 else FunctionKeys.insetSides(inset, fx, fy)
        if (cutSides != 0) {
            // the odds (for the learners) are the ordinary rule's: the inset changes who gets the touch, not what the context and the touch say
            val c = decideInset(x, y, cell, fx, fy, cutSides, why)
            // no key across the edge to give it to: the ordinary rule (which may still give it to a neighbor, as without the inset)
            if (c == KEEP || odds != null) {
                val w2 = if (why != null && c == KEEP) why else null
                val o = decideFunction(x, y, cell, share, bias, w2, odds, biasUp, aimY, null, shareFactor)
                if (c == KEEP) { if (why != null) why[0] = why[0] xor (1 shl 22); return o }
            }
            return c
        }
        var best = -1; var bs = sf; var ob = Double.NEGATIVE_INFINITY; var obUp = Double.NEGATIVE_INFINITY
        var mask = 1 shl 25
        for (i in 0 until n) {
            if (isDigit[i] || !adjacent(cell, keys[i], pitch)) continue
            // only in the half of the function key that faces it: the nearest point of its cell within half the cell's width and height of the touch (with no cap on the lead a
            // neighbor would otherwise win across the whole key, past the keys between, and what it took there was cut off from its region, docs section 212)
            if (!faces(keys[i], cell, x, y)) continue
            val pen = reachPenalty(i, x, y)
            if (pen < 0) continue
            mask = mask xor ((i + 1) * 0x9E3779B1.toInt() ushr 4)
            val raw = params.gamma * (lnP[i] - lnShare)
            val t = logTouchIdx(i, x, y) - pen
            // the context, the learned correction and the model's word on the key itself, with no cap (docs section 212); faded out toward the middle by the core
            fun lead(b: Double) = (raw + b + own).let { if (it > 0) w * it else it }
            val above = keys[i].cy < top
            val s = t + lead(if (above) max(bias, biasUp) else bias)
            if (s > bs) { bs = s; best = i }
            if (odds != null) { val o = t + lead(0.0) - sf; ob = max(ob, o); if (above) obUp = max(obUp, o) }
        }
        if (odds != null) { odds[0] = ob; if (odds.size > 1) odds[1] = obUp }
        // only a key that has the point of its own cell nearest to the touch: what it takes is then one piece with the rest of its region
        fun ownerOfNearest(i: Int): Int {
            val k = keys[i]; val e = 0.01 * pitch
            val px = x.coerceIn(k.cx - k.w / 2 + e, k.cx + k.w / 2 - e); val py = y.coerceIn(k.cy - k.h / 2 + e, k.cy + k.h / 2 - e)
            return decide(px, py, codes[i])
        }
        fun ownsNearest(i: Int): Boolean = ownerOfNearest(i) == codes[i]
        if (best >= 0 && !ownsNearest(best)) {
            // the leader is no piece of its region here (another key took the nearest part of its cell): that key goes on into this one, as it would into a letter beside it, so the
            // function key keeps no corner the leader's region is cut off from (docs section 213; until then the key kept it when no other key beat it)
            val o = ownerOfNearest(best); val oi = index[o]
            best = if (oi != null && !isDigit[oi] && o != codes[best]) oi else -1
            mask = if (best >= 0) mask xor (1 shl 24) xor (oi!! shl 4) else mask or (1 shl 29)
        }
        var c = if (best < 0) KEEP else codes[best]
        if (c == KEEP) {
            // a key that has spilled over the key across an edge goes on into this one (docs section 214)
            val sp = spillAt(x, y, cell, w, bias, biasUp, own, lnShare, sf)
            mask = mask xor sp[1].toInt()
            if (sp[0] >= 0) { c = sp[0].toInt(); mask = mask xor (1 shl 21) }
        }
        if (why != null) { why[0] = mask; why[1] = c }
        return c
    }

    /**
     * Where a candidate O has taken the edge of the key P across an edge of the function key's [cell] (O has the point just across, straight out from the touch, and O is not
     * P: the space bar over the bottom of c after a word), O goes on into the function key: at the edge it takes the touch, and over the outer [SPILL_DEPTH] of the cell its
     * margin there fades into its plain contest with the function key, `phi m + (1 - phi) z > 0`, where m is O's margin over P at the point across ([score], or for a mark the rule that decides it), z O's score here
     * less the function key's (as in [decideFunction]) and phi falls smoothly from 1 at the edge to 0 at that depth. So where O's region meets the edge from outside its border
     * goes on into the cell with no step: the function key keeps no sharp corner that O goes around, and where m is near 0 (the end of O's spill) so is the depth it takes.
     * Where P has its own edge nothing changes. [0]: the code that takes the touch, or -1; [1]: the discrete inputs (a hash of the points across's decisions), for the why.
     */
    private fun spillAt(x: Double, y: Double, cell: Key, w: Double, bias: Double, biasUp: Double, own: Double, lnShare: Double, sf: Double): DoubleArray {
        val out = doubleArrayOf(-1.0, 0.0)
        val e = ACROSS * pitch; val top = cell.cy - cell.h / 2
        val inner = IntArray(2); var h = 0; var bestV = 0.0
        for (sd in FunctionKeys.Side.entries) {
            val dim = if (sd == FunctionKeys.Side.TOP || sd == FunctionKeys.Side.BOTTOM) cell.h else cell.w
            val d = FunctionKeys.depth(sd, (x - cell.cx) / cell.w, (y - cell.cy) / cell.h) * dim
            val dMax = SPILL_DEPTH * dim
            if (d < 0.0 || d >= dMax) continue
            val ax = when (sd) { FunctionKeys.Side.LEFT -> cell.cx - cell.w / 2 - e; FunctionKeys.Side.RIGHT -> cell.cx + cell.w / 2 + e; else -> x }
            val ay = when (sd) { FunctionKeys.Side.TOP -> top - e; FunctionKeys.Side.BOTTOM -> cell.cy + cell.h / 2 + e; else -> y }
            val across = geometry.keyAt(ax, ay) ?: continue
            val pi = index[across.code] ?: continue
            if (across.code == cell.code || isDigit[pi]) continue
            val o = decide(ax, ay, across.code, inner)
            h = h xor inner[0] xor ((sd.ordinal + 1) * 0x27D4EB2D ushr 3)
            val oi = index[o] ?: continue
            if (o == across.code || isDigit[oi]) continue
            // O's margin over P at the point across: a key decided by touch (a mark) by the rule that decides it there (its touch term against P's score with P's lead over it clamped), else the scores
            val pa = reachPenalty(oi, ax, ay)
            val m = max(if (apart[oi] && pa >= 0) logTouchIdx(oi, ax, ay) - pa - (logTouchIdx(pi, ax, ay) + leadOver(pi, oi, apartRef[oi]))
                        else score(o, ax, ay, across.code) - score(across.code, ax, ay, across.code), 1e-3)
            val pen = reachPenalty(oi, x, y)
            val z = if (pen < 0) -50.0 else {
                val b = if (keys[oi].cy < top) max(bias, biasUp) else bias
                logTouchIdx(oi, x, y) - pen + (params.gamma * (lnP[oi] - lnShare) + b + own).let { if (it > 0) w * it else it } - sf
            }
            val t = 1 - d / dMax; val phi = t * t * (3 - 2 * t)
            val v = phi * m + (1 - phi) * z
            if (v > bestV) { bestV = v; out[0] = o.toDouble() }
        }
        out[1] = h.toDouble()
        return out
    }

    /** [decideFunction] for a touch inside a learned inset of the sides [sides] (bits of [FunctionKeys.Side.ordinal]); ([fx], [fy]): the touch in fractions of [cell] from its center */
    /** whether the cell of [k] faces the part of the function key's [cell] where ([x], [y]) is: its nearest point is within half the cell's width and height ([decideFunction]) */
    private fun faces(k: Key, cell: Key, x: Double, y: Double): Boolean {
        val px = x.coerceIn(k.cx - k.w / 2, k.cx + k.w / 2); val py = y.coerceIn(k.cy - k.h / 2, k.cy + k.h / 2)
        return abs(px - x) <= cell.w / 2 && abs(py - y) <= cell.h / 2
    }

    private fun decideInset(x: Double, y: Double, cell: Key, fx: Double, fy: Double, sides: Int, why: IntArray?): Int {
        var sd = FunctionKeys.Side.TOP; var dMin = Double.POSITIVE_INFINITY
        for (s in FunctionKeys.Side.entries) if ((sides and (1 shl s.ordinal)) != 0) { val d = FunctionKeys.depth(s, fx, fy); if (d < dMin) { dMin = d; sd = s } }
        val inner = IntArray(2); var h = (1 shl 23) xor (sd.ordinal shl 20)
        fun acrossAt(e: Double): Int {
            val px = when (sd) { FunctionKeys.Side.LEFT -> cell.cx - cell.w / 2 - e; FunctionKeys.Side.RIGHT -> cell.cx + cell.w / 2 + e; else -> x }
            val py = when (sd) { FunctionKeys.Side.TOP -> cell.cy - cell.h / 2 - e; FunctionKeys.Side.BOTTOM -> cell.cy + cell.h / 2 + e; else -> y }
            val across = geometry.keyAt(px, py)
            if (across == null || across.code == cell.code) return KEEP
            val d = decide(px, py, across.code, inner)
            h = h xor inner[0] xor (across.code * 0x85EBCA6B.toInt() ushr 6)   // the discrete inputs of the point across: within a block of equal why the result is constant along the depth
            val i = index[d]
            return if (i == null || isDigit[i]) KEEP else d
        }
        val c = acrossAt(ACROSS * pitch)
        if (why != null) { why[0] = h; why[1] = c }
        return c
    }

    /**
     * Among the keys this function could give a touch at ([x], [y]) printed on [printed] (near the touch and not past a function key, as in [decide]),
     * the one other than [exclude] whose touch term is highest; -1 if there is none. The competitor of a tap in the per-tap record.
     */
    fun competitor(x: Double, y: Double, printed: Int, exclude: Int): Int {
        val pi = index[printed] ?: return -1
        var best = -1; var bl = Double.NEGATIVE_INFINITY
        for (i in 0 until n) {
            if (codes[i] == exclude || (params.walls && !pair[pi][i]) || (i != pi && !PriorRule.near(geometry, codes[i], x, y, params.reach))) continue
            val l = logTouchIdx(i, x, y)
            if (l > bl) { bl = l; best = codes[i] }
        }
        return best
    }

    /** the score [decide] gives [code] for a touch at ([x], [y]) printed on [printed] (touch term, context term with the mode's limits, reach penalty); NEGATIVE_INFINITY when [code] is not looked at (tests: continuity) */
    fun score(code: Int, x: Double, y: Double, printed: Int): Double {
        val pi = index[printed] ?: return Double.NEGATIVE_INFINITY; val i = index[code] ?: return Double.NEGATIVE_INFINITY
        if (i == pi) return logTouchIdx(pi, x, y) + tdec[pi]
        val pen = reachPenalty(i, x, y); if (pen < 0) return Double.NEGATIVE_INFINITY
        val core = params.core > 0 && PriorRule.inCore(x, y, keys[pi], pitch, params.core)
        val wP = if (taperE > 0) taperWeight(keys[pi], x, y) else 1.0
        val t = if (core) min(tdec[i], tdec[pi]) else if (wP < 1.0 && tdec[i] > tdec[pi]) tdec[pi] + wP * (tdec[i] - tdec[pi]) else tdec[i]
        return logTouchIdx(i, x, y) + t - pen
    }

    /** the smooth core's weight on another key's context lead over the printed key [pk] at ([x], [y]) (see [TapFieldParams.taper]) */
    private fun taperWeight(pk: Key, x: Double, y: Double, u0: Double = taperE, u1: Double = taperEndE): Double {
        val ax = 2 * (x - pk.cx) / pk.w; val ay = 2 * (y - pk.cy) / pk.h
        val a2 = ax * ax; val b2 = ay * ay
        val u = sqrt(sqrt(a2 * a2 + b2 * b2))
        if (u <= u0) return 0.0
        if (u >= u1) return 1.0
        val t = (u - u0) / (u1 - u0)
        return t * t * (3 - 2 * t)
    }

    /** the reach's cost (nats) of candidate [i] for a touch at ([x], [y]): 0 within [TapFieldParams.reach] pitches of its cell, the smooth penalty beyond (with [TapFieldParams.softReach]), -1 when it is not looked at */
    private fun reachPenalty(i: Int, x: Double, y: Double): Double {
        val k = keys[i]
        val dx = max(max(k.cx - k.w / 2 - x, x - (k.cx + k.w / 2)), 0.0); val dy = max(max(k.cy - k.h / 2 - y, y - (k.cy + k.h / 2)), 0.0)
        val d = sqrt(dx * dx + dy * dy) / pitch
        if (d <= params.reach) return 0.0
        if (params.softReach <= 0.0) return -1.0
        val e = (d - params.reach) / params.softReach; val pen = e * e / 2
        return if (pen > TapFieldParams.SOFT_MAX) -1.0 else pen
    }

    /**
     * the candidate comma or period whose printed cell (with the learned center's shift sideways) holds ([x], [y]) and whose touch term is the higher if two do, else -1 (only with [TapFieldParams.barOffMarks]).
     * The cell has no lower end: it goes on down to the keyboard's edge (the bottom padding under the row belongs to the row's keys), and its upper end is the higher of the printed cell's and the
     * shifted one's, so a mark learned low keeps the top of its printed cell. A cell that ended at the shifted cell's lower edge, or above the printed top, left the bar's natural border with the mark
     * (a different place: the bar's own region reaches further toward the mark than its printed edge) to take over there, and the border jumped sideways by up to a third of a key.
     */
    private fun markCellAt(x: Double, y: Double): Int {
        var best = -1; var bl = Double.NEGATIVE_INFINITY
        for (i in markIdx) {
            val cx = (x0[i] + x1[i]) / 2; val hw = keys[i].w / 2
            if (x >= cx - hw && x <= cx + hw && y >= min(yc[i], keys[i].cy) - keys[i].h / 2) { val l = logTouchIdx(i, x, y); if (l > bl) { bl = l; best = i } }
        }
        return best
    }

    /**
     * Why [decide] chooses what it chooses at ([x], [y]) (printed on [printed]): the candidates within reach, best first, at most [max], each as
     * [code, total score, touch term, context term (after the mode's limits), reach penalty]; total = touch + context - penalty, the same number [score] gives
     * (research recordings and tests; nothing in the decision uses it).
     */
    fun explain(x: Double, y: Double, printed: Int, max: Int = 5): List<DoubleArray> {
        val pi = index[printed] ?: return emptyList()
        val out = ArrayList<DoubleArray>()
        for (i in 0 until n) {
            val total = score(codes[i], x, y, printed)
            if (total == Double.NEGATIVE_INFINITY) continue
            val touch = logTouchIdx(i, x, y)
            val pen = if (i == pi) 0.0 else reachPenalty(i, x, y)
            out.add(doubleArrayOf(codes[i].toDouble(), total, touch, total - touch + pen, pen))
        }
        out.sortByDescending { it[1] }
        return out.take(max)
    }

    /** [decide] by the definition, over every candidate (tests) */
    fun decideBrute(x: Double, y: Double, printed: Int, periodMargin: Double = 0.0, commaMargin: Double = 0.0): Int {
        val d = decideBruteWithBar(x, y, printed, periodMargin, commaMargin)
        if (markIdx.isEmpty() || d != KeyPrior.SPACE) return d
        val mk = markCellAt(x, y)
        if (mk >= 0 && ((codes[mk] == '.'.code && periodMargin > 0.0) || (codes[mk] == ','.code && commaMargin > 0.0))) return d
        return if (mk < 0) d else codes[mk]
    }

    private fun decideBruteWithBar(x: Double, y: Double, printed: Int, periodMargin: Double = 0.0, commaMargin: Double = 0.0): Int {
        val pi = index[printed] ?: return printed
        // the keys decided by touch (the number row, with punctByTouch comma and period), with the others' lead bounded: every candidate in reach, the touch-best of them against the other keys
        if (digitsApart) {
            var bdT = Double.NEGATIVE_INFINITY; var bdI = -1
            for (i in 0 until n) {
                val pen = if (i == pi) 0.0 else reachPenalty(i, x, y)
                if (pen < 0 || !apart[i]) continue
                val s = logTouchIdx(i, x, y) - pen - (if (codes[i] == '.'.code) periodMargin else if (codes[i] == ','.code) commaMargin else 0.0)
                if (s > bdT) { bdT = s; bdI = i }
            }
            if (bdI >= 0) {
                var bnS = Double.NEGATIVE_INFINITY
                for (i in 0 until n) {
                    val pen = if (i == pi) 0.0 else reachPenalty(i, x, y)
                    if (pen < 0 || apart[i]) continue
                    val v = logTouchIdx(i, x, y) - pen + leadOver(i, bdI, apartRef[bdI]); if (v > bnS) bnS = v
                }
                if (bdT >= bnS) return codes[bdI]
            }
        }
        val pDigit = digitsApart && apart[pi]
        val core = !pDigit && params.core > 0 && PriorRule.inCore(x, y, keys[pi], pitch, params.core)
        val wP = if (!pDigit && taperE > 0) taperWeight(keys[pi], x, y) else 1.0
        var best = if (pDigit) -1 else pi; var bs = if (pDigit) Double.NEGATIVE_INFINITY else logTouchIdx(pi, x, y) + tdec[pi]
        for (i in 0 until n) {
            if (i == pi || (digitsApart && apart[i]) || isExtra[i]) continue   // a function key competing as a key wins only in its own cell (docs section 215)
            val pen = reachPenalty(i, x, y)
            if (pen < 0) continue
            val t = if (core) min(tdec[i], tdec[pi]) else if (wP < 1.0 && tdec[i] > tdec[pi]) tdec[pi] + wP * (tdec[i] - tdec[pi]) else tdec[i]
            val s = logTouchIdx(i, x, y) + t - pen
            if (s > bs) { bs = s; best = i }
        }
        if (best < 0) best = pi
        return if (pDigit || !params.walls || adjacentOrVia(pi, best)) codes[best] else codes[pi]
    }

    private fun adjacentOrVia(pi: Int, k: Int): Boolean {
        if (pi == k || adjacent(keys[pi], keys[k], pitch)) return true
        val via = geometry.keys.filter { g -> g.code != codes[pi] && g.code != codes[k] && adjacent(keys[pi], g, pitch) && adjacent(g, keys[k], pitch) }
        return via.isNotEmpty() && via.all { index.containsKey(it.code) }
    }

    companion object {
        /** [decideFunction]: the function key keeps the touch */
        const val KEEP = Int.MIN_VALUE

        /** [decideFunction] in a learned inset: how far across the edge (pitches) the point is whose key takes the touch */
        const val ACROSS = 0.01
        /** [decideFunction]: how deep (a fraction of the cell's height or width) a key that has spilled over the key across an edge goes on into the function key at most ([spillAt]); the bands' depth ([FunctionKeys.INSET_MAX]), which leaves the middle 40 % */
        const val SPILL_DEPTH = 0.3

        /**
         * The largest slip share the decision function takes: at a letter's center an adjacent letter's touch term stays at least ln(1 / (0.015 x 1/2)) = 4.9
         * nats below the letter's own (a neighbor's share is at most a half), above the widest gap the context term could open at the first context weight (0.5 x ln 10^4 = 4.6). A
         * learned context weight goes up to 2 (18 nats), so the slip tail alone no longer protects a center: Balanced and Protected keep every key's middle
         * with their core ([TapFieldParams.BALANCED_CORE], 0.5); Free, by its own choice, lets a sure key cover its neighbors).
         */
        const val MAX_SLIP = 0.015

        /**
         * Whether the cells of [a] and [b] share a border: they touch (a gap of at most a twentieth of a pitch) along one axis and overlap by more than
         * that along the other. Cells that meet only at a corner are not neighbors: a region that crossed such a corner would join its key only at a
         * point.
         */
        fun adjacent(a: Key, b: Key, pitch: Double): Boolean {
            val tol = 0.05 * pitch
            val gapX = max(a.cx - a.w / 2 - (b.cx + b.w / 2), b.cx - b.w / 2 - (a.cx + a.w / 2))
            val gapY = max(a.cy - a.h / 2 - (b.cy + b.h / 2), b.cy - b.h / 2 - (a.cy + a.h / 2))
            return (gapX <= tol && gapX >= -tol && gapY < -tol) || (gapY <= tol && gapY >= -tol && gapX < -tol)
        }

        private class Topology(val geometry: KeyboardGeometry, val codes: IntArray, val reach: Double, val near: Array<IntArray>, val pair: Array<BooleanArray>, val fn: Set<Int>)
        private class WithCell(val base: KeyboardGeometry, val key: Key, val g: KeyboardGeometry)
        @Volatile private var withCellLast: WithCell? = null
        /** [base] with the key [k] added, the same object for the same base and cell (so the neighbor lists, cached by geometry, are made once per layout) */
        private fun withCell(base: KeyboardGeometry, k: Key): KeyboardGeometry {
            withCellLast?.let { if (it.base === base && it.key.code == k.code && it.key.cx == k.cx && it.key.cy == k.cy && it.key.w == k.w && it.key.h == k.h) return it.g }
            return KeyboardGeometry(base.widthPx, base.pitch, base.keys + k).also { withCellLast = WithCell(base, k, it) }
        }
        /** the last few topologies (one per reach in use: the modes' reaches differ, and the comparison of key-target modes builds them in turn) */
        private val topologies = java.util.concurrent.atomic.AtomicReferenceArray<Topology?>(TOPOLOGIES)
        @Volatile private var topologyNext = 0
        private const val TOPOLOGIES = 4

        /**
         * Which candidate can take a touch printed on which: the cells share a border, or every key that borders both is a candidate (two keys meeting
         * at a corner of four letters, a key across the corner of the row below or above); never past a function key (Backspace beside m and below l:
         * a region crossing there would join its key only at a point). With the reach, the touch decides which of them are near enough.
         */
        private fun topologyOf(geometry: KeyboardGeometry, codes: IntArray, keys: Array<Key>, index: Map<Int, Int>, reach: Double, fn: Set<Int> = emptySet()): Topology {
            for (i in 0 until TOPOLOGIES) topologies.get(i)?.let { if (it.geometry === geometry && it.reach == reach && it.codes.contentEquals(codes) && it.fn == fn) return it }
            val n = codes.size; val pitch = geometry.pitch; val all = geometry.keys
            val pair = Array(n) { i -> BooleanArray(n) { j -> i == j || adjacent(keys[i], keys[j], pitch) || run {
                val via = all.filter { g -> g.code != codes[i] && g.code != codes[j] && adjacent(keys[i], g, pitch) && adjacent(g, keys[j], pitch) }
                via.isNotEmpty() && via.all { index.containsKey(it.code) && it.code !in fn }   // a function key competing as a key joins no two others (docs section 215)
            } } }
            // per key: the candidates whose cell lies within the reach (plus half a pitch of slack) of its cell: all that can be near a touch it is given
            val r = reach * pitch + 0.5 * pitch
            val near = Array(n) { i -> (listOf(i) + (0 until n).filter { j -> j != i && rectDist(keys[i], keys[j]) <= r }).toIntArray() }
            return Topology(geometry, codes.copyOf(), reach, near, pair, fn).also { topologies.set(topologyNext++ and (TOPOLOGIES - 1), it) }
        }

        private class Slips(val geometry: KeyboardGeometry, val codes: IntArray, val directions: DoubleArray, val nb: Array<Pair<IntArray, DoubleArray>>)
        private val slipsCache = java.util.concurrent.atomic.AtomicReferenceArray<Slips?>(TOPOLOGIES)
        @Volatile private var slipsNext = 0
        /** [TouchModel.slipNeighbours], kept for the last few layouts (it depends only on the layout, the candidates and the directions; a function is built per key press) */
        private fun slipNeighboursOf(geometry: KeyboardGeometry, codes: IntArray, directions: DoubleArray): Array<Pair<IntArray, DoubleArray>> {
            for (i in 0 until TOPOLOGIES) slipsCache.get(i)?.let { if (it.geometry === geometry && it.codes.contentEquals(codes) && it.directions.contentEquals(directions)) return it.nb }
            val nb = TouchModel.slipNeighbours(geometry, codes, directions)
            slipsCache.set(slipsNext++ and (TOPOLOGIES - 1), Slips(geometry, codes.copyOf(), directions.copyOf(), nb))
            return nb
        }

        /** the grid step of the sliver guard's search for a disk inside a key's region (key pitches) */
        private const val SLIVER_STEP = 0.12
        /** the eight points of a circle (unit radius) the sliver guard tests around a point */
        private val RING_X = DoubleArray(8) { Math.cos(it * Math.PI / 4) }
        private val RING_Y = DoubleArray(8) { Math.sin(it * Math.PI / 4) }

        /** distance between two cells (0 when they touch or overlap) */
        fun rectDist(a: Key, b: Key): Double {
            val dx = max(max(a.cx - a.w / 2 - (b.cx + b.w / 2), b.cx - b.w / 2 - (a.cx + a.w / 2)), 0.0)
            val dy = max(max(a.cy - a.h / 2 - (b.cy + b.h / 2), b.cy - b.h / 2 - (a.cy + a.h / 2)), 0.0)
            return sqrt(dx * dx + dy * dy)
        }

        /** whether the cells of [a] and [b] meet only at a corner */
        fun cornerOnly(a: Key, b: Key, pitch: Double): Boolean {
            val tol = 0.05 * pitch
            val gapX = max(a.cx - a.w / 2 - (b.cx + b.w / 2), b.cx - b.w / 2 - (a.cx + a.w / 2))
            val gapY = max(a.cy - a.h / 2 - (b.cy + b.h / 2), b.cy - b.h / 2 - (a.cy + a.h / 2))
            return Math.abs(gapX) <= tol && Math.abs(gapY) <= tol
        }

        /** the candidates of a geometry: letters, digits, the space bar, and (with [punctuation]) comma and period */
        fun candidates(g: KeyboardGeometry, punctuation: Boolean = true): IntArray =
            g.keys.filter { it.isLetter || it.isDigit || it.code == KeyPrior.SPACE || (punctuation && (it.code == ','.code || it.code == '.'.code)) }
                .map { it.code }.distinct().toIntArray()

        /** the shared width (letter pitches) of a touch model: the root mean of the letters' per-axis variances (before clamping) */
        fun sharedSigma(tm: TouchModel): Double {
            var s = 0.0; var c = 0
            for (p in tm.params) if (p.code in 'a'.code..'z'.code) { s += (p.cov.a + p.cov.d) / 2; c++ }
            return if (c == 0) 0.3 else sqrt(s / c)
        }

        /** the shared widths (letter pitches) across and up and down: the root means of the letters' horizontal and vertical variances (before clamping) */
        fun sharedSigmas(tm: TouchModel): DoubleArray {
            var sa = 0.0; var sd = 0.0; var c = 0
            for (p in tm.params) if (p.code in 'a'.code..'z'.code) { sa += p.cov.a; sd += p.cov.d; c++ }
            return if (c == 0) doubleArrayOf(0.3, 0.3) else doubleArrayOf(sqrt(sa / c), sqrt(sd / c))
        }

        /** the learned offsets of a touch model as px offsets (letters and digits; other keys none) */
        fun offsetsOf(tm: TouchModel): (Int) -> DoubleArray? = { code ->
            if ((code in 'a'.code..'z'.code || code in '0'.code..'9'.code) && tm.covers(code)) {
                val k = tm.geometry.byCode[code]!!; val c = tm.shiftedCentre(code)
                doubleArrayOf(c[0] - k.cx, c[1] - k.cy)
            } else null
        }
    }
}

/**
 * The next-key probability of the comma and period keys for the decision function. The n-gram knows no punctuation: its prior gives the end of a word a
 * probability and splits it by fixed shares ([KeyPriorParams]: period 6 %, comma 4 %). At a word start (nothing typed yet) the model's next-token
 * distribution at the boundary, when it was read for this word slot, gives the mass of the tokens that begin with a comma or a period directly after the
 * previous word (a mark typed after the space attaches to that word). Every value is floored at [BASE], so the keys keep their own area where nothing
 * is known.
 */
/** ln n for the bound of a sum of n terms ([TapField.touchUpper]) */
private val LN_N = DoubleArray(64) { if (it == 0) 0.0 else ln(it.toDouble()) }
/** the margin (nats) a bound must be below the best score by before a candidate is skipped: far above rounding error, far below any real difference */
private const val PRUNE_EPS = 1e-6

object PunctuationPrior {
    const val BASE = 0.01
    private val CODES = intArrayOf(','.code, '.'.code)

    /** [prior] with the comma and period entries set: [model] = (comma, period) masses at a word start, or null */
    fun apply(prior: KeyPrior, wordStart: Boolean, model: DoubleArray?, base: Double = BASE): KeyPrior {
        val c = if (wordStart && model != null) model[0] else prior.prob(','.code)
        val p = if (wordStart && model != null) model[1] else prior.prob('.'.code)
        return prior.withProbs(CODES, doubleArrayOf(maxOf(c, base), maxOf(p, base)))
    }

    /**
     * [prior] with the language model's word-end odds [odds] = (comma, period, space) of the typed string put in (docs section "Comma and period odds from the language model"): the three keys keep
     * the mass the prior gives them together (the word-end mass the lexicon and the model's letter table know) and the model's SHARES split it. A model that gives the three keys no mass leaves the prior.
     * The result carries [KeyPrior.modelMarks], so [TapFieldParams.markLead] may give a mark the model is sure of a lead.
     */
    fun applyWordEnd(prior: KeyPrior, odds: DoubleArray): KeyPrior {
        val e3 = odds[0] + odds[1] + odds[2]
        if (!(e3 > 1e-9)) return prior
        val own = prior.prob(','.code) + prior.prob('.'.code) + prior.prob(KeyPrior.SPACE)
        return prior.withModelMarks(own * odds[0] / e3, own * odds[1] / e3, own * odds[2] / e3)
    }

    /** the (comma, period) masses among [pieces] (token texts) with natural-log probabilities [logProbs]: tokens whose text begins with that mark */
    fun masses(pieces: List<String>, logProbs: DoubleArray): DoubleArray {
        val out = DoubleArray(2)
        for (i in 0 until minOf(pieces.size, logProbs.size)) {
            val s = pieces[i]
            if (s.isEmpty() || logProbs[i].isNaN()) continue
            when (s[0]) { ',' -> out[0] += kotlin.math.exp(logProbs[i]); '.' -> out[1] += kotlin.math.exp(logProbs[i]) }
        }
        return out
    }
}

/** A prior with everything but the flat floor of [kp] on [code]: the confidently wrong context of the worst-case simulation and tests. */
fun peakedPrior(code: Int, kp: KeyPriorParams): KeyPrior {
    val lexNext = DoubleArray(KeyPrior.CODES.size); lexNext[KeyPrior.indexOf(code)] = 1.0
    return KeyPrior.mix(lexNext, 1.0, kp.unknownFloor, kp, 1)
}

/** Connectivity and thinness of a label map (the tests of the decision function and of the key-target overlay use it). */
object RegionCheck {
    class Result(val problems: List<String>, val tips: Int, val pieces: Int)

    /**
     * Problems of the label map [g] ([w] x [h]): every label must be ONE 4-connected piece containing a [minWidth] x [minWidth] square of its own label,
     * apart from raster tips: pieces of at most [tipPx] pixels that touch a pixel of the same label diagonally (where a region narrows to a point, at
     * a corner where three regions meet, the pixel centers inside it can touch only at their corners). Anything else (an island, a second piece, a
     * piece without a square of [minWidth]) is a problem.
     */
    fun check(g: IntArray, w: Int, h: Int, minWidth: Int, tipPx: Int = 3, ignore: Int? = null, crumbsOk: Boolean = false): Result {
        val out = ArrayList<String>()
        val comp = IntArray(w * h) { -1 }
        val stack = IntArray(w * h)
        val sq = IntArray(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val p = y * w + x
            sq[p] = if (x == 0 || y == 0 || g[p - 1] != g[p] || g[p - w] != g[p] || g[p - w - 1] != g[p]) 1 else 1 + minOf(sq[p - 1], sq[p - w], sq[p - w - 1])
        }
        class Piece(val lab: Int, val size: Int, val thick: Boolean, val start: Int, val diag: Boolean)
        val pieces = ArrayList<Piece>()
        var nc = 0
        for (p0 in 0 until w * h) {
            if (comp[p0] >= 0) continue
            val lab = g[p0]; var sp = 0; stack[sp++] = p0; comp[p0] = nc
            var thick = false; var size = 0; var diag = false
            while (sp > 0) {
                val p = stack[--sp]; size++
                if (sq[p] >= minWidth) thick = true
                val x = p % w; val y = p / w
                if (x > 0 && comp[p - 1] < 0 && g[p - 1] == lab) { comp[p - 1] = nc; stack[sp++] = p - 1 }
                if (x < w - 1 && comp[p + 1] < 0 && g[p + 1] == lab) { comp[p + 1] = nc; stack[sp++] = p + 1 }
                if (y > 0 && comp[p - w] < 0 && g[p - w] == lab) { comp[p - w] = nc; stack[sp++] = p - w }
                if (y < h - 1 && comp[p + w] < 0 && g[p + w] == lab) { comp[p + w] = nc; stack[sp++] = p + w }
                for (dy in intArrayOf(-1, 1)) for (dx in intArrayOf(-1, 1)) {
                    val xx = x + dx; val yy = y + dy
                    if (xx in 0 until w && yy in 0 until h && g[yy * w + xx] == lab && g[y * w + xx] != lab && g[yy * w + x] != lab) diag = true
                }
            }
            pieces.add(Piece(lab, size, thick, p0, diag)); nc++
        }
        var tips = 0
        for ((lab, ps) in pieces.groupBy { it.lab }) {
            if (lab == ignore) continue   // no key (the keyboard's margins): any shape
            val main = ps.maxByOrNull { it.size }!!
            if (!main.thick) out.add("label $lab: its largest piece (${main.size} px) has no ${minWidth}x$minWidth square at ${main.start % w},${main.start / w}")
            for (p in ps) if (p !== main) {
                if (p.size <= tipPx && (p.diag || crumbsOk)) tips++
                else out.add("label $lab: a second piece of ${p.size} px at ${p.start % w},${p.start / w}")
            }
        }
        return Result(out, tips, pieces.size)
    }
}
