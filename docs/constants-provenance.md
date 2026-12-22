# Where the numbers come from

Vibeboard's rule for numbers in the code: a constant, default or bound is justified by public data, by geometry or a derivation, by a
simulation on public text, or it is a stated assumption or design choice. What is specific to one person (where they land on a key, how often
they slip, how their landing drifts) is learned on their phone from that phone's own counters and stays there; the constants below are only
where that learning starts.

This file is a registry: `PrivateDataGuardTest` reads every `const val` of the files listed here and fails when one is missing, when its value
here differs from the code, or when its class or source is empty. A new constant in these files therefore needs a row that says where it comes
from.

Classes: **public** (a public dataset, named), **geometry** (key geometry, or derived from other constants), **simulation** (chosen on the
simulation of section 4 of docs/engine-decoder.md: public text, simulated typists), **assumption** (a round value chosen without data, said so),
**design** (what a mode is meant to do), **heliboard** (inherited).

Public data cited: How We Type (Jiang et al., CHI 2020; mobile typing log of 30 people in two postures; used for research only, not
redistributed here), the evaluation's public text (OpenAssistant oasst1 and Anthropic hh-rlhf human turns; docs/engine-decoder.md section 4).

## ShadowTouch.kt (the decoder's touch model)

| constant | value | class | source |
|---|---|---|---|
| ShadowTouch.MIN_LETTER_TAPS | 300.0 | assumption | enough labeled letter taps for a per-key fit (round) |
| ShadowTouch.DEFAULT_SD | 0.30 | assumption | a third of a key; How We Type spread about the printed centers without a person's own offsets: 0.26 across, 0.28 up/down |
| ShadowTouch.TAIL_WEIGHT | TapFieldParams.TOUCH_TAIL_WEIGHT | public | How We Type letter taps: narrow + wide mixture, decision log-loss (docs section "Constants from public data") |
| ShadowTouch.TAIL_SCALE | TapFieldParams.TOUCH_TAIL_SCALE | public | as TAIL_WEIGHT |
| ShadowTouch.SLIP | 0.01 | simulation | public text, typists with and without slips (section "Slips"); How We Type: at most 1.5 % of letter taps land in another letter's central half (an upper bound: labels by alignment) |
| ShadowTouch.SLIP_PRIOR_TAPS | 3000.0 | assumption | weight of the generic share against the device's own count |
| ShadowTouch.AVG_LETTERS | 4.8 | public | letters per word of the public text (4.82) |
| ShadowTouch.AVG_DOUBLES | 0.09 | public | doubled-letter positions per word of the public text (0.093) |

## TapField.kt (the key decision's shapes)

