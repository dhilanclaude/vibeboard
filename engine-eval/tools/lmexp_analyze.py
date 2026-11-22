# SPDX-License-Identifier: GPL-3.0-only
# Statistics for LmExpMain output. usage: lmexp_analyze.py FILE.tsv... ; paired differences with a bootstrap over texts (clusters), 400 resamples.
import sys, random, collections, math
CONDS = ["a", "b", "c", "c1", "c2", "d", "cs", "cs1"]
docs = collections.defaultdict(lambda: collections.defaultdict(list))   # type -> (id) -> rows
costs = collections.defaultdict(lambda: collections.defaultdict(lambda: [0]*5))
for fn in sys.argv[1:]:
    for line in open(fn):
        t = line.rstrip('\n').split('\t')
        if t[0] == 'P':
            r = {'cls': t[4], 'cap': int(t[6]), 'inlex': int(t[8]), 'c': {}}
            for i, c in enumerate(CONDS):
                b = 9 + 8*i; assert t[b] == c
                r['c'][c] = (float(t[b+1]), float(t[b+2]), int(t[b+3]), int(t[b+4]), int(t[b+5]), int(t[b+6]), int(t[b+7]))
            docs[t[1]][int(t[2])].append(r)
        elif t[0] == 'C':
            for j in range(5): costs[t[1]][t[3]][j] += int(t[4+j])
rnd = random.Random(1)
def per_doc(rows, f):
    """f(row) -> list of numbers; returns per-doc sums"""
    out = []
    for d, rs in rows.items():
        s = None
        for r in rs:
            v = f(r)
            s = v[:] if s is None else [x + y for x, y in zip(s, v)]
        out.append(s)
    return out
def boot(docsums, stat, reps=400):
    n = len(docsums); k = len(docsums[0]); est = stat([sum(d[i] for d in docsums) for i in range(k)]); vs = []
    for _ in range(reps):
        tot = [0.0]*k
        for _ in range(n):
            d = docsums[rnd.randrange(n)]
            for i in range(k): tot[i] += d[i]
        vs.append(stat(tot))
    m = sum(vs)/len(vs); se = math.sqrt(sum((v-m)**2 for v in vs)/(len(vs)-1))
    return est, se
def sel(rows, cls=None):
    return {d: [r for r in rs if cls is None or r['cls'] in cls] for d, rs in rows.items()}
def metrics_table(tp, rows, label):
    print(f"\n## {tp} {label}: positions {sum(len(v) for v in rows.values())}, texts {len(rows)}; top-1 positions (true word in lexicon) {sum(r['inlex'] for v in rows.values() for r in v)}")
    print("cond\tmean lp (lower form)\tmean lp (best of lower/Title)\ttop-1 lower\ttop-1 best")
    for c in CONDS:
        ds = per_doc(rows, lambda r: [r['c'][c][0], r['c'][c][1], 1, r['c'][c][2] if r['inlex'] else 0, r['c'][c][3] if r['inlex'] else 0, 1 if r['inlex'] else 0])
        ds = [d for d in ds if d]
        l, ls = boot(ds, lambda s: s[0]/s[2]); b, bs = boot(ds, lambda s: s[1]/s[2])
        t1, t1s = boot(ds, lambda s: 100*s[3]/s[5]); t2, t2s = boot(ds, lambda s: 100*s[4]/s[5])
        print(f"{c}\t{l:.3f} +- {ls:.3f}\t{b:.3f} +- {bs:.3f}\t{t1:.1f} +- {t1s:.1f}\t{t2:.1f} +- {t2s:.1f}")
    print("paired differences (first minus second), mean +- SE; * = more than 2 SE from zero")
    print("pair\tdlp lower\tdlp best\td top-1 lower (pts)\td top-1 best (pts)")
    for x, y in [("b","a"),("c","a"),("c","b"),("c1","b"),("c2","b"),("d","b"),("d","c"),("cs","b"),("cs1","b"),("c1","c"),("cs1","c1")]:
        def f(r): return [r['c'][x][0]-r['c'][y][0], r['c'][x][1]-r['c'][y][1], 1, (r['c'][x][2]-r['c'][y][2]) if r['inlex'] else 0, (r['c'][x][3]-r['c'][y][3]) if r['inlex'] else 0, 1 if r['inlex'] else 0]
        ds = [d for d in per_doc(rows, f) if d]
        res = [boot(ds, lambda s: s[0]/s[2]), boot(ds, lambda s: s[1]/s[2]), boot(ds, lambda s: 100*s[3]/s[5]), boot(ds, lambda s: 100*s[4]/s[5])]
        print(f"{x}-{y}\t" + "\t".join(f"{e:+.3f} +- {s:.3f}{'*' if abs(e) > 2*s else ''}" for e, s in res))
def caps(tp, rows):
    rows = sel(rows, "N")
    print(f"\n## {tp}: capitals on mid-sentence words (class N: not a sentence start, not an I form): original capitals {sum(r['cap'] for v in rows.values() for r in v)} of {sum(len(v) for v in rows.values())}")
    print("cond\tcapitals chosen\tprecision %\trecall %\texact-form recall %")
    for c in ["a","b","c","c1","c2","cs","cs1"]:
        ds = [d for d in per_doc(rows, lambda r: [r['c'][c][4], r['cap'], r['c'][c][4] and r['cap'], r['cap'] and r['c'][c][5]]) if d]
        ch = sum(d[0] for d in ds); 
        p, ps = boot(ds, lambda s: 100*s[2]/max(1, s[0])); rc, rcs = boot(ds, lambda s: 100*s[2]/s[1]); ex, exs = boot(ds, lambda s: 100*s[3]/s[1])
        print(f"{c}\t{ch}\t{p:.1f} +- {ps:.1f}\t{rc:.1f} +- {rcs:.1f}\t{ex:.1f} +- {exs:.1f}")
def cost(tp, rows):
    w = sum(len(v) + 1 for v in rows.values())
    print(f"\n## {tp}: cost of building the context, per word of text ({w} words; sentence starts and I forms need no scoring)")
    print("cond\tmodel calls/word\tvariant strings scored/word\tvariant tokens scored/word\tshare of words with a capital chosen %")
    for c, v in sorted(costs[tp].items()):
        words, calls, strs, toks, capn = v
        print(f"{c}\t{calls/w:.3f}\t{strs/w:.3f}\t{toks/w:.3f}\t{100*capn/max(1,words):.1f}")
for tp in sorted(docs):
    rows = docs[tp]
    metrics_table(tp, rows, "all positions")
    metrics_table(tp, sel(rows, "N"), "mid-sentence words only (class N)")
    caps(tp, rows); cost(tp, rows)
if len(docs) > 1:
    allrows = {(tp, d): v for tp in docs for d, v in docs[tp].items()}
    metrics_table("both", allrows, "all positions")
