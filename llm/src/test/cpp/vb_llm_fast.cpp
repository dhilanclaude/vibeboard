// SPDX-License-Identifier: GPL-3.0-only
// Host bench and equivalence tool for the speed of the Vibeboard LLM core (x86-64 Linux, real model file).
//   vb_llm_fast MODEL [--threads N] [--strategy 0..4] [--words N] [--pred PCT] [--shadow EVERY] typing
//   vb_llm_fast MODEL [--threads N] [--strategy 0..4] dump OUTFILE
// typing: the keyboard's request pattern on a synthetic text, letter by letter. Per word: the context after the previous word (what the prefetch or
//         the prediction evaluates), the next-word prediction (24 words) for PCT percent of the words, then after every key from the second letter a
//         decision request (set_context with the partial word, then the whole-word scores of the typed string and a few completions and one typo),
//         and a shadow scoring of 12 candidates every EVERY words. Prints per kind: calls, ms (mean, p50, p90), decodes, rows, memo hits, and the split
//         of the scoring time (tokenize, copy, decode, post).
// dump:   fixed contexts times fixed candidate sets: every number a decision or a prediction reads (whole-word score, first-token score, the four
//         word-end odds, token count, the next-token top list), printed with 9 digits. Two builds are the same when the files are.
//         Use --strategy 3 (flat) or 1 (batched) for a comparison between builds: the default strategy (cost) picks flat or batched from measured
//         decode times, and the two shapes differ by about 1e-3 in the word-end odds of a Q8_0 model.
// dumpcmp A B TOL: vb_llm_fast dumpcmp A.txt B.txt 1e-5   compares two dump files (no model needed); exit 0 when all numbers are within TOL.
// stats:  the vectorized row statistics against the scalar reference on synthetic logits rows (exit 0 when within 1e-5), and the time of each.
#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <ctime>
#include <map>
#include <random>
#include <string>
#include <vector>

#include "../../main/cpp/vb_llm.h"

using namespace vb;

static double now_ms() {
    using namespace std::chrono;
    return duration<double, std::milli>(steady_clock::now().time_since_epoch()).count();
}

// Generic English sentences written for this tool (no user data).
static const char *TEXT[] = {
    "Hey, are you free tonight? I was thinking we could grab dinner at that new place downtown.",
    "Sure, what time works for you? I have a meeting until five but after that I am totally free.",
    "Let me check with Sarah first because she said something about a birthday party this weekend.",
    "Okay sounds good, just let me know and I will make a reservation for the three of us.",
    "I think the traffic will be terrible on Friday, so maybe we should leave a little earlier than usual.",
    "Thanks for sending the report yesterday, I read it on the train and had a few questions about the budget.",
    "Could you please forward the schedule to everyone on the team before tomorrow morning?",
    "The weather looks nice for the weekend, so we might go hiking if the rain stays away.",
    "I really appreciate your help with moving the furniture, it would have taken me all day alone.",
    "Do you remember the name of that restaurant we went to last summer near the beach?",
    "My phone battery is almost dead, so if I do not answer right away I will call you later tonight.",
    "We should probably start planning the trip soon, flights get expensive when you wait too long.",
    "Happy birthday! I hope you have a wonderful day and get to relax with your family and friends.",
    "I will be there in about ten minutes, please save me a seat near the window if you can.",
    "That movie was much better than I expected, the ending was a surprise and the music was great.",
    "Please remember to bring your laptop and the charger because the conference room does not have enough outlets.",
};
static const int N_TEXT = (int)(sizeof(TEXT) / sizeof(TEXT[0]));

static std::vector<std::string> words_of(const std::string &s) {
    std::vector<std::string> w;
    size_t i = 0;
    while (i < s.size()) {
        while (i < s.size() && s[i] == ' ') i++;
        size_t j = i;
        while (j < s.size() && s[j] != ' ') j++;
        if (j > i) w.push_back(s.substr(i, j - i));
        i = j;
    }
    return w;
}
static std::string strip(const std::string &w) {
    size_t a = 0, b = w.size();
    while (a < b && std::strchr(",.!?;:\"()", w[a])) a++;
    while (b > a && std::strchr(",.!?;:\"()", w[b - 1])) b--;
    return w.substr(a, b - a);
}
static std::string lower(std::string w) { for (char &c : w) c = (char)std::tolower((unsigned char)c); return w; }

