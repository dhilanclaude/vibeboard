# SPDX-License-Identifier: GPL-3.0-only
# Table of EvalMain shard results (RESULT lines) with standard errors across shards, and paired differences against a reference label.
# usage: lmexp_sim_analyze.py REFLABEL FILE.res...
import sys, math, collections
ref = sys.argv[1]
shards = []   # list of {label: {k: v}}
for fn in sys.argv[2:]:
    d = {}
    for line in open(fn):
        if line.startswith('RESULT\t'):
            t = line.rstrip('\n').split('\t')
            d[t[1]] = {kv.split('=')[0]: float(kv.split('=')[1]) for kv in t[2].split(';')}
    if d: shards.append(d)
labels = list(shards[0].keys())
M = {
 'wrong %': lambda m: 100*m['wrong']/m['tokens'],
 'false corr %': lambda m: 100*m.get('wrong_changed', 0)/m['typed_correct'],
 'ool changed %': lambda m: 100*m.get('wrong_changed_ool', 0)/max(1, m['typed_correct_ool']),
 'still wrong %': lambda m: 100 - 100*m.get('fixed', 0)/m['typed_wrong'],
 'asked %': lambda m: 100*m.get('m_asked', 0)/m['m_tokens'] if m.get('m_tokens') else float('nan'),
 'calls/100w': lambda m: 100*m.get('m_calls', 0)/m['m_words'] if m.get('m_words') else float('nan'),
 'strings/100w': lambda m: 100*m.get('m_strings', 0)/m['m_words'] if m.get('m_words') else float('nan'),
}
def comb(ms):
    out = collections.defaultdict(float)
    for m in ms:
        for k, v in m.items(): out[k] += v
    return out
def est(label, f, diffref=None):
    per = []
    for s in shards:
        if label not in s or (diffref and diffref not in s): continue
        v = f(s[label]); 
        if diffref: v -= f(s[diffref])
        per.append(v)
    n = len(per); m = sum(per)/n
    se = math.sqrt(sum((x-m)**2 for x in per)/(n-1)/n) if n > 1 else float('nan')
    # pooled (ratio of sums) value for the mean
    pooled = f(comb([s[label] for s in shards if label in s]))
    if diffref: pooled -= f(comb([s[diffref] for s in shards if diffref in s]))
    return pooled, se
tok = sum(s[labels[-1]]['tokens'] for s in shards)
print(f"# {len(shards)} shards, {tok:.0f} tokens per system; value +- standard error across shards")
print("label\t" + "\t".join(M))
for l in labels:
    if l in ('literal', 'hit', 'plain1', 'plain2'): continue
    print(l + "\t" + "\t".join(("%.2f +- %.2f" % est(l, f)) for f in M.values()))
print(f"\n# paired differences against {ref} (same typed streams)")
for l in labels:
    if l == ref or l in ('literal', 'hit', 'plain1', 'plain2'): continue
    cells = []
    for k, f in list(M.items())[:4]:
        e, s = est(l, f, ref); cells.append("%+.2f +- %.2f%s" % (e, s, '*' if abs(e) > 2*s else ''))
    print(l + "\t" + "\t".join(cells))
