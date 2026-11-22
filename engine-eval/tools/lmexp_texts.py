# SPDX-License-Identifier: GPL-3.0-only
# Held-out, properly capitalised evaluation texts for the capitalisation experiment (public text, evaluation only, never committed as data).
# usage: lmexp_texts.py RAWDIR OUTDIR WORDS_PER_TYPE   -> OUTDIR/goemo.txt (casual) and OUTDIR/clean.txt (oasst + hh), one text per line.
# Splits by document with the same hash as clean_corpus.py: goemo uses its dev+test documents, oasst/hh only the test documents.
import sys, os, re, gzip, json, csv, hashlib, glob, random
RAW, OUT, WANT = sys.argv[1], sys.argv[2], int(sys.argv[3])
SALT = "decdata-v1|"
csv.field_size_limit(10**9)
def split_of(doc):
    h = int.from_bytes(hashlib.sha256((SALT + doc).encode()).digest()[:8], 'big') % 1000
    return 0 if h < 900 else (1 if h < 950 else 2)
URL = re.compile(r'https?://\S+|www\.\S+|\S+@\S+\.\S+')
WORD = re.compile(r"[A-Za-z]+(?:'[A-Za-z]+)*")
SENT = re.compile(r'[^.!?]+[.!?]+["\')]*')
TR = str.maketrans({'’': "'", '‘': "'", '“': '"', '”': '"', '–': '-', '—': '-', '…': '...'})
def norm(t):
    t = t.translate(TR); t = re.sub(r'\s+', ' ', t).strip(); return t
def ok(t):
    if not (6 <= len(WORD.findall(t)) <= 45): return False
    if re.search(r'[^\x20-\x7e]', t) or re.search(r'[0-9\[\]`*#_<>{}|\\~^@=+]', t) or URL.search(t): return False
    if not t[0].isupper() or t[-1] not in '.!?"\')': return False
    ws = WORD.findall(t)
    if any(w == 'i' or w.startswith("i'") for w in ws): return False          # a lower-case I form
    caps = [w for w in ws if len(w) >= 2 and w.isupper() and w not in ('OK', 'US', 'UK', 'TV', 'AI', 'PC', 'DVD', 'USA', 'UN', 'EU')]
    if caps: return False                                                      # shouting
    if re.search(r'[.!?]["\')]*\s+[a-z]', t): return False                      # a sentence that starts in lower case
    if re.search(r'\b[a-z]\.[a-z]\b|\.\.\.|--', t): return False
    return True
def units(msg, grp=40):
    for para in re.split(r'\n+', msg):
        para = norm(para)
        if not para: continue
        sents = SENT.findall(para); cur = []; n = 0
        for s in sents:
            s = s.strip(); k = len(WORD.findall(s))
            if cur and n + k > grp:
                yield ' '.join(cur); cur = []; n = 0
            cur.append(s); n += k
        if cur: yield ' '.join(cur)
def goemo():
    seen = set(); res = []
    for fn in sorted(glob.glob(RAW + '/goemo/goemotions_*.csv')):
        with open(fn, encoding='utf-8', newline='') as f:
            for row in csv.DictReader(f):
                if row['id'] in seen: continue
                seen.add(row['id'])
                if split_of('goemo:' + row['id']) == 0: continue
                t = norm(row['text'])
                if ok(t): res.append(t)
    return res
def clean():
    res = []
    def oasst_ok(m): return m.get('lang') == 'en' and not m.get('deleted') and not m.get('synthetic') and m.get('review_result') is not False and m.get('text')
    def walk(m, tid):
        if oasst_ok(m) and split_of('oasst:' + tid) == 2:
            for k, u in enumerate(units(m['text'])):
                if k >= 2: break
                if ok(u): res.append(u)
        for r in m.get('replies', []) or []: walk(r, tid)
    for fn in glob.glob(RAW + '/oasst/*.jsonl.gz'):
        with gzip.open(fn, 'rt', encoding='utf-8') as f:
            for line in f:
                o = json.loads(line); walk(o['prompt'], o['message_tree_id'])
    for fn in sorted(glob.glob(RAW + '/hh/helpful-base*.jsonl.gz')):
        with gzip.open(fn, 'rt', encoding='utf-8') as f:
            for line in f:
                parts = re.split(r'\n\n(Human|Assistant): ', json.loads(line)['chosen'])
                hum = [parts[i + 1] for i in range(1, len(parts) - 1, 2) if parts[i] == 'Human']
                if hum and split_of('hh:' + hashlib.sha1(hum[0].encode()).hexdigest()) == 2:
                    for t in hum:
                        for k, u in enumerate(units(t)):
                            if k >= 1: break
                            if ok(u): res.append(u)
    return res
os.makedirs(OUT, exist_ok=True)
rnd = random.Random(20261122)
for name, fn in (('goemo', goemo), ('clean', clean)):
    allt = sorted(set(fn())); rnd.shuffle(allt)
    out = []; n = 0
    for t in allt:
        if n >= WANT: break
        out.append(t); n += len(WORD.findall(t))
    open(f'{OUT}/{name}.txt', 'w').write('\n'.join(out) + '\n')
    print(name, 'candidates', len(allt), 'chosen texts', len(out), 'words', n)