static double pct(std::vector<double> v, double q) {
    if (v.empty()) return 0;
    std::sort(v.begin(), v.end());
    return v[std::min(v.size() - 1, (size_t)(q * (double)v.size()))];
}
static double mean(const std::vector<double> &v) { double s = 0; for (double x : v) s += x; return v.empty() ? 0 : s / (double)v.size(); }

struct Acc {
    const char *name;
    std::vector<double> ms, ctx_ms, ctx_tok, cands, uniq, decodes, rows, hits, tok, copy, dec, post, nodes;
    void add(double total, const ContextStats &cs, const ScoreStats &ss) {
        ms.push_back(total); ctx_ms.push_back(cs.ms); ctx_tok.push_back(cs.n_evaluated);
        cands.push_back(ss.candidates); uniq.push_back(ss.unique); decodes.push_back(ss.decodes); rows.push_back(ss.rows); hits.push_back(ss.memo_hits);
        tok.push_back(ss.ms_tokenize); copy.push_back(ss.ms_copy); dec.push_back(ss.ms_decode); post.push_back(ss.ms_post); nodes.push_back(ss.nodes);
    }
    void print() const {
        std::printf("%-9s calls %5zu | ms mean %6.2f p50 %6.2f p90 %6.2f | ctx ms %5.2f tok %4.2f | cands %5.2f unique %5.2f memo hits %4.2f decodes %4.2f rows %5.2f | score ms: tokenize %5.3f copy %5.3f decode %6.2f post %5.3f\n",
                    name, ms.size(), mean(ms), pct(ms, .5), pct(ms, .9), mean(ctx_ms), mean(ctx_tok), mean(cands), mean(uniq), mean(hits), mean(decodes), mean(rows),
                    mean(tok), mean(copy), mean(dec), mean(post));
    }
};

static double cpu_ms() {
    timespec ts;
    clock_gettime(CLOCK_PROCESS_CPUTIME_ID, &ts);
    return (double)ts.tv_sec * 1e3 + (double)ts.tv_nsec / 1e6;
}

static int run_typing(Llm &m, int n_words, int pred_pct, int shadow_every) {
    std::string text;
    for (int i = 0; i < N_TEXT; i++) text += std::string(TEXT[i]) + " ";
    std::vector<std::string> all = words_of(text);
    std::map<std::string, int> freq;
    for (const std::string &w : all) freq[lower(strip(w))]++;
    std::vector<std::pair<int, std::string>> vocab;
    for (auto &kv : freq) vocab.push_back({-kv.second, kv.first});
    std::sort(vocab.begin(), vocab.end());
    std::mt19937 rng(7);
    Acc ctx{"context"}, pred{"predict"}, dec{"decision"}, shad{"shadow"};
    std::string before;
    const int warm = 20;
    double cpu0 = -1;
    int done = 0;
    for (size_t k = 0; k < all.size() && done < n_words + warm; k++) {
        std::string w = strip(all[k]);
        std::string raw = all[k];
        const bool measure = done >= warm;
        if (done == warm && cpu0 < 0) cpu0 = cpu_ms();
        Acc dummy{"x"};
        // the context after the previous word (prefetch)
        {
            double t0 = now_ms();
            ContextStats cs;
            if (m.set_context(before, &cs) != Status::Ok) { std::fprintf(stderr, "context failed\n"); return 1; }
            ScoreStats ss;
            (measure ? ctx : dummy).add(now_ms() - t0, cs, ss);
        }
        if ((int)(rng() % 100) < pred_pct) {
            double t0 = now_ms();
            ContextStats cs;
            m.set_context(before, &cs);
            std::vector<TokenLp> top;
            m.top_tokens(24, true, top);
            std::vector<std::string> pw;
            for (const TokenLp &t : top) {
                std::string p = m.piece(t.tok);
                size_t a = p.find_first_not_of(' ');
                if (a != std::string::npos) pw.push_back(p.substr(a));
            }
            std::vector<WordScore> r;
            ScoreStats ss;
            if (!pw.empty()) m.score_words(pw, r, &ss);
            (measure ? pred : dummy).add(now_ms() - t0, cs, ss);
        }
        std::string lw = lower(w);
        for (size_t len = 2; len <= lw.size(); len++) {
            std::string typed = lw.substr(0, len);
            std::vector<std::string> c = {typed};
            for (auto &pv : vocab) {
                if (c.size() >= 4) break;
                if (pv.second.size() > typed.size() && pv.second.compare(0, typed.size(), typed) == 0) c.push_back(pv.second);
            }
            if (len >= 3) { std::string t = typed; std::swap(t[len - 1], t[len - 2]); if (t != typed) c.push_back(t); }
            double t0 = now_ms();
            ContextStats cs;
            std::string ctxtext = before + typed;
            if (m.set_context(ctxtext, &cs) != Status::Ok) { std::fprintf(stderr, "context failed\n"); return 1; }
            std::vector<WordScore> r;
            ScoreStats ss;
            if (m.score_words(c, r, &ss) != Status::Ok) { std::fprintf(stderr, "score failed\n"); return 1; }
            (measure ? dec : dummy).add(now_ms() - t0, cs, ss);
        }
        // the committed word is part of the context from now on
        before += raw + " ";
        if (before.size() > 900) before = before.substr(before.size() - 900);
        if (shadow_every > 0 && done % shadow_every == 0) {
            double t0 = now_ms();
            ContextStats cs;
            std::string prev = before.substr(0, before.size() - raw.size() - 1);
            m.set_context(prev, &cs);
            std::vector<std::string> sc = {lw, lw + "s", lw + "ing", lw + "ed", lw + "ly"};
            for (int i = 0; i < 7; i++) sc.push_back(vocab[(size_t)(rng() % vocab.size())].second);
            std::vector<WordScore> r;
            ScoreStats ss;
            m.score_words(sc, r, &ss);
            (measure ? shad : dummy).add(now_ms() - t0, cs, ss);
            m.set_context(before, nullptr);
        }
        done++;
    }
    std::printf("== TYPING: %d words, threads=%d strategy=%d predictions %d%% shadow 1/%d\n", n_words, m.threads(), (int)m.strategy(), pred_pct, shadow_every);
    ctx.print(); pred.print(); dec.print(); shad.print();
    double a, b;
    m.cost_estimate(a, b);
    std::printf("decode cost model: %.2f ms + %.3f ms per row\n", a, b);
    const double per_word = (mean(ctx.ms) * (double)ctx.ms.size() + mean(pred.ms) * (double)pred.ms.size() + mean(dec.ms) * (double)dec.ms.size() +
                             mean(shad.ms) * (double)shad.ms.size()) / (double)std::max<size_t>(1, ctx.ms.size());
    std::printf("model ms per word: %.2f (decision requests per word %.2f)\n", per_word, (double)dec.ms.size() / (double)std::max<size_t>(1, ctx.ms.size()));
    std::printf("process CPU ms per word (all threads, whole measured phase): %.2f\n", (cpu_ms() - cpu0) / (double)std::max<size_t>(1, ctx.ms.size()));
    return 0;
}

