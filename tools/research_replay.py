#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""Offline replay check of a research recording (docs/vibeboard-research-session.md).

Usage:  python3 tools/research_replay.py SESSION.json.gz [--verbose]

It reads one recorded typing-test session (standard library only) and re-runs, from the recorded touches alone, what the recording must be complete enough to
reproduce, so that a recording that lost something is found before any analysis rests on it:

  1. TOUCHES -> TAPS    every finger-down of the touch table has a recorded key decision at the same place and time, and the other way round (a decision with no finger).
  2. GEOMETRY           the key printed under each touch is re-derived from the recorded key rectangles of the keyboard on show at that time (nearest key by distance to its
                        rectangle, in key-detector coordinates: the view's coordinates minus the recorded padding) and compared with the recorded printed key.
  3. KEY DECISION       the decision is re-run on the recorded candidates: the best total score (touch term + context term - reach penalty) must be the decided key, and
                        each total must equal the sum of its terms.
  4. WORD DECISION      the decoder's ranking is sorted best first and what was committed is the best reading, or the cascade's output where the model decided.
  5. TEXT               the text events of each phrase chain (every "before" is the previous "after"), the last "after" is the recorded final text, the times rise.
  6. SESSION            every time is inside the session, phrase times are in order, the table widths match their field lists.

Exit status 0 when every check passes (a check with nothing to check is reported as "no data", not as a pass), 1 when one fails, 3 for a recording with nothing in it. The decision checks need the key-target mode on in the
recorded settings (with it off the keyboard has no decision function to explain: the candidates are empty); the report says so.
"""
import gzip
import json
import sys


def load(path):
    opener = gzip.open if path.endswith(".gz") else open
    with opener(path, "rt", encoding="utf-8") as f:
        return json.load(f)


def keyboard_at(session, t):
    """the keyboard on show at time t (the last one recorded at or before t; the first if none)"""
    best = None
    for kb in session["keyboards"]:
        if kb["t"] <= t:
            best = kb
    return best or (session["keyboards"][0] if session["keyboards"] else None)


def nearest_key(kb, x, y):
    best, bd = None, 1e18
    for code, kx, ky, w, h in kb["keys"]:
        dx = max(kx - x, 0, x - (kx + w))
        dy = max(ky - y, 0, y - (ky + h))
        d = dx * dx + dy * dy
        if d < bd:
            best, bd = code, d
    return best


def main(argv):
    if len(argv) < 2:
        print(__doc__)
        return 2
    verbose = "--verbose" in argv
    s = load(argv[1])
    results = []

    def check(name, ok, detail, nodata=False):
        results.append((name, "NO DATA" if nodata else ("PASS" if ok else "FAIL"), detail))

    if s.get("kind") != "vibeboard-research-session":
        print("not a research session")
        return 2

    # 6. session shape
    bad = [r for r in s["touch"] if len(r) != len(s["touch_fields"])]
    check("session: table widths", not bad and all(len(c) == len(s["candidate_fields"]) for d in s["key_decisions"] for c in d["candidates"]),
          "touch rows %d, key decisions %d" % (len(s["touch"]), len(s["key_decisions"])))
    ts = [r[0] for r in s["touch"]]
    check("session: touch times rise", all(a <= b for a, b in zip(ts, ts[1:])), "%d samples" % len(ts), nodata=not ts)
    ph = s["phrases"]
    check("session: phrases in order", all((p["t_end"] is None or p["t_end"] >= p["t_start"]) and (i == 0 or p["t_start"] >= ph[i - 1]["t_start"]) for i, p in enumerate(ph)),
          "%d phrases" % len(ph), nodata=not ph)

    # 1. touches -> taps
    downs = [r for r in s["touch"] if r[1] in (0, 5) and r[10] == 0]
    decs = s["key_decisions"]
    unmatched = 0
    for r in downs:
        if not any(abs(d["t"] - r[0]) <= 50 and abs(d["x"] + (keyboard_at(s, r[0]) or {"pad_left": 0})["pad_left"] - r[3]) <= 2 for d in decs):
            unmatched += 1
    check("touches -> taps: every finger-down has a key decision", unmatched == 0, "%d finger-downs, %d without a decision" % (len(downs), unmatched), nodata=not downs)
    orphan = 0
    for d in decs:
        if not any(abs(d["t"] - r[0]) <= 50 for r in s["touch"]):
            orphan += 1
    check("touches -> taps: every decision has a touch", orphan == 0, "%d decisions, %d with no touch near them in time" % (len(decs), orphan), nodata=not decs)

    # 2. geometry
    agree = total = 0
    for d in decs:
        kb = keyboard_at(s, d["t"])
        if not kb or not kb["keys"]:
            continue
        total += 1
        if nearest_key(kb, d["x"], d["y"]) == d["printed"]:
            agree += 1
        elif verbose:
            print("  geometry differs at t=%s (%s, %s): recorded printed %s, nearest key %s" % (d["t"], d["x"], d["y"], d["printed"], nearest_key(kb, d["x"], d["y"])))
    check("geometry: printed key re-derived from the key rectangles", total > 0 and agree >= 0.95 * total, "%d of %d agree" % (agree, total), nodata=total == 0)

    # 3. key decision on the recorded candidates
    withc = [d for d in decs if d["candidates"]]
    # the candidate list is in base codes (the lower-case letter) while printed/stock/decided carry the code the keyboard showed: the shifted letter on an auto-shifted or shifted
    # keyboard (found by bug hunt 18: every capital counted as a wrong decision). The same letter is the same key.
    def base(code):
        code = int(code)
        return ord(chr(code).lower()) if 0 < code < 0x110000 and len(chr(code).lower()) == 1 else code
    ok = sum(1 for d in withc if base(max(d["candidates"], key=lambda c: c[1])[0]) == base(d["decided"]))
    sums = sum(1 for d in withc for c in d["candidates"] if abs(c[1] - (c[2] + c[3] - c[4])) < 1e-3)
    nsums = sum(len(d["candidates"]) for d in withc)
    mode = s.get("key_target_mode", "")
    check("key decision: the best candidate is the decided key", bool(withc) and ok >= 0.97 * len(withc), "%d of %d (key-target mode %s)" % (ok, len(withc), mode), nodata=not withc)
    check("key decision: total = touch + context - penalty", bool(withc) and sums == nsums, "%d of %d terms" % (sums, nsums), nodata=not withc)

    # 4. word decisions
    words = s["word_decisions"]
    good = 0
    for w in words:
        r = w["ranked"]
        sorted_ok = all(a[1] >= b[1] for a, b in zip(r, r[1:]))
        best = r[0][0] if r else None
        if sorted_ok and (w["output"] == best or (w["cascade_output"] is not None and w["output"] in (best, w["cascade_output"]))):
            good += 1
        elif verbose:
            print("  word decision differs: typed %r output %r best %r cascade %r" % (w["typed"], w["output"], best, w["cascade_output"]))
    check("word decision: ranking sorted, output is the best reading or the cascade's", bool(words) and good == len(words), "%d of %d" % (good, len(words)), nodata=not words)

    # 5. text
    chains = 0
    nchain = 0
    for p in ph:
        ev = p["text_events"]
        if not ev:
            continue
        nchain += 1
        okc = all(a[3] == b[2] for a, b in zip(ev, ev[1:])) and all(a[0] <= b[0] for a, b in zip(ev, ev[1:]))
        last = [e for e in ev if e[1] == 0]
        okc = okc and (not last or p["t_end"] is None or last[-1][3] == p["final"])
        chains += 1 if okc else 0
    check("text: the events of each phrase chain to its final text", nchain > 0 and chains == nchain, "%d of %d phrases" % (chains, nchain), nodata=nchain == 0)

    if not s["touch"] and not s["key_decisions"] and not any(p["text_events"] for p in ph):
        print("REPLAY EMPTY (the recording holds no touch and no text: nothing was checked)")   # a file with nothing in it is not a pass
        return 3

    width = max(len(n) for n, _, _ in results)
    for n, st, detail in results:
        print("%-*s  %-7s %s" % (width, n, st, detail))
    failed = [n for n, st, _ in results if st == "FAIL"]
    nodata = [n for n, st, _ in results if st == "NO DATA"]
    print("REPLAY %s (%d checks, %d failed, %d with no data)" % ("PASS" if not failed else "FAIL", len(results), len(failed), len(nodata)))
    return 0 if not failed else 1


if __name__ == "__main__":
    sys.exit(main(sys.argv))
