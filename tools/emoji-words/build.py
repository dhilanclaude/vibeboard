#!/usr/bin/env python3
# SPDX-License-Identifier: GPL-3.0-only
"""
Builds from the same sources:
  app/src/main/assets/emoji-words-en.txt, the words of "Suggest emojis" (dev.vibeboard.strip.EmojiWords): one line per word or phrase, a tab,
    the one emoji for it, a tab and its strength (tenths). Sorted by the UTF-8 bytes of the word.
  app/src/main/assets/emoji-search-en.txt, the built-in English emoji dictionary (dev.vibeboard.strip.EmojiSearch: emoji search, inline search, descriptions):
    lines "=EMOJI<TAB>NAME" (every emoji of the panel), then one line per search term: the term, then a tab and "EMOJI SCORE" per emoji, best first.

  build.py SOURCES_DIR [--explain WORD ...]

SOURCES_DIR holds the files of sources.txt (downloaded by hand; the sums are checked). preferred-en.txt (next to this file) says which emoji a word with several
good ones gets, and which words get none.
"""
import hashlib, json, os, re, sys, unicodedata
import xml.etree.ElementTree as ET

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
OUT = os.path.join(ROOT, 'app/src/main/assets/emoji-words-en.txt')
SEARCH_OUT = os.path.join(ROOT, 'app/src/main/assets/emoji-search-en.txt')
VS, ZWJ = chr(0xfe0f), chr(0x200d)
MAX_WORDS = 5
MAX_CHARS = 36
MIN_SCORE = 45
MIN_STRENGTH = 1.0
SEARCH_PER_TERM = 40   # emoji kept per search term
SEARCH_BEST = 40       # added to the score of the emoji the word list gives the term


def bare(e): return e.replace(VS, '')


def norm(s):
    s = unicodedata.normalize('NFC', s).lower().replace('’', "'").replace('_', ' ').replace('-', ' ')
    s = re.sub(r'[“”"().,:!?]', ' ', s)
    return re.sub(r'\s+', ' ', s).strip()


def usable(w):
    ws = w.split(' ')
    return (0 < len(ws) <= MAX_WORDS and len(w) <= MAX_CHARS and all(re.fullmatch(r"[^\W\d_]+(?:'[^\W\d_]+)*", x) for x in ws)
            and (len(ws) > 1 or len(w) >= 2) and all(ord(c) < 0x250 for c in w))


def searchable(w):
    """a search term: up to 6 words of letters, digits and apostrophes (search also finds "100" and "1st place")"""
    ws = w.split(' ')
    return 0 < len(ws) <= 6 and len(w) <= 40 and all(re.fullmatch(r"[^\W_]+(?:['&][^\W_]+)*", x) for x in ws) and all(ord(c) < 0x250 for c in w)


def frequencies(d):
    """how common a word is in the keyboard's English dictionary, on its scale (0 to 255, logarithmic)"""
    f = {}
    for line in open(os.path.join(d, 'main_en_US.combined'), encoding='utf-8'):
        m = re.match(r' word=([^,]+),f=(\d+)', line)
        if m: f[m.group(1).lower()] = max(f.get(m.group(1).lower(), 0), int(m.group(2)))
    return f


def check_sources(d):
    for line in open(os.path.join(HERE, 'sources.txt'), encoding='utf-8'):
        line = line.strip()
        if not line or line.startswith('#'): continue
        name, sha, _url = line.split()
        got = hashlib.sha256(open(os.path.join(d, name), 'rb').read()).hexdigest()
        if got != sha: sys.exit(f'{name}: sha256 {got}, expected {sha}')


def keyboard_emojis():
    """the emoji of the keyboard's own panel, in its order and with its spelling (variation selectors), without skin tones"""
    r = {}
    for cat in 'SMILEYS_AND_EMOTION PEOPLE_AND_BODY ANIMALS_AND_NATURE FOOD_AND_DRINK TRAVEL_AND_PLACES ACTIVITIES OBJECTS SYMBOLS FLAGS'.split():
        for line in open(os.path.join(ROOT, 'app/src/main/assets/emoji', cat + '.txt'), encoding='utf-8'):
            e = line.split(' ')[0].strip()
            if e: r.setdefault(bare(e), e)
    return r