// ---- dump: every number the app reads ----
static int run_dump(Llm &m, const char *outpath) {
    FILE *f = std::fopen(outpath, "w");
    if (!f) return 1;
    std::string text;
    for (int i = 0; i < N_TEXT; i++) text += std::string(TEXT[i]) + " ";
    std::vector<std::string> all = words_of(text);
    std::map<std::string, int> freq;
    for (const std::string &w : all) freq[lower(strip(w))]++;
    std::vector<std::string> vocab;
    for (auto &kv : freq) vocab.push_back(kv.first);
    std::mt19937 rng(99);
    std::string before;
    int id = 0;
    for (size_t k = 0; k < all.size(); k++) {
        std::string w = lower(strip(all[k]));
        for (int phase = 0; phase < 3; phase++) {
            // phase 0: the word's first letters typed; 1: the whole word typed; 2: a shadow-like set after the word
            std::string typed = phase == 0 ? w.substr(0, std::min<size_t>(2, w.size())) : phase == 1 ? w : "";
            std::vector<std::string> c;
            if (phase < 2) {
                c.push_back(typed);
                for (const std::string &v : vocab) if (c.size() < 5 && v.size() > typed.size() && v.compare(0, typed.size(), typed) == 0) c.push_back(v);
                if (typed.size() >= 3) { std::string t = typed; std::swap(t[t.size() - 1], t[t.size() - 2]); c.push_back(t); }
                c.push_back("Test"); c.push_back("don't"); c.push_back("naive"); c.push_back("e-mail");
            } else {
                c = {w, w + "s", w + "ing", "the", "and", "I'm", "x", "Wednesday", "caf\xC3\xA9"};
                for (int i = 0; i < 4; i++) c.push_back(vocab[(size_t)(rng() % vocab.size())]);
            }
            ContextStats cs;
            std::string ctxt = phase == 2 ? before + all[k] + " " : before + typed;
            if (m.set_context(ctxt, &cs) != Status::Ok) { std::fprintf(stderr, "context failed\n"); return 1; }
            std::vector<WordScore> r;
            ScoreStats ss;
            if (m.score_words(c, r, &ss) != Status::Ok) { std::fprintf(stderr, "score failed\n"); return 1; }
            for (size_t i = 0; i < c.size(); i++)
                std::fprintf(f, "S %d %zu %.9g %.9g %.9g %.9g %.9g %.9g %d\n", id, i, r[i].lp, r[i].first_lp, r[i].end_c, r[i].end_p, r[i].end_s, r[i].end_e, r[i].n_tokens);
            if (phase == 2) {
                std::vector<TokenLp> top;
                m.top_tokens(24, true, top);
                for (size_t i = 0; i < top.size(); i++) std::fprintf(f, "T %d %zu %d %.9g\n", id, i, (int)top[i].tok, top[i].lp);
                std::fprintf(f, "E %d %.9g\n", id, m.emoji_start());
            }
            id++;
        }
        before += all[k] + " ";
        if (before.size() > 900) before = before.substr(before.size() - 900);
    }
    std::fclose(f);
    std::printf("dump written: %d request sets\n", id);
    return 0;
}

