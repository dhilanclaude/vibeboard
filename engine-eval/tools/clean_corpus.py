# SPDX-License-Identifier: GPL-3.0-only
# Cleans the oasst1 and hh-rlhf text into one sentence per line (lower case, a-z and apostrophes), split by source document (90/5/5): train.txt is what the n-gram asset counts.
import sys, os, re, gzip, json, csv, hashlib, glob
RAW = sys.argv[1]; OUT = sys.argv[2]
LIMIT = int(sys.argv[3]) if len(sys.argv) > 3 else 0
SALT = "decdata-v1|"
csv.field_size_limit(10**9)
URL = re.compile(r'https?://\S+|www\.\S+|\b\S+@\S+\.\S+')
FENCE = re.compile(r'```.*?(```|$)', re.S)
INLINE = re.compile(r'`[^`\n]*`')
MDLINK = re.compile(r'\[([^\]]*)\]\([^)]*\)')
SPLIT = re.compile(r'[.?!\n\r]+')
SEPS = str.maketrans({'-': ' ', '–': ' ', '—': ' ', '/': ' ', '_': ' ', '…': '.'})
KEEPNON = str.maketrans({'’': "'", '‘': "'", 'ʼ': "'", '`': "'", '“': ' ', '”': ' ', ' ': ' '})
CLEAN = re.compile(r"[^a-z' ]")
WORD = re.compile(r"^[a-z]+('[a-z]+)?$")
def sentences(text):
    t = text.lower().translate(KEEPNON)
    t = FENCE.sub('\n', t); t = MDLINK.sub(r'\1', t); t = URL.sub(' ', t)
    t = t.translate(SEPS)
    for s in SPLIT.split(t):
        if not s.strip(): continue
        if re.search(r'[0-9]', s): continue
        if re.search(r'[^\x00-\x7f]', s): continue
        s = CLEAN.sub('', s)
        ws = [w.strip("'") for w in s.split()]
        ws = [w for w in ws if w]
        if not 3 <= len(ws) <= 30: continue
        if not all(WORD.match(w) for w in ws): continue
        yield ' '.join(ws)
def split_of(doc):
    h = int.from_bytes(hashlib.sha256((SALT + doc).encode()).digest()[:8], 'big') % 1000
    return 0 if h < SPLITS[0] else (1 if h < SPLITS[1] else 2)
SPLITS = (900, 950)
if len(sys.argv) > 4: SPLITS = (int(sys.argv[4]), int(sys.argv[5]))
def docs():
    # oasst1
    def walk(m, tid):
        if m.get('lang') == 'en' and not m.get('deleted') and m.get('text'):
            yield 'oasst', 'oasst:' + tid, m['text']
        for r in m.get('replies', []) or []:
            yield from walk(r, tid)
    n = 0
    with gzip.open(glob.glob(RAW + '/oasst/*.jsonl.gz')[0], 'rt', encoding='utf-8') as f:
        for line in f:
            o = json.loads(line)
            yield from walk(o['prompt'], o['message_tree_id'])
            n += 1
            if LIMIT and n >= LIMIT: break
    # goemotions (one row per rater; dedupe by comment id)
    seen = set(); n = 0
    for fn in sorted(glob.glob(RAW + '/goemo/goemotions_*.csv')):
        with open(fn, encoding='utf-8', newline='') as f:
            for row in csv.DictReader(f):
                if row['id'] in seen: continue
                seen.add(row['id']); n += 1
                yield 'goemo', 'goemo:' + row['id'], row['text']
                if LIMIT and n >= LIMIT: break
    # hh-rlhf: human turns of 'chosen' only
    n = 0
    for fn in sorted(glob.glob(RAW + '/hh/*.jsonl.gz')):
        with gzip.open(fn, 'rt', encoding='utf-8') as f:
            for line in f:
                c = json.loads(line)['chosen']
                parts = re.split(r'\n\n(Human|Assistant): ', c)
                turns = [(parts[i], parts[i+1]) for i in range(1, len(parts) - 1, 2)]
                hum = [t for r, t in turns if r == 'Human']
                if not hum: continue
                did = 'hh:' + hashlib.sha1(hum[0].encode()).hexdigest()
                for t in hum: yield 'hh', did, t
                n += 1
                if LIMIT and n >= LIMIT: break
os.makedirs(OUT, exist_ok=True)
outs = [open(f'{OUT}/{n}.txt', 'w') for n in ('train', 'dev', 'test')]
seen = set(); stat = {}
doc_split = {}
for src, did, text in docs():
    if src == "goemo": continue   # Reddit comments: the rights of the text itself are not clear, never used for the shipped asset
    k = split_of(did)
    for s in sentences(text):
        st = stat.setdefault((src, k), [0, 0, 0]); st[2] += 1
        if s in seen: continue
        seen.add(s)
        outs[k].write(s + '\n'); st[0] += 1; st[1] += len(s.split())
for o in outs: o.close()
for key in sorted(stat): print(key, 'kept_sent=%d tokens=%d cand=%d' % tuple(stat[key]))