| constant | value | class | source |
|---|---|---|---|
| TapFieldParams.BALANCED_CORE | 0.4 | design | Balanced: the context term fades in from 40 % of the way from a key's center to its edge |
| TapFieldParams.BALANCED_TAPER_END | 0.6 | design | ... and is fully in at 60 % |
| TapFieldParams.BALANCED_CAP | 6.0 | simulation | public text with a typist of the How We Type touch shape: about 1.3 fewer wrong keys per 1,000 taps than 5, every center and area kept (section 113) |
| TapFieldParams.DIGITS_BY_TOUCH | true | design | the key prior has no reliable information about digits (only the flat share of an unknown word): the choice between a digit and another key uses the touch term and at most DIGIT_LEAD of context (section 120) |
| TapFieldParams.PUNCT_BY_TOUCH | true | design | the language source knows no punctuation (about 84 % on the space bar and 4-6 % on the marks after any word that could end), so at a high context weight the bar covers the comma and the period: the marks are decided by touch with at most DIGIT_LEAD of context, like the number row (section 129) |
| TapFieldParams.BAR_OFF_MARKS | true | design | with PUNCT_BY_TOUCH the space bar can never take a touch inside the printed cell of the comma or the period (the user's rule of 2026-12-01): of the 28.1 per 1,000 comma / period taps the 2-nat nudge cost, 27.2 were taps inside the mark's own cell decided as the bar (docs/engine-decoder.md section 132) |
| TapFieldParams.MARK_CONTEXT_LEAD | true | design | with PUNCT_BY_TOUCH comma and period may lead the keys beside them through the context (the user's decision of 2026-12-01 after the anatomy of wrong commas and periods; docs/engine-decoder.md section 141) |
| TapFieldParams.MARK_ALLOWANCE | 2.0 | public | how many nats a mark may lead: the same as the others' lead over a mark (DIGIT_LEAD). How We Type typists on public text, real engine: wrong comma / period per 1,000 28.0 fewer under the realistic bound, 6.1 under the stand-in, letters +0.01, space bar and digits 0; 1 nat gains 17, 3 nats 33 (section 141) |
| TapFieldParams.BASE_START_SPACE | 0.02 | public | base share of the space bar at a word start (the prior's own floor: the public text has none there); with BASE_START_COMMA and BASE_START_PERIOD the B of the base-rate lead (docs section "The base-rate rule for comma and period odds") |
| TapFieldParams.BASE_START_COMMA | 0.00959 | public | base share of the comma at a word start (the prior's floor) |
| TapFieldParams.BASE_START_PERIOD | 0.00959 | public | base share of the period at a word start (the prior's floor) |
| TapFieldParams.BASE_INSIDE_SPACE | 0.19694 | public | share of the space bar among the keys aimed after a letter in 1,500 public typed sentences |
| TapFieldParams.BASE_INSIDE_COMMA | 0.00972 | public | share of the comma among the keys aimed after a letter in the same text |
| TapFieldParams.BASE_INSIDE_PERIOD | 0.01722 | public | share of the period among the keys aimed after a letter in the same text |
| TapFieldParams.DIGIT_LEAD | 2.0 | public | How We Type typists (top-row residuals for digit taps: the public data has no digit taps) on public text: digits decided as a letter 65 to 24 per 1,000 at the learned width, letters 26.9 to 28.0; every digit keeps at least 87 % of its cell at weights 0.5 to 2.0 (section 120) |
| TapFieldParams.FREE_REST_LIMITS | true | design | a word-start prior is broad: Free uses Balanced's cap and core until a key of the word is pressed (section 120) |
| TapFieldParams.FREE_SOFT_REACH | 0.25 | geometry | Free's reach penalty in key pitches: half a pitch past one pitch costs 2 nats |
| TapFieldParams.FREE_SLIVER_MIN | 0.5 | design | Free: a letter whose region would be narrower than 0.5 of a key (3.2 mm on a phone, about where no fingertip aims) has none; the cost 0.18 % of the keyboard's area in the synthetic sweep of `FreeSliverTest` and fewer than one tap in 5,000 in a replay (section 209; 0.45 left strips of 2 mm, 0.6 changed three times as many taps) |
| TapFieldParams.SLIVER_DEFICIT | 2.5 | geometry | a letter is looked at by that guard only if an adjacent letter leads it by this many nats: the slip share (1 to 1.5 %, 4.2 to 4.6 nats) starts to cover a center there and a border slides about 6 px a nat |
| TapFieldParams.SLIVER_DEAD | -1e4 | assumption | numerical: the context term of a covered letter, far below any score |
| TapField.SLIVER_STEP | 0.12 | geometry | grid of the guard's search for a disk in a region, in key pitches (a quarter of the least width finds any region of the least width) |
| TapFieldParams.SOFT_MAX | 40.0 | assumption | numerical bound: a key this far beyond the reach is not looked at |
| TapFieldParams.TOUCH_TAIL_WEIGHT | 0.04 | public | How We Type letter taps (4 % x 4 against 4 % x 3, x 5, x 8: section 102) |
| TapFieldParams.TOUCH_TAIL_SCALE | 4.0 | public | as TOUCH_TAIL_WEIGHT |
| TapFieldParams.MAX_TAIL_WEIGHT | 0.2 | assumption | bound of the option |
| PRUNE_EPS | 1e-6 | design | the margin (nats) a candidate's upper bound must lie below the best score before the candidate is skipped in `TapField.decide`: far above floating-point error in the sums (about 1e-12), far below any difference between scores that decides a key; it changes no decision (OneFieldTest compares with the definition) |
| TapFieldParams.MAX_SLIP | 0.015 | geometry | the largest slip share that keeps every key's center against the widest gap of Free (section "Slips") |
| TapField.KEEP | Int.MIN_VALUE | design | sentinel: a function key keeps the touch |
| TapField.ACROSS | 0.01 | design | how far across a function key's edge (pitches) the point is whose key takes a touch in a learned inset: one pixel or so, so the inset joins that key's region (docs/engine-decoder.md section 210) |
| TapField.SPILL_DEPTH | 0.3 | design | how deep (a fraction of the cell's height or width) a key that has spilled over the key across a function key's edge goes on into the function key at most, its margin there fading into its plain contest with the function key: the bands' depth (`FunctionKeys.INSET_MAX`), which leaves the middle 40 % (docs/engine-decoder.md section 214) |
| TapField.TOPOLOGIES | 4 | assumption | cache size: the neighbor topologies and slip-neighbor lists kept (one per reach and layout in use; the comparison of key-target modes builds every mode in turn) |
| PunctuationPrior.BASE | 0.01 | assumption | generic prior of a punctuation key |

## FunctionKeys.kt (key targets over the function keys)

| constant | value | class | source |
|---|---|---|---|
| FunctionKeys.SHARE_WEIGHT | 300.0 | assumption | pseudo-presses of the starting share of a function key (round; a few days of typing outweigh it) |
| FunctionKeys.BIAS_WEIGHT | 4.0 | assumption | pseudo-slips of the starting correction (round: a handful of slips moves it) |
| FunctionKeys.BIAS_MIN | -2.0 | assumption | bound of the learned correction (nats, about 1 to 7) |
| FunctionKeys.BIAS_MAX | 4.0 | assumption | bound of the learned correction (nats, about 55 to 1); it adds to the context's lead, which has no cap since docs/engine-decoder.md section 212 (`MAX_LEAD`, 2 nats, removed there) |
| FunctionKeys.MIN_SHARE | 1e-4 | design | the floor of the probabilities inside the context term ([TapFieldParams.minProb]) |
| FunctionKeys.AIM_PRIOR | 8.0 | assumption | pseudo-presses at the printed center of a function key's learned aim (docs/engine-decoder.md section 195); as OffsetBuilder.KEY_PRIOR, a letter's key level |
| FunctionKeys.AIM_MAX | 0.5 | design | the learned aim goes at most to the key's bottom edge (half the cell), as the learned letter centers and the marks' vertical part are clamped |
| FunctionKeys.EDGE_BANDS | 3 | design | bands along each edge of a function key whose slips and meant presses are counted (docs/engine-decoder.md section 210) |
| FunctionKeys.EDGE_BAND | 0.1 | design | depth of one band, a fraction of the cell (a tenth of a key: coarse enough for a few dozen presses) |
| FunctionKeys.INSET_MAX | 0.3 | design | the most an edge moves in (the bands' depth): the middle 40 % stays the key's, as Balanced's smooth core (BALANCED_CORE 0.4) |
| FunctionKeys.EDGE_PRIOR | 2.0 | assumption | meant presses assumed in each band: three slips and no meant press are the least that moves an edge |
| FunctionKeys.EMOJI_POWER | 0.6 | public | the emoji key's share at a word start grows with the model's chance p of an emoji to this power (docs/engine-decoder.md section 211): public tweets, the odds that an emoji follows grow with p to the power 0.64, 0.52 and 0.51 for the three models (section 146; as `EmojiWeights.POWER`) |
| FunctionKeys.EMOJI_DOWN | 8.0 | assumption | the least the model's chance makes of the emoji key's share is an eighth (as the strip's `EmojiWeights.MODEL_RANGE_DOWN`): a model sure that no emoji comes is still wrong now and then |
| FunctionKeys.EMOJI_UP | 100.0 | design | no bound in practice (the share's own, 0.5, is): with the strip's 4 the factor's mean fell to about 0.6 where p spreads over three orders of magnitude, and the key would have shrunk everywhere |
| FunctionKeys.EMOJI_USUAL | 6e-5 | public | the starting neutral p: about the median p after a word where the emoji list has an emoji, public tweets (section 146; as `EmojiWeights.USUAL`) |
| FunctionKeys.EMOJI_NORM_WEIGHT | 50.0 | assumption | word starts the starting neutral point weighs as (round: a few minutes of typing outweigh it) |
| FunctionKeys.EMOJI_SCALE | 1e6 | design | p^0.6 is counted in millionths (counters are whole numbers; p^0.6 of 1e-8 is 1.6e-5, 16 millionths) |

## SpaceEdge.kt (the space bar's learned edge)

| constant | value | class | source |
|---|---|---|---|
| SpaceParams.MAX_SHIFT_P | 0.30 | design | the edge moves at most 0.3 key into the letter row |
| SpaceParams.MIN_SPACE_TAPS | 150.0 | assumption | data needed before any move |
| SpaceParams.MIN_LETTER_TAPS | 60.0 | assumption | data needed before any move |
| SpaceParams.MIN_KEY_TAPS | 8.0 | assumption | data needed for one letter's move |
| SpaceParams.TAIL_K | 4.5 | assumption | generous guard ("cautious"); How We Type: 0.04 % of bottom-row letter taps beyond 4.5 spreads |
| SpaceParams.TAIL_K_BOLD | 2.0 | public | How We Type bottom-row letter taps beyond 2 own spreads: 2.1 % (normal: 2.3 %) |
| SpaceParams.MIN_COLUMN_SPACE_TAPS | 5.0 | assumption | nothing to win in a column with fewer expected Space taps |
| SpaceEdgeMode.DEFAULT_PREF | "bold" | design | the default setting |

## HitOffsets.kt (learned key centers)

| constant | value | class | source |
|---|---|---|---|
| OffsetBuilder.KEY_PRIOR | 8.0 | assumption | shrinkage of a key's offset toward its group, in taps |
| OffsetBuilder.GROUP_PRIOR | 20.0 | assumption | shrinkage of a group's offset toward zero, in taps |
| OffsetBuilder.CENTRE_TOLERANCE_PX | 2f | geometry | pixel tolerance of a stored layout |
| OffsetBuilder.SIZE_TOLERANCE_PX | 3f | geometry | pixel tolerance of a stored layout |
| OffsetBuilder.SCALAR_TOLERANCE_PX | 0.5f | geometry | pixel tolerance of a stored layout |
| OffsetBuilder.HALF_LIFE_WEEKS | 1.0 | assumption | how fast older weeks fade; no public data follows one person over weeks |
| OffsetBuilder.MARK_Y | true | simulation | comma and period learn the vertical part of their landing point (the same shrinkage as a letter's key level, no group, never the horizontal part); on the public typists' real space taps as the marks' vertical landing: wrong marks -15.5 [7.6] to -17.0 [8.2] per 1,000 mark taps, letters at most +0.25 [0.16], space bar +0.02 [0.04], digits +0.05 [0.11]; with the marks' vertical landing at the bottom row's own, no change (docs section "Learned vertical positions for comma and period") |

## LiveParams.kt (the live decision's options)

| constant | value | class | source |
|---|---|---|---|
| LiveParams.ALPHA | 1.6 | simulation | section 5.3 |
| LiveParams.MARGIN | 3.0 | simulation | section 5.3 |
| LiveParams.MARGIN_NGRAM | 3.5 | simulation | section 11.2 |
| LiveParams.APOSTROPHE_MARGIN | 2.0 | simulation | section 5.3 |
| LiveParams.UNKNOWN_MARGIN_NGRAM | 2.0 | simulation | section 21 |
| LiveParams.BEAM | 32 | simulation | section 5.5 |
| LiveParams.SPELLING_RATE | 0.03 | simulation | spelling channel sections; public misspelling lists |
| LiveParams.SHORT_UNKNOWN_BONUS | 2.5 | simulation | section 14 |
| LiveParams.SHORT_UNKNOWN_MAX_LEN | 3 | simulation | section 14 |
| LiveParams.CHAT_LETTER_BONUS | 4.0 | simulation | section "Short words" |
| LiveParams.P_OMIT_HYPHEN | 0.2 | simulation | section "Hyphens" |
| LiveParams.P_STRAY_SPACE | 0.001 | assumption | generic round value (section "Stray spaces") |
| LiveParams.JOIN_MARGIN | 4.0 | simulation | public typists (How We Type per-typist simulation, 40 training / 20 held-out typists), section "The constants against public typists"; earlier 5 (section "Stray spaces") |
| LiveParams.P_DOUBLE_SPACE | 0.0005 | assumption | generic round value (double-space period) |
| LiveParams.END_MARGIN | 4.0 | simulation | rule 21 |
| LiveParams.EAGER_SPLIT_MARGIN | -8.0 | simulation | public typists (How We Type per-typist simulation, 60 typists), section "Run-together words"; the gain saturates below about -4, -8 also lets a split whose language-model gain is only 4 nats ("ran over") win |
| LiveParams.EAGER_SPLIT_MIN_LP | -11.2 | simulation | the same: the unigram log probability of a "common" word; -9.5 left out "ate" (-11.08), -11.5 adds only 0.04 false splits per 1,000 words more than -11.2 |
| LiveParams.EAGER_BLOCK_EXEMPT_LP | -8.5 | simulation | public typists, section "A second, large dictionary for the run-together rule": the second vocabulary does not block a split whose every word is at least this common; -7.6 / -8.0 / -8.5 / -9.0 repaired 67.3 / 67.5 / 67.7 / 67.8 % at 0.65 / 0.67 / 0.68 / 0.77 false splits per 1,000 words |
| LiveParams.REAL_WORD_MIN_LP | -12.0 | simulation | public typists (How We Type per-typist simulation, 60 typists), section 166: the unigram log probability from which a typed lexicon word is read without the spelling models; protecting every lexicon word cost the channel-off decoder 0.011 J per 100 tokens (the evaluation's lexicon holds typos), -13 0.007, -12 0.003, -10 nothing |
| LiveParams.EAGER_SPLIT_MIX_RELIEF | (UNKNOWN_MARGIN_NGRAM - EAGER_SPLIT_MARGIN) / ALPHA | design | derived: 6.25 touch nats;  (UNKNOWN_MARGIN_NGRAM - EAGER_SPLIT_MARGIN) / ALPHA: the same relief in the mixture's touch nats |
| LiveParams.RUN_GAPS | 7 | design | section 206: the most gaps (eight words) the run pass reads; a device check typed sentences of seven and eight words with no space (the first value, 5, could not split them) |
| LiveParams.RUN_MIN_GAPS | 3 | simulation | public typists (How We Type per-typist simulation), section 206: for everyone only readings of four words or more come from the run pass, which added 0.004 false splits per 1,000 words (three-word readings add 0.06 to 0.16) |
| LiveParams.RUN_MIN_GAPS_PERSONAL | 2 | simulation | public typists, section 206: with the personal missed-space rate on and high, readings of three words come from the run pass too (words fixed per 1,000 rise 0.4 to 10, false splits 0.05 to 0.18) |
| LiveParams.RUN_POMIT | 0.02 | simulation | public typists, section 206: the price of an omitted space inside the run pass; 0.001 repairs 8 % of four-word runs, 0.02 repairs 58 %, 0.05 adds 5 to 9 points and 0.08 false splits per 1,000 words |
| LiveParams.RUN_POMIT_PER_RATE | 5.0 | assumption | section 206: with a learned rate the run pass's price is 5 times the rate (between RUN_POMIT and RUN_POMIT_MAX); a missed space in a run is far likelier than the rate says (bursts), the factor was not fitted |
| LiveParams.RUN_POMIT_MAX | 0.1 | simulation | public typists, section 206: the price of 0.1 at the rate cap 0.02; 0.1 was the best of the prices tried for the typists who drop 5 % of the spaces |
| LiveParams.RUN_MIN_TAPS | 10 | simulation | public typists, section 206: the shortest typed string the run pass reads for everyone: 8 starts twice as many passes and repairs the same four-word runs (58.3 against 58.2 %) |
| LiveParams.RUN_MIN_TAPS_PERSONAL | 8 | simulation | public typists, section 206: three words of two to three letters are 8 taps; with the personal rate high the cost of the extra passes is accepted |
| LiveParams.RUN_PERSONAL_MIN_RATE | 0.004 | simulation | public typists, section 206 and section 200: the rate the estimator settles at for a typist who leaves out about 1 % of the spaces; the readings of three words cost 0.09 false splits per 1,000 words and fix 0.6 (independent misses) to 3.9 (bursts) |
| LiveParams.RUN_BUDGET_MS | 25.0 | design | section 206: the run pass gives up after 25 ms of wall time (5.3 ms of CPU on average on a server core, 0.1 % of the passes above 20 ms) |
| LiveParams.P_BKSP_LETTER | 0.9 | assumption | round value (section "A Backspace tap read as a missed letter") |

## KeyPriors.kt (key decisions: context weights, caps, preferences)

| constant | value | class | source |
|---|---|---|---|
| KeyPriors.PREF | "vb_key_priors" | design | preference key of the earlier on/off switch (true means Protected, false Off, until the Key targets setting has been chosen) |
| KeyPriors.DEFAULT | false | design | switch default of the earlier on/off switch |
| KeyPriors.MODE_PREF | "vb_key_targets" | design | preference key of the "Key targets" setting (off, protected, balanced or free) |
| KeyPriors.LABELS_PROTECTED_PREF | "vb_key_labels_protected" | design | preference key of "Move key labels" in Protected |
| KeyPriors.LABELS_FREE_PREF | "vb_key_labels_free" | design | preference key of "Move key labels" in Free (Balanced follows it) |
| KeyPriors.LABELS_PROTECTED_DEFAULT | true | design | switch default: labels move in Protected |
| KeyPriors.LABELS_FREE_DEFAULT | true | design | switch default: labels move in Free and Balanced |
| KeyPriors.PAUSE_KEY_PREF | "vb_key_targets_pause_button" | design | preference key of the setting that shows a button to hold the key targets still |
| KeyPriors.PAUSE_KEY_DEFAULT | false | design | switch default: the pause button is hidden |
| KeyPriors.PREF_TOUCH_TAIL | "vb_touch_tail" | design | preference key of the touch term with a tail |
| KeyPriors.DEFAULT_TOUCH_TAIL | false | design | switch default: the touch term with a tail is off (on in generations 1 to 3; docs/engine-decoder.md "A touch term with a tail" and section 123) |
| KeyPriors.PREF_NUMBER_ROW_TOUCH | "vb_number_row_by_touch" | design | preference key of the comparison aid "Number row decided by touch" (docs/engine-decoder.md section 123) |
| KeyPriors.PREF_PUNCT_TOUCH | "vb_punct_by_touch" | design | preference key of the comparison aid "Comma and period decided by touch" (docs/engine-decoder.md section 129) |
| KeyPriors.DEFAULT_NUMBER_ROW_TOUCH | TapFieldParams.DIGITS_BY_TOUCH | design | switch default: on, the number row is decided by touch (the rule since 0.3.1-rc4) |
| KeyPriors.DEFAULT_PUNCT_TOUCH | TapFieldParams.PUNCT_BY_TOUCH | design | switch default: on, comma and period are decided by touch (0.3.2-dev11; a correction, existing installs follow) |
| KeyPriors.PREF_PUNCT_CONTEXT_LEAD | "vb_punct_context_lead" | design | preference key of the switch "Comma and period can grow when likely" (docs/engine-decoder.md section 141) |
| KeyPriors.DEFAULT_PUNCT_CONTEXT_LEAD | TapFieldParams.MARK_CONTEXT_LEAD | design | switch default: on (0.3.2-dev33; defaults generation 6, a correction, existing installs follow) |
| KeyPriors.PREF_MARK_LEARN | "vb_mark_learn" | design | preference key of the switch "Comma and period learn your aim" (docs/engine-decoder.md section 149) |
| KeyPriors.DEFAULT_MARK_LEARN | true | design | switch default: on (rule version 38; a new setting of an unreleased feature: no defaults generation, installs without a stored value read it) |
| KeyPriors.PREF_MARK_GUARD | "vb_mark_guard" | design | preference key of the switch "Guard against stray periods" (docs/engine-decoder.md section 199) |
| KeyPriors.DEFAULT_MARK_GUARD | false | design | switch default: off (a new setting of an unreleased feature, undecided; no defaults generation; not an automatic setting) |
| KeyPriors.PREF_MARK_BACKSPACE | "vb_mark_backspace" | design | preference key of the switch "Backspace removes a period with its space" (docs/engine-decoder.md section 199) |
| KeyPriors.DEFAULT_MARK_BACKSPACE | false | design | switch default: off |
| KeyPriors.PREF_PUNCT_MODEL | "vb_punct_model" | design | preference key of the switch "Comma and period odds from the language model" (docs/engine-decoder.md section 134) |
| KeyPriors.DEFAULT_PUNCT_MODEL | false | design | switch default: off; with it on and a model's word-end odds in the prior, the comma, the period and the space bar take the model's shares of their mass and a mark the model is sure of may lead (a new setting, no install changes; follows) |
| KeyPriors.MARK_LEAD | 3.0 | design | the most (nats) a mark whose model probability is above one half may lead the keys beside it: its log-odds ln(p / (1 - p)) up to this; the bounds 2, 3, 4 and 6 gave the same bench numbers (the allowance never reached its cap: no mark of the benchmark texts passed p = 0.88), so 3 is headroom, not a fit (section 134) |
| KeyPriors.GROUP_LEAD | 3.0 | design | the cap (nats) of the base-rate lead of the space bar over a mark with "Comma and period odds from the language model" on; measured at 2, 3 and 4 (3 against 2: 0.4 per 1,000 comma / period taps, 4 against 3: 0.1: the border moves 6 px per nat) |
| KeyPriors.PREF_FREE_REST_LIMITS | "vb_free_rest_limits" | design | preference key of the comparison aid "Free: Balanced's limits until a word's first key" |
| KeyPriors.DEFAULT_FREE_REST_LIMITS | false | design | switch default: off, Free has no limits at a word start (before 0.3.1-rc4; a correction, docs/engine-decoder.md section 123) |
| KeyPriors.GAMMA_TAIL_PROTECTED | 0.75 | public | How We Type per-typist simulation, 40 training / 20 held-out typists (docs/engine-decoder.md "The constants against public typists") |
| KeyPriors.GAMMA_TAIL_BALANCED | 1.0 | public | How We Type per-typist simulation, 40 training / 20 held-out typists (docs/engine-decoder.md "The constants against public typists") |
| KeyPriors.GAMMA_TAIL_FREE | 1.0 | public | How We Type per-typist simulation, 40 training / 20 held-out typists (docs/engine-decoder.md "The constants against public typists") |
| KeyPriors.GAMMA | 0.5 | simulation | public text, simulated typists (docs/engine-decoder.md section 20): the weight of the rule before the decision function (KeyPriors.RULE, KeyTargetShadow's comparison); the plain touch term's common start until 0.3.2 |
| KeyPriors.GAMMA_PLAIN_PROTECTED | 0.75 | public | How We Type per-typist simulation, 40 training / 20 held-out typists, the plain touch term: fewest wrong letter keys; held out -0.60 per 1,000 against 0.5 (docs/engine-decoder.md "The constants against public typists"; at rest: section 127) |
| KeyPriors.GAMMA_PLAIN_BALANCED | 1.0 | public | the public fit for Balanced (cap 6): held out -5.3 wrong letter keys per 1,000 against 0.5 (docs/engine-decoder.md "The constants against public typists"); 0.55 in 0.3.2-dev1 to dev10; 1.0 since dev11, with comma and period decided by touch and the empty-field tap test relaxed (docs section 129: benchmark, Balanced, bundled source, letters wrong 30.1 at 0.55 -> 25.3 at 1.0, 25.8 -> 22.1 with the model; first tap of a field 44.7 -> 38.9) |
| KeyPriors.GAMMA_PLAIN_FREE | 1.0 | public | as GAMMA_PLAIN_BALANCED, below the public fit for Free (1.25; held out -7.7 per 1,000 against 0.5); 1.0 since dev11 (docs section 129: letters wrong 29.5 at 0.55 -> 23.4 at 1.0, 24.8 -> 19.4 with the model; labels stay put with a flat prior at 1.0 and 1.25 with the marks decided by touch) |
| KeyPriors.CAP_NATS | 3.0 | simulation | public text, simulated typists: the same sweep (docs/engine-decoder.md section 20) |
| KeyPriors.CORE | 0.5 | simulation | public text, simulated typists: the same sweep (docs/engine-decoder.md section 20); the core of a key's cell |
| KeyPriors.UNKNOWN_FLOOR | 0.05 | simulation | public text, simulated typists: the same sweep (docs/engine-decoder.md section 20); floor for a letter the model does not know |
| KeyPriors.REACH | 1.0 | geometry | one letter pitch: the prior may only choose a key whose cell is that close to the touch (docs/engine-decoder.md section 34) |
| KeyPriors.YIELD_REPAIR_MS | 15L | assumption | how long the missing-space repair waits at most for a due prior (milliseconds); a round value for thread scheduling, no data |
| KeyPriors.KEEP | 12 | assumption | number of priors kept for states that may recur or were computed ahead; a round value for the cache, no data |
| KeyPriors.AHEAD_QUEUE | 3 | assumption | number of computations ahead waiting at most; a round value for the queue, no data |
| KeyPriors.THREAD | "vb-key-prior" | design | name of the prior's worker thread |
| KeyPriors.KNOB_FILE | "vb_debug_prior" | design | name of the debug knob file (tests and comparisons only) |
| KeyPriors.AHEAD_ID | -1L | design | sentinel id for a computation ahead |
| KeyPriors.URL_PREF | "vb_offsets_in_url_fields" | design | preference key of "Use my key centers in address fields" |
| KeyPriors.URL_DEFAULT | true | design | switch default: the learned centers are used in web-address fields |
| KeyPriors.URL_MOVE_PREF | "vb_move_keys_in_url_fields" | design | preference key of "Move keys in address fields" |
| KeyPriors.URL_SEARCH_PREF | "vb_url_search_moves" | design | preference key of "Move keys in address-bar searches" (docs/engine-decoder.md section 217) |
| KeyPriors.URL_SEARCH_DEFAULT | true | design | default of that switch: on (the owner's decision when pull request 28 was merged); off is exactly the behavior before that pull request |
| KeyPriors.URL_MOVE_DEFAULT | false | design | switch default: off, an address field keeps static learned centers until the user turns movement on |
| KeyPriors.WHY_NONE | 0 | design | counter code (prior.why.NAME): no reason, the prior was ready |
| KeyPriors.WHY_RUNNING | 1 | design | counter code: the job for the state was computing |
| KeyPriors.WHY_QUEUED | 2 | design | counter code: the state was requested, its job had not started |
| KeyPriors.WHY_SUPERSEDED | 3 | design | counter code: the thread was still busy with the job of a replaced state |
| KeyPriors.WHY_LOCK | 4 | design | counter code: the job waited for the decoder, busy with other work |
| KeyPriors.WHY_REBUILD | 5 | design | counter code: the decoder or the lexicon was being built |
| KeyPriors.WHY_FIELD | 6 | design | counter code: the first tap in a field |
| KeyPriors.WHY_MOVED | 7 | design | counter code: the cursor moved or the context changed outside typing |
| KeyPriors.WHY_NO_TAPS | 8 | design | counter code: no prior possible for the state (unknown word, no taps, taps of several layouts) |
| KeyPriors.WHY_FAILED | 9 | design | counter code: the job failed |
| KeyPriors.WHY_ROLLOVER | 10 | design | counter code: a second finger went down while the first was down, and nothing was computed ahead |
| KeyPriors.WHY_GEOMETRY | 11 | design | counter code: the prior of the state was for another layout |
| KeyPriors.WHY_BEHIND_AHEAD | 12 | design | counter code: the thread was busy computing ahead for another state |
| KeyPriors.CAUSE_OTHER | 0 | design | counter code (prior.ws.cause.NAME): any other cause of a word-start state |
| KeyPriors.CAUSE_SPACE | 1 | design | counter code: a plain Space after a word |
| KeyPriors.CAUSE_SPACE_CORRECTED | 2 | design | counter code: a Space that changed the word (an autocorrection) |
| KeyPriors.CAUSE_PUNCT | 3 | design | counter code: a punctuation mark committed the word |
| KeyPriors.CAUSE_ENTER | 4 | design | counter code: Enter |
| KeyPriors.CAUSE_BACKSPACE | 5 | design | counter code: Backspace |
| KeyPriors.CAUSE_PICK | 6 | design | counter code: a suggestion was picked |
| KeyPriors.CAUSE_FIELD | 7 | design | counter code: a field started or the keyboard was shown |
| KeyPriors.CAUSE_MOVED | 8 | design | counter code: the cursor moved or a word was re-opened |
| KeyPriors.DOWN_MAX_MS | 1500L | assumption | how long a computation ahead for a finger that is down stays valid (milliseconds); a round bound on a cache entry, no data |
| KeyPriors.NOT_IN_PLAY | 0 | design | outcome code for the collector: the prior was not in play |
| KeyPriors.NOT_READY | 1 | design | outcome code: in play but not ready (late or missing) |
| KeyPriors.READY_SAME | 2 | design | outcome code: ready and the key unchanged |
| KeyPriors.READY_CHANGED | 3 | design | outcome code: ready and it changed the key |

## AcronymLike.kt (acronym-like words: the context factor and the decoder's limit)

| constant | value | class | source |
|---|---|---|---|
| AcronymLike.CONTEXT_FACTOR | 0.25 | design | the context weight in an acronym-like word is a quarter of the mode's: a sure wrong prediction (11 nats at weight 1.2 in Free) falls below the touch evidence of a clean tap (about 5 nats at the generic width) and keeps a small say at a border; no data of anyone's typing can choose it (docs section 125) |
| AcronymLike.MIN_CAPITALS | 2 | design | two capitals typed with Shift: one capital is a name's initial or I (docs section 125) |
| AcronymLike.MIN_LEARNED_PREFIX | 2 | assumption | two letters of a learned all-capitals word before its start counts, so that a single first letter does not change every word that begins with it |
| AcronymLike.FAR_NATS_PER_LETTER | -2.0 | geometry | the touch density per tap at the generic width 0.23 key pitches is about +1.1 nats at a key's middle and -2.0 nats at 0.57 pitch: on average a tap at the edge of its key |

## UrlLike.kt (web addresses typed in an ordinary field: the context factor and the token limit)

| constant | value | class | source |
|---|---|---|---|
| UrlLike.CONTEXT_FACTOR | 0.75 | simulation | the context weight inside a web address is three quarters of the mode's: replay of 2,900 real-looking addresses with simulated public typists (docs section 208): -0.73 wrong keys per 1,000 letters in the mode [-1.13, -0.34] against the full weight, +1.78 at 0.25 (the acronym's factor) and +6.16 with no context; the setting is off by default |
| UrlLike.MAX_RUN | 300 | assumption | the longest token read before the cursor; a longer address loses its cue |

## FieldShapes.kt

No numeric constants: its defaults are on/off choices (class design): the machinery classes (private, incognito) keep both parts on, the other classes keep both off, and the web-address row keeps the old defaults of `KeyPriors.URL_DEFAULT` and `KeyPriors.URL_MOVE_DEFAULT`, so a new switch changes nothing until it is flipped. The preference keys (`vb_shapes_*`, `vb_shift_*`) are string literals in the enum, not `const val`s, so there are no registry rows.