// stats: row_stats (vectorized) against row_stats_reference (scalar double) on synthetic logits rows of several shapes
// dumpcmp A B TOL: two dump files of the same contexts (made by two builds, same --strategy): integer fields (token counts, token ids) must be equal,
// every number within TOL (absolute). Prints the largest differences; exit 0 only when all is within TOL.
static int run_dumpcmp(const char *a, const char *b, double tol) {
    FILE *fa = std::fopen(a, "r"), *fb = std::fopen(b, "r");
    if (!fa || !fb) { std::fprintf(stderr, "cannot open the dump files\n"); return 2; }
    char la[512], lb[512];
    long lines = 0, intdiff = 0;
    double mx = 0;
    while (std::fgets(la, sizeof la, fa) && std::fgets(lb, sizeof lb, fb)) {
        lines++;
        char ta = la[0];
        if (ta != lb[0]) { intdiff++; continue; }
        int ida, idb, ia, ib;
        double v[6], w[6];
        int na = 0, nb = 0;
        if (ta == 'S') {
            int ka, kb;
            na = std::sscanf(la, "S %d %d %lf %lf %lf %lf %lf %lf %d", &ida, &ia, &v[0], &v[1], &v[2], &v[3], &v[4], &v[5], &ka);
            nb = std::sscanf(lb, "S %d %d %lf %lf %lf %lf %lf %lf %d", &idb, &ib, &w[0], &w[1], &w[2], &w[3], &w[4], &w[5], &kb);
            if (na != 9 || nb != 9 || ida != idb || ia != ib || ka != kb) { intdiff++; continue; }
            for (int k = 0; k < 6; k++) {
                if (std::isinf(v[k]) || std::isinf(w[k])) { if (v[k] != w[k]) intdiff++; continue; }
                mx = std::max(mx, std::fabs(v[k] - w[k]));
            }
        } else if (ta == 'T') {
            int tka, tkb;
            na = std::sscanf(la, "T %d %d %d %lf", &ida, &ia, &tka, &v[0]);
            nb = std::sscanf(lb, "T %d %d %d %lf", &idb, &ib, &tkb, &w[0]);
            if (na != 4 || nb != 4 || ida != idb || ia != ib || tka != tkb) { intdiff++; continue; }
            mx = std::max(mx, std::fabs(v[0] - w[0]));
        } else if (ta == 'E') {
            na = std::sscanf(la, "E %d %lf", &ida, &v[0]);
            nb = std::sscanf(lb, "E %d %lf", &idb, &w[0]);
            if (na != 2 || nb != 2 || ida != idb) { intdiff++; continue; }
            mx = std::max(mx, std::fabs(v[0] - w[0]));
        }
    }
    const bool more = std::fgets(la, sizeof la, fa) || std::fgets(lb, sizeof lb, fb);
    const bool ok = !more && intdiff == 0 && mx <= tol;
    std::printf("dumpcmp: %ld lines, %ld integer or shape differences, largest numeric difference %.3g (bound %.3g): %s\n", lines, intdiff, mx, tol, ok ? "PASS" : "FAIL");
    return ok ? 0 : 1;
}