def read_preferred():
    words, popular, weak = {}, [], set()
    for line in open(os.path.join(HERE, 'preferred-en.txt'), encoding='utf-8'):
        line = line.rstrip('\n')
        if not line.strip() or line.startswith('#'): continue
        e, rest = line.split(' ', 1)
        if e == 'popular': popular += rest.split()
        elif e == 'weak': weak.update(norm(w) for w in rest.split(','))
        else:
            for w in rest.split(','):
                w = norm(w)
                if w in words: sys.exit(f'preferred-en.txt: "{w}" twice')
                words[w] = e
    missing = [w for w in weak if words.get(w, 'none') == 'none']
    if missing: sys.exit(f'preferred-en.txt: weak, but without an emoji of its own: {missing}')
    return words, popular, weak


def build(d):
    emojis = keyboard_emojis()
    order = {e: i for i, e in enumerate(emojis)}
    preferred, popular, weak = read_preferred()
    pop = {bare(e): i for i, e in enumerate(popular)}
    score = {}   # word -> emoji -> {reason: points}

    def add(word, e, points, why):
        e = bare(e); word = norm(word)
        if e not in emojis or not searchable(word): return
        r = score.setdefault(word, {}).setdefault(e, {})
        r[why] = max(r.get(why, 0), points)

    extra = {}   # search only: word -> emoji -> points (the short codes of flags: "us" is no word to suggest a flag for, but a search term)

    def add_search(word, e, points):
        e = bare(e); word = norm(word)
        if e in emojis and searchable(word): extra.setdefault(word, {})[e] = max(extra.get(word, {}).get(e, 0), points)

    names = {}
    for f in ('cldr_en.xml', 'cldr_en_derived.xml'):
        for a in ET.parse(os.path.join(d, f)).getroot().iter('annotation'):
            e, text = a.get('cp'), a.text or ''
            if a.get('type') == 'tts':
                t = text[6:] if text.startswith('flag: ') else text
                names[bare(e)] = norm(t)
                add(t, e, 100, 'name')
            else:
                for k in text.split('|'): add(k, e, 20, 'keyword')
    for g in json.load(open(os.path.join(d, 'gemoji.json'), encoding='utf-8')):
        flag = g['category'] == 'Flags'
        if not flag: add(g['description'], g['emoji'], 60, 'name2')
        for a in g['aliases']:
            if not (flag and len(a) <= 3): add(a, g['emoji'], 70, 'alias')
            else: add_search(a, g['emoji'], 70)
        for t in g['tags']: add(t, g['emoji'], 30, 'tag')
    for e, ks in json.load(open(os.path.join(d, 'emojilib.json'), encoding='utf-8')).items():
        for i, k in enumerate(ks):
            if bare(e) in emojis and ord(bare(e)[0]) in range(0x1f1e6, 0x1f200) and len(k) <= 3: add_search(k, e, 50); continue
            add(k, e, 50 if i == 0 else max(12, 26 - 2 * i), 'lib')
    # the last word of a short name is what the thing is ("red heart", "dog face"): a little
    for e, n in names.items():
        ws = n.split(' ')
        if 2 <= len(ws) <= 3:
            for w in ws: add(w, e, 10, 'part')

    def total(word, e):
        t = sum(score[word][e].values())
        if e in pop: t += 12 - 8 * pop[e] / max(1, len(pop))
        if len(score[word][e].keys() & {'keyword', 'tag', 'lib'}) >= 2:
            t += 30 / len(score[word])                         # two lists agree: a word that only a few emoji share says more
        n = names.get(e, '')
        if ZWJ in e: t -= 15                              # a sequence (a gender, a family, a job): the plain emoji first
        if n.startswith(('man ', 'woman ', 'men ', 'women ')): t -= 10
        return t

    freq = frequencies(d)

    def strength(w, e, by_hand):
        # how much the word speaks for the emoji: how well it fits, how much the emoji is used, how rare the word is (people write "time" for many reasons, "pizza" for one).
        # One more is twice the weight (EmojiWeights.value).
        r = score.get(w, {}).get(e, {})
        fit = 0.8 if w in weak else 2.6 if by_hand else 2.0 if 'name' in r else 1.6 if 'alias' in r or 'name2' in r else 1.2 if r.get('lib', 0) >= 50 else 0.4
        use = 0 if e not in pop else 1.56 if pop[e] < 25 else 0.9
        common = max(0.0, (max(freq.get(x, 30) for x in w.split(' ')) - 60) / 25) if ' ' not in w else max(0.0, (min(freq.get(x, 30) for x in w.split(' ')) - 60) / 25 - 1)
        return 3 + fit + use - common

    out = {}
    for w in sorted(score):
        if not usable(w): continue                         # a search term only (digits, one letter, long)
        best = max(score[w], key=lambda e: (total(w, e), -order[e]))
        # a word that only single keyword lists know for many emoji says little
        if total(w, best) >= MIN_SCORE: out[w] = best
    for w, e in preferred.items():
        if e == 'none': out.pop(w, None)
        else:
            if bare(e) not in emojis: sys.exit(f'preferred-en.txt: {e} is not in the panel')
            if not usable(w): sys.exit(f'preferred-en.txt: "{w}" cannot be typed as a word')
            out[w] = bare(e)
    by_hand = {w for w, e in preferred.items() if e != 'none'}
    rated = {w: (emojis[e], strength(w, e, w in by_hand)) for w, e in out.items()}
    words = {w: r for w, r in rated.items() if r[1] >= MIN_STRENGTH}
    # search: every term with its emoji, best first; the emoji the word list chose for a word is moved up (the hand choices and the agreement of the lists)
    # (with the emoji the word list gives a word even where no source list does, a hand choice, always first; and the search-only terms, low where the word means more)
    def points(w, e):
        if e in score.get(w, {}): p = total(w, e)
        else: p = (extra.get(w, {}).get(e, 0) if w not in score else min(10, extra.get(w, {}).get(e, 0))) + (12 - 8 * pop[e] / max(1, len(pop)) if e in pop else 0)
        return p + (SEARCH_BEST if out.get(w) == e else 0)
    search = {}
    for w in set(score) | set(extra) | set(words):
        es = set(score.get(w, {})) | set(extra.get(w, {})) | ({out[w]} if w in words else set())
        p = {e: points(w, e) for e in es}
        if w in words: p[out[w]] = max(p[out[w]], max(p.values()) + 1)
        ranked = sorted(es, key=lambda e: (-p[e], order[e]))[:SEARCH_PER_TERM]
        search[w] = [(emojis[e], max(1, round(p[e]))) for e in ranked]
    missing = [e for e in emojis if e not in names]
    if missing: print('no name:', ' '.join(emojis[e] for e in missing), file=sys.stderr)
    return words, score, total, search, {emojis[e]: names[e] for e in emojis if e in names}


def main():
    d = sys.argv[1]
    check_sources(d)
    out, score, total, search, names = build(d)
    if '--explain' in sys.argv:
        for w in sys.argv[sys.argv.index('--explain') + 1:]:
            w = norm(w)
            top = sorted(score.get(w, {}), key=lambda e: -total(w, e))[:5]
            print(w, out.get(w), [(e, round(total(w, e)), score[w][e]) for e in top])
        return
    with open(OUT, 'w', encoding='utf-8', newline='\n') as f:
        for w in sorted(out, key=lambda x: x.encode('utf-8')): f.write(f'{w}\t{out[w][0]}\t{round(out[w][1] * 10)}\n')
    print(len(out), 'words,', len({e for e, _ in out.values()}), 'emoji,', os.path.getsize(OUT), 'bytes')
    with open(SEARCH_OUT, 'w', encoding='utf-8', newline='\n') as f:
        for e, n in names.items(): f.write(f'={e}\t{n}\n')
        for w in sorted(search, key=lambda x: x.encode('utf-8')): f.write(w + ''.join(f'\t{e} {s}' for e, s in search[w]) + '\n')
    print(len(search), 'search terms,', len(names), 'names,', os.path.getsize(SEARCH_OUT), 'bytes')


main()
