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
| TapFieldParams.FREE_SOFT_REACH | 0.25 | geometry | Free's reach penalty in key pitches: half a pitch past one pitch costs 2 nats |
| TapFieldParams.SOFT_MAX | 40.0 | assumption | numerical bound: a key this far beyond the reach is not looked at |
| TapFieldParams.TOUCH_TAIL_WEIGHT | 0.04 | public | How We Type letter taps (4 % x 4 against 4 % x 3, x 5, x 8: section 102) |
| TapFieldParams.TOUCH_TAIL_SCALE | 4.0 | public | as TOUCH_TAIL_WEIGHT |
| TapFieldParams.MAX_TAIL_WEIGHT | 0.2 | assumption | bound of the option |
| TapFieldParams.MAX_SLIP | 0.015 | geometry | the largest slip share that keeps every key's center against the widest gap of Free (section "Slips") |
| TapField.TOPOLOGIES | 4 | assumption | cache size: the neighbor topologies and slip-neighbor lists kept (one per reach and layout in use; the comparison of key-target modes builds every mode in turn) |
| PunctuationPrior.BASE | 0.01 | assumption | generic prior of a punctuation key |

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
| LiveParams.JOIN_MARGIN | 5.0 | simulation | section "Stray spaces" |
| LiveParams.P_DOUBLE_SPACE | 0.0005 | assumption | generic round value (double-space period) |
| LiveParams.END_MARGIN | 4.0 | simulation | rule 21 |
| LiveParams.P_BKSP_LETTER | 0.9 | assumption | round value (section "A Backspace tap read as a missed letter") |