#ifdef VB_LLM_ROWSTATS
static int run_stats(Llm &m) {
    const int n = m.vocab_size();
    std::mt19937 rng(5);
    std::normal_distribution<float> g(0.0f, 1.0f);
    double mx_lse = 0, mx_end = 0, mx_odds = 0;
    int rows = 0;
    for (float scale : {0.5f, 1.0f, 2.0f, 3.0f, 5.0f}) {
        for (float peak : {0.0f, 4.0f, 10.0f, 20.0f}) {
            for (int rep = 0; rep < 20; rep++) {
                std::vector<float> l((size_t)n);
                for (int i = 0; i < n; i++) l[(size_t)i] = g(rng) * scale - 3.0f;
                for (int k = 0; k < 6; k++) l[rng() % (unsigned)n] += peak;
                float a = 0, ea = 0, b = 0, eb = 0, oa[4], ob[4];
                m.row_stats_fast(l.data(), a, ea, oa);
                m.row_stats_reference(l.data(), b, eb, ob);
                mx_lse = std::max(mx_lse, (double)std::fabs(a - b));
                if (std::isfinite(ea) && std::isfinite(eb)) mx_end = std::max(mx_end, (double)std::fabs(ea - eb));
                for (int k = 0; k < 4; k++) mx_odds = std::max(mx_odds, (double)std::fabs(oa[k] - ob[k]));
                rows++;
            }
        }
    }
    std::printf("stats: %d synthetic rows (vocabulary %d): max |lse diff| %.3g, max |end log-prob diff| %.3g, max |odds diff| %.3g\n", rows, n, mx_lse, mx_end, mx_odds);
    // speed
    std::vector<float> l((size_t)n);
    for (int i = 0; i < n; i++) l[(size_t)i] = g(rng) * 2.0f - 3.0f;
    float a, ea, oa[4];
    double t0 = now_ms();
    for (int r = 0; r < 2000; r++) m.row_stats_fast(l.data(), a, ea, oa);
    double t1 = now_ms();
    for (int r = 0; r < 2000; r++) m.row_stats_reference(l.data(), a, ea, oa);
    double t2 = now_ms();
    std::printf("stats: per row %.4f ms vectorized, %.4f ms reference (%.1fx)\n", (t1 - t0) / 2000, (t2 - t1) / 2000, (t2 - t1) / (t1 - t0));
    const bool ok = mx_lse < 1e-5 && mx_end < 1e-5 && mx_odds < 1e-5;
    std::printf("stats: %s (bound 1e-5 on the log-normalizer, the word-end log-probability and the four odds)\n", ok ? "PASS" : "FAIL");
    return ok ? 0 : 1;
}
#endif

int main(int argc, char **argv) {
    if (argc < 2) { std::fprintf(stderr, "usage: %s MODEL [--threads N] [--strategy 0..4] [--words N] [--pred PCT] [--shadow EVERY] typing | dump FILE\n", argv[0]); return 2; }
    if (!std::strcmp(argv[1], "dumpcmp") && argc >= 5) return run_dumpcmp(argv[2], argv[3], std::atof(argv[4]));
    std::string path = argv[1], mode, arg;
    Config cfg;
    cfg.n_threads = 4;
    cfg.strategy = Strategy::Cost;
    int n_words = 150, pred_pct = 25, shadow_every = 4;
    for (int i = 2; i < argc; i++) {
        if (!std::strcmp(argv[i], "--threads") && i + 1 < argc) cfg.n_threads = std::atoi(argv[++i]);
        else if (!std::strcmp(argv[i], "--strategy") && i + 1 < argc) cfg.strategy = (Strategy)std::atoi(argv[++i]);
        else if (!std::strcmp(argv[i], "--words") && i + 1 < argc) n_words = std::atoi(argv[++i]);
        else if (!std::strcmp(argv[i], "--pred") && i + 1 < argc) pred_pct = std::atoi(argv[++i]);
        else if (!std::strcmp(argv[i], "--shadow") && i + 1 < argc) shadow_every = std::atoi(argv[++i]);
        else if (mode.empty()) mode = argv[i];
        else arg = argv[i];
    }
    Llm m;
    std::string err;
    if (!m.load(path, cfg, &err)) { std::fprintf(stderr, "load failed: %s\n", err.c_str()); return 1; }
#ifdef VB_LLM_ROWSTATS
    if (mode == "stats") return run_stats(m);
#endif
    if (mode == "typing") return run_typing(m, n_words, pred_pct, shadow_every);
    if (mode == "dump" && !arg.empty()) return run_dump(m, arg.c_str());
    std::fprintf(stderr, "mode?\n");
    return 2;
}
