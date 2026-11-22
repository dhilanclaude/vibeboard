# SPDX-License-Identifier: GPL-3.0-only
# Dumps the words and frequencies (0..255) of one of the keyboard's bundled binary dictionaries (format version 202, app/src/main/assets/dicts/main_*.dict) as
# "word TAB frequency TAB flags" lines, for `EvalMain phonelex dict=...` on the dev VM (the keyboard reads the same file through its native library, which a JVM
# does not have). flags: 1 and 2 are the dictionary's own marks (possibly offensive / not a word); `phonelex` leaves the not-a-word entries out like the keyboard.
# usage: python3 -I dict_dump.py FILE.dict > words.tsv
# Layout, as far as it is needed: header (magic, version, flags, header size at offset 8); then PtNode arrays: a count (1 byte, or 2 if the top bit is set), the
# nodes (flags byte; characters, one byte each, or three bytes below 0x20, a node with several characters ends them with 0x1f; the frequency if terminal; the address of
# its children, 0 to 3 bytes, unsigned, relative to the position of the address field; shortcut list; bigram list), children arrays elsewhere in the file.
import sys
d = open(sys.argv[1], "rb").read()
hs = int.from_bytes(d[8:12], "big")
out = []
sys.setrecursionlimit(10000)

def addr(p, n):
    if n == 0: return None, p
    v = d[p]
    for i in range(1, n): v = (v << 8) | d[p + i]
    return p + v, p + n

def array(pos, prefix):
    p = pos
    c = d[p]; p += 1
    if c & 0x80: c = ((c & 0x7f) << 8) | d[p]; p += 1
    for _ in range(c):
        fl = d[p]; p += 1
        cps = []
        if fl & 0x20:
            while True:
                b = d[p]
                if b == 0x1f: p += 1; break
                if b >= 0x20: cps.append(b); p += 1
                else: cps.append((b << 16) | (d[p + 1] << 8) | d[p + 2]); p += 3
        else:
            b = d[p]
            if b >= 0x20: cps.append(b); p += 1
            else: cps.append((b << 16) | (d[p + 1] << 8) | d[p + 2]); p += 3
        w = prefix + "".join(map(chr, cps))
        prob = None
        if fl & 0x10: prob = d[p]; p += 1
        ch, p = addr(p, (fl >> 6) & 3)
        if fl & 0x08: p += (d[p] << 8) | d[p + 1]
        if fl & 0x04:
            while True:
                bf = d[p]; p += 1
                p += (bf >> 4) & 3
                if not bf & 0x80: break
        if prob is not None: out.append((w, prob, fl & 3))
        if ch is not None: array(ch, w)

array(hs, "")
for w, pr, f in out: print("%s\t%d\t%d" % (w, pr, f))
