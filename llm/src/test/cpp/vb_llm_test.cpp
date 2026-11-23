// SPDX-License-Identifier: GPL-3.0-only
// Host test binary for the Vibeboard LLM core (x86-64 Linux, real model file).
//   vb_llm_test MODEL [--threads N] [--contexts N] [--group N] [--ref MODEL] [--tol NATS] [--read N] [--strategy 0|1|2] [--window N] [--keep N] [acc|edit|time|prime|rows|dbg|grow|probe|all]
// acc   : batched score_words == naive one-word-at-a-time scoring from a fresh sequence (>= 200 contexts)
// edit  : set_context after edits (typing, backspace, tail replacement, middle edit, window overflow, paste)
//         equals a fresh evaluation
// time  : timing tables
// prime : effect of a short priming prefix on next-word log-probabilities
// rows  : raw llama.cpp, no scoring code: does a token's logits row depend on the batch it was decoded in? (--ref: compare to another model file)
// dbg   : score of one word as a function of the number of candidates scored with it
// probe : fixed cost of a decode of one token, with and without a persistent thread pool, 1/2/4 threads, poll levels
// grow  : tokens evaluated per word while a text grows, as the keyboard reads it (--read chars, --window 0 = old behaviour)
// flow  : the per-word model calls in the app's order (prediction, cascade question, shadow scoring): time, decodes, memo hits
//         (--nopred, --prefetch, --words N, --nomemo, --strategy 3 = flat)
// rowcost: one decode as a function of its rows (trie level vs context chunk)
// memo  : the word memo is used only after identical context tokens, and cleared when it must be
#include <algorithm>
#include <atomic>
#include <cctype>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <map>
#include <numeric>
#include <random>
#include <set>
#include <string>
#include <thread>
#include <vector>

#include "../../main/cpp/vb_llm.h"
#include "llama.h"

using namespace vb;

static double now_ms() {
    using namespace std::chrono;
    return duration<double, std::milli>(steady_clock::now().time_since_epoch()).count();
}

static const char *CORPUS[] = {
    "Hey, are you free tonight? I was thinking we could grab dinner at that new Thai place downtown.",
    "I'm running about ten minutes late, so please don't wait for me at the entrance.",
    "Thanks for sending the report. I'll go through it this afternoon and get back to you by Friday.",
    "Can you pick up some milk and eggs on your way home? We're completely out of both.",
    "The meeting has been moved to 3pm on Wednesday because the conference room is booked.",
    "Dear Dr. Patel, I am writing to follow up on my appointment request from last week.",
    "lol that's exactly what I told him, but he wouldn't listen to anything I said.",
    "We should definitely visit the museum before it closes for renovation in March.",
    "Happy birthday! I hope you have an amazing day and get to celebrate with everyone you love.",
    "Please remember to submit your timesheets before the end of the month, otherwise payroll will be delayed.",
    "I can't believe it's already December. This year went by so fast, didn't it?",
    "The new update fixed the battery problem, but now the screen flickers every time I open the camera.",
    "Do you want to come over and watch the game on Saturday? Mike is bringing pizza.",
    "Sorry I missed your call earlier. I was in a meeting and my phone was on silent.",
    "Our flight lands at 6:45 in the morning, so we'll probably need a taxi to the hotel.",
    "Could you please send me the address again? I seem to have deleted the message by accident.",
    "I'm so tired today. I barely slept last night because the neighbours were having a party.",
    "The recipe calls for two cups of flour, a teaspoon of baking soda, and a pinch of salt.",
    "Let me know if you need anything else from me before the deadline on Monday.",
    "My daughter's school is having a bake sale next week and I promised to make cupcakes.",
    "It's supposed to rain all weekend, so I guess the barbecue is cancelled.",
    "We are pleased to inform you that your application has been successful.",
    "Just landed! Heading to baggage claim now. See you in about twenty minutes?",
    "I don't think that's a good idea. Remember what happened the last time we tried it?",
    "The quarterly results look strong, especially in Europe where revenue grew by nearly eight percent.",
    "Mom called and said she'll be here around noon. Can you make sure the guest room is ready?",
    "Why is the wifi so slow today? I can't even load a simple web page.",
    "Please find attached the invoice for the services provided in October.",
    "He said he'd call back, but I haven't heard anything since yesterday morning.",
    "Good morning everyone. Today we will be discussing the roadmap for the next release.",
    "I really enjoyed the concert last night. The band played all of my favourite songs.",
    "Don't forget that the dentist appointment is at nine, and parking is hard to find nearby.",
    "What time does the pharmacy close? I need to pick up my prescription before tomorrow.",
    "The kids are finally asleep, so we can have a quiet evening for once.",
    "Thank you so much for your help with the move. We couldn't have done it without you.",
    "Is there any chance you could cover my shift on Thursday? I have a doctor's appointment.",
    "Our team won the championship! Everyone was cheering and the coach got soaked with water.",
    "I'll text you when I get there. Keep your phone nearby in case I get lost.",
    "She's been working at the hospital for fifteen years and still loves every single day.",
    "Honestly, I think we should just order takeout instead of cooking tonight.",
    "The package should arrive between Tuesday and Thursday, according to the tracking page.",
    "Let's meet at the coffee shop on Elm Street at around eight o'clock.",
    "Unfortunately the restaurant is fully booked this weekend, but they have a table on Monday.",
    "I finally finished that book you recommended. The ending was completely unexpected!",
    "We're thinking about adopting a puppy, but our landlord hasn't approved it yet.",
    "Can someone explain how to reset the password? The link in the email doesn't work.",
    "Wishing you all the best on your new job. You totally deserve this!",
    "The train was delayed by forty minutes, which meant I missed the beginning of the presentation.",
    "Please keep the noise down after ten, as several residents work early in the morning.",
    "I've been learning Spanish for six months and I can finally order food without help.",
    "Tell your brother congratulations from all of us at the office.",
    "The weather forecast says it will be sunny and warm, perfect for a picnic in the park.",
    "Sure, no problem. I'll bring the projector and the extension cords tomorrow.",
    "My laptop keeps crashing whenever I try to open more than three tabs at once.",
    "Remember to water the plants while we're away, especially the ones on the balcony.",
    "He's the kind of person who always arrives early and stays late to help clean up.",
    "Apparently the store doesn't open until noon on Sundays, so we have time for brunch.",
    "Excuse me, could you tell me how to get to the main library from here?",
    "I'm not sure whether to take the job offer or stay where I am for another year.",
    "Great job on the presentation today! The clients seemed really impressed with the numbers.",
    "You can find the spare key under the blue flowerpot next to the back door.",
    "We need to talk about the budget before the board meeting on the twelfth.",
    "ok cool, see you at 7. I'll be the one in the red jacket, can't miss me.",
    "The festival starts on Friday evening and runs through Sunday night, with live music on two stages.",
    "Her new apartment has a beautiful view of the river, though the rent is quite high.",
    "Thanks, that really helps. I wasn't sure whether to restart the router or call support.",
    "The professor extended the deadline until next Tuesday, so there's no need to panic.",
};
static const int N_CORPUS = (int)(sizeof(CORPUS) / sizeof(CORPUS[0]));

static const char *LEXICON[] = {
    "the", "The", "and", "to", "of", "a", "is", "that", "because", "tomorrow", "definitely", "restaurant",
    "Wednesday", "McDonald's", "GPU", "okay", "ok", "lol", "pneumonia", "supercalifragilistic", "unbelievably",
    "Kubernetes", "don't", "I'm", "it's", "naive", "na\xC3\xAFve", "caf\xC3\xA9", "e-mail", "\xC3\xBC" "ber",
    "r\xC3\xA9sum\xC3\xA9", "3pm", "2024", "x", "I", "I'll", "we're", "can't", "won't", "y'all", "ice-cream",
    "thanks", "Thanks", "Hello", "hello", "thx", "gonna", "wanna", "?", ",", ".", "you", "you're", "your",
    "there", "their", "they're", "were", "where", "we", "went", "want", "was", "what", "when", "which",
    "who", "why", "will", "with", "would", "tonight", "today", "yesterday", "meeting", "message", "minutes",
    "nevertheless", "photosynthesis", "antidisestablishmentarianism", "Mississippi", "Dr.", "O'Brien", "rock'n'roll",
};
static const int N_LEX = (int)(sizeof(LEXICON) / sizeof(LEXICON[0]));

static const char *COMMON[] = {"the", "to", "and", "a", "of", "I", "you", "it", "in", "is", "that", "for", "on",
    "with", "was", "be", "this", "have", "are", "at", "but", "not", "my", "we", "can", "so", "if", "just", "what",
    "will", "do", "me", "up", "your", "out", "all", "about", "get", "like", "go"};
static const int N_COMMON = (int)(sizeof(COMMON) / sizeof(COMMON[0]));

static std::vector<std::string> split_words(const std::string &s) {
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

static std::string strip_punct(const std::string &w) {
    size_t a = 0, b = w.size();
    while (a < b && std::strchr(",.!?;:\"()", w[a])) a++;
    while (b > a && std::strchr(",.!?;:\"()", w[b - 1])) b--;
    return w.substr(a, b - a);
}

static std::string cap(std::string w) {
    if (!w.empty() && w[0] >= 'a' && w[0] <= 'z') w[0] = char(w[0] - 32);
    return w;
}

static double g_tol = 1e-3;   // --tol: test 1 tolerance
static void die(const char *msg) { std::fprintf(stderr, "FAIL: %s\n", msg); std::exit(1); }

struct Ctx { std::string text; std::string truth; };

static std::vector<Ctx> make_contexts(int want, unsigned seed) {
    std::mt19937 rng(seed);
    std::vector<Ctx> out;
    for (int round = 0; (int)out.size() < want; round++) {
        for (int s = 0; s < N_CORPUS && (int)out.size() < want; s++) {
            std::vector<std::string> w = split_words(CORPUS[s]);
            if (w.size() < 4) continue;
            int p = 1 + (int)(rng() % (w.size() - 1));
            std::string pre;
            for (int i = 0; i < p; i++) pre += (i ? " " : "") + w[(size_t)i];
            std::string truth = strip_punct(w[(size_t)p]);
            switch ((round + s) % 4) {
                case 0: out.push_back({pre + " ", truth}); break;
                case 1: {  // mid-word: 1..3 typed letters
                    size_t n = std::min<size_t>(truth.size(), 1 + rng() % 3);
                    out.push_back({pre + " " + truth.substr(0, n), truth});
                    break;
                }
                case 2: out.push_back({pre, truth}); break;       // right after the previous word, no space
                default: {  // second sentence after a newline
                    std::vector<std::string> w2 = split_words(CORPUS[(s + 7) % N_CORPUS]);
                    std::string pre2 = std::string(CORPUS[s]) + "\n";
                    size_t q = 1 + rng() % (w2.size() - 1);
                    for (size_t i = 0; i < q; i++) pre2 += (i ? " " : "") + w2[i];
                    out.push_back({pre2 + " ", strip_punct(w2[q])});
                }
            }
        }
    }
    return out;
}

static std::vector<std::string> make_candidates(const Ctx &c, std::mt19937 &rng, int n_lex) {
    std::vector<std::string> v;
    v.push_back(c.truth);
    v.push_back(cap(c.truth));
    v.push_back(c.truth + "s");
    v.push_back(c.truth + "ing");
    for (int i = 0; i < n_lex; i++) v.push_back(LEXICON[rng() % N_LEX]);
    v.push_back(c.truth);   // duplicate on purpose
    return v;
}

// ---------------------------------------------------------------------------------------------

static double percentile(std::vector<double> v, double q) {
    if (v.empty()) return 0;
    std::sort(v.begin(), v.end());
    return v[std::min(v.size() - 1, (size_t)(q * (double)v.size()))];
}

static int test_acc(Llm &m, Llm &ref, int n_ctx) {
    std::printf("== TEST 1: batched score_words vs naive one-word-at-a-time\n");
    std::printf("   (A) naive from a copy of the same context state, one token per decode (isolates the batching logic)\n");
    std::printf("   (B) naive from a fresh sequence, whole context in one decode (also includes numerical differences of evaluating the context differently)\n");
    std::vector<Ctx> ctxs = make_contexts(n_ctx, 12345);
    std::mt19937 rng(777);
    double maxA = 0, max_first = 0;
    long n_cmp = 0, n_inf_mismatch = 0, n_multi = 0, n_apos = 0, n_cap = 0, n_mid = 0, n_tokmis = 0, n_tokchk = 0;
    std::vector<double> dA, dB, dB_plausible;
    const double edges[] = {-6, -10, -14, -1e9};   // bucket k: lp > edges[k]
    std::vector<double> bA[4], bB[4];
    int n_print = 0;
    std::map<int, long> by_len;
    double ms_batched = 0, ms_naive = 0;
    for (size_t ci = 0; ci < ctxs.size(); ci++) {
        const Ctx &c = ctxs[ci];
        ContextStats cs;
        if (m.set_context(c.text, &cs) != Status::Ok) die("set_context");
        if (!m.partial().empty()) n_mid++;
        std::vector<std::string> cands = make_candidates(c, rng, 12);
        std::vector<WordScore> res;
        ScoreStats ss;
        double t0 = now_ms();
        if (m.score_words(cands, res, &ss) != Status::Ok) die("score_words");
        ms_batched += now_ms() - t0;
        t0 = now_ms();
        std::vector<Token> ctx_tokens = m.context_tokens();
        for (size_t k = 0; k < cands.size(); k++) {
            std::vector<Token> wt = m.word_tokens(cands[k]);
            if (wt.empty()) { if (std::isfinite(res[k].lp)) n_inf_mismatch++; continue; }
            double lpA, firstA, lpB, firstB;
            if (m.reference_from_cache(wt, lpA, firstA) != Status::Ok) die("reference_from_cache");
            if (ref.reference_score(ctx_tokens, wt, lpB, firstB) != Status::Ok) die("reference_score");
            n_cmp++;
            by_len[(int)wt.size()]++;
            if (wt.size() > 1) n_multi++;
            if (cands[k].find('\'') != std::string::npos) n_apos++;
            if (cands[k][0] >= 'A' && cands[k][0] <= 'Z') n_cap++;
            if (std::isfinite(lpA) != std::isfinite(res[k].lp) || std::isfinite(lpB) != std::isfinite(res[k].lp)) { n_inf_mismatch++; continue; }
            if (!std::isfinite(lpA)) continue;
            double a = std::fabs(lpA - (double)res[k].lp), b = std::fabs(lpB - (double)res[k].lp);
            dA.push_back(a); dB.push_back(b);
            if (res[k].lp > -10) dB_plausible.push_back(b);
            for (int q = 0; q < 4; q++) if (res[k].lp > edges[q]) { bA[q].push_back(a); bB[q].push_back(b); }
            maxA = std::max(maxA, a);
            max_first = std::max(max_first, std::fabs(firstA - (double)res[k].first_lp));
            if (a > 1e-3 && n_print++ < 10)
                std::printf("  (A) diff %.4f ctx %zu word '%s' ntok=%zu batched %.4f naive-same-state %.4f\n", a, ci, cands[k].c_str(), wt.size(), res[k].lp, lpA);
            if (res[k].n_tokens != (int)wt.size()) die("token count mismatch");
        }
        ms_naive += now_ms() - t0;
        // tokenisation continuity: tokenize(body + lead + word) == tokenize(body) + continuation tokens
        Split sp = split_text(c.text);
        for (size_t k = 0; k < 3; k++) {
            std::vector<Token> a = m.tokenize(sp.body);
            std::vector<Token> w = m.word_tokens(cands[k]);
            std::vector<Token> full = m.tokenize(sp.body + (cands[k].empty() ? "" : m.lead()) + cands[k]);
            a.insert(a.end(), w.begin(), w.end());
            n_tokchk++;
            if (a != full) n_tokmis++;
        }
    }
    std::printf("contexts=%zu candidate-scorings compared=%ld (multi-token=%ld, apostrophe=%ld, capitalised=%ld, mid-word contexts=%ld)\n",
                ctxs.size(), n_cmp, n_multi, n_apos, n_cap, n_mid);
    std::printf("token-count histogram:");
    for (auto &kv : by_len) std::printf(" %d:%ld", kv.first, kv.second);
    std::printf("\n(A) |batched - naive same state|: max %.6f nats, p99 %.6f, mean %.7f; first-token max %.6f\n", maxA,
                percentile(dA, 0.99), dA.empty() ? 0.0 : std::accumulate(dA.begin(), dA.end(), 0.0) / (double)dA.size(), max_first);
    long gt = 0;
    for (double d : dB) gt += d > 1e-3;
    std::printf("(B) |batched - naive fresh|: all candidates (n=%zu): max %.4f, p99 %.4f, p50 %.6f, share > 1e-3: %.1f%%\n", dB.size(),
                percentile(dB, 1.0), percentile(dB, 0.99), percentile(dB, 0.5), 100.0 * (double)gt / (double)std::max<size_t>(1, dB.size()));
    gt = 0;
    for (double d : dB_plausible) gt += d > 1e-3;
    std::printf("(B) candidates with lp > -10 (n=%zu): max %.4f, p99 %.4f, p50 %.6f, share > 1e-3: %.1f%%\n", dB_plausible.size(),
                percentile(dB_plausible, 1.0), percentile(dB_plausible, 0.99), percentile(dB_plausible, 0.5),
                100.0 * (double)gt / (double)std::max<size_t>(1, dB_plausible.size()));
    std::printf("by plausibility of the candidate (whole-word log-prob), differences in nats:\n%-12s %6s | %9s %9s %9s | %9s %9s %9s\n", "lp >", "n",
                "A max", "A p99", "A >1e-3", "B max", "B p99", "B >1e-3");
    for (int q = 0; q < 4; q++) {
        long ga = 0, gb = 0;
        for (double d : bA[q]) ga += d > 1e-3;
        for (double d : bB[q]) gb += d > 1e-3;
        double n = (double)std::max<size_t>(1, bA[q].size());
        std::printf("%-12.0f %6zu | %9.5f %9.5f %8.2f%% | %9.5f %9.5f %8.2f%%\n", edges[q] < -1e8 ? -99.0 : edges[q], bA[q].size(), percentile(bA[q], 1.0),
                    percentile(bA[q], 0.99), 100.0 * (double)ga / n, percentile(bB[q], 1.0), percentile(bB[q], 0.99), 100.0 * (double)gb / n);
    }
    std::printf("finite/-inf disagreements=%ld; tokenisation continuity mismatches=%ld of %ld\n", n_inf_mismatch, n_tokmis, n_tokchk);
    std::printf("total time batched=%.0f ms, naive (both references)=%.0f ms\n", ms_batched, ms_naive);
    // Candidates a keyboard shows are the likely ones (whole-word lp > -6, p > 0.25%). Pass criterion: for those, the
    // batched score equals scoring the same words one token per decode from a copy of the same context state (A) within
    // --tol nats (default 1e-3), and first-token log-probs are exact. (B) also changes how the context itself was
    // evaluated; it is reported, and the context handling is checked by test 2 against a control instead.
    // Measured (see the report): Q8_0, Q4_0 and F16 meet 1e-3 on x86 and arm64; K-quant files (Q4_K_M, Q5_K_M, Q6_K)
    // do not: their logits depend on the row count of a decode by 0.03-0.3 nats for likely words and up to ~1 nat for
    // improbable ones, with every kernel configuration tried, so run them with --tol 0.1 to see the size of it.
    double maxA6 = percentile(bA[0], 1.0);
    bool ok = ctxs.size() >= 200 && maxA6 < g_tol && max_first < 1e-3 && n_inf_mismatch == 0;
    std::printf("TEST 1 %s (criterion: candidates with lp > -6: batched vs naive from the same state: max %.5f < %.4f nats; first-token exact)\n", ok ? "PASS" : "FAIL", maxA6, g_tol);
    return ok ? 0 : 1;
}

// ---------------------------------------------------------------------------------------------

struct Edit { std::string text; const char *what; };

static std::vector<Edit> edit_script() {
    std::vector<Edit> e;
    std::string base = "Hello, I wanted to ask whether you are free tonight";
    for (size_t n = 1; n <= base.size(); n += 1) e.push_back({base.substr(0, n), "type"});             // char by char
    std::string more = base + ". We could meet at the new Thai place downtown around eight o'clock";
    for (size_t n = base.size(); n <= more.size(); n += 5) e.push_back({more.substr(0, n), "append"});
    for (size_t n = more.size(); n-- > more.size() - 30;) e.push_back({more.substr(0, n), "backspace"});   // across words
    std::string cut = more.substr(0, more.size() - 24);
    for (size_t n = 0; n <= 20; n += 4) e.push_back({cut + std::string(" and then maybe a quiet walk home").substr(0, n), "replace-tail"});
    std::string mid = more;
    mid.replace(mid.find("Thai"), 4, "Greek");
    e.push_back({mid, "edit-middle"});
    mid.replace(mid.find("wanted"), 6, "needed");
    e.push_back({mid, "edit-middle"});
    e.push_back({more, "edit-middle-back"});
    std::string paste;
    for (int i = 0; i < 14; i++) paste += std::string(CORPUS[i]) + " ";
    e.push_back({more + "\n" + paste, "paste"});
    e.push_back({more + "\n" + paste + "Anyway", "paste+type"});
    // long document typed word by word: the window must slide
    std::string doc;
    for (int i = 0; i < N_CORPUS; i++) {
        doc += std::string(CORPUS[i]) + (i % 3 == 2 ? "\n" : " ");
        if (i < 22) continue;
        std::vector<std::string> w = split_words(CORPUS[(i + 1) % N_CORPUS]);
        std::string run = doc;
        for (size_t k = 0; k < w.size(); k += 3) {
            run += w[k] + " ";
            e.push_back({run, "long-doc"});
        }
    }
    return e;
}

// max |log-prob difference| over tokens that matter (probability above `pmin` in either row)
static double row_diff(const std::vector<float> &a, const std::vector<float> &b, double pmin) {
    double d = 0;
    for (size_t t = 0; t < a.size(); t++)
        if (std::max(a[t], b[t]) > std::log(pmin)) d = std::max(d, (double)std::fabs(a[t] - b[t]));
    return d;
}

static int test_edit(Llm &m, const std::string &path, Config cfg) {
    std::printf("== TEST 2: set_context after edits equals a fresh evaluation\n");
    std::printf("   incremental = reused live state / restored snapshot + evaluate the changed tail\n");
    std::printf("   fresh       = new memory, the same token list evaluated in one decode\n");
    std::printf("   control     = fresh evaluated in chunks of 13 tokens: how far two fresh evaluations of the same tokens drift apart\n");
    Llm fresh, control;
    Config cc = cfg;
    cc.eval_chunk = 13;
    std::string err;
    if (!fresh.load(path, cfg, &err) || !control.load(path, cc, &err)) die(err.c_str());
    std::vector<Edit> script = edit_script();
    m.reset_cache();
    struct Acc { long n = 0, evaluated = 0, total = 0, restored = 0, fresh = 0; double root = 0, root_all = 0, score = 0, ctl = 0, ctl_score = 0; };
    std::map<std::string, Acc> acc;
    double worst = 0, worst_ctl = 0, worst_score = 0, worst_ctl_score = 0, worst_all = 0;
    long text_checks = 0, text_bad = 0, long_slides = 0;
    const std::vector<std::string> cands = {"the", "The", "tonight", "Thai", "don't", "unbelievably", "walk", "and"};
    for (size_t i = 0; i < script.size(); i++) {
        const Edit &e = script[i];
        Acc &a = acc[e.what];
        ContextStats cs;
        if (m.set_context(e.text, &cs) != Status::Ok) die("set_context");
        std::vector<WordScore> ws;
        if (m.score_words(cands, ws, nullptr) != Status::Ok) die("score_words");
        fresh.reset_cache();
        if (fresh.debug_set_tokens(m.context_tokens(), m.lead(), nullptr) != Status::Ok) die("fresh debug_set_tokens");
        std::vector<WordScore> wf;
        if (fresh.score_words(cands, wf, nullptr) != Status::Ok) die("fresh score_words");
        control.reset_cache();
        if (control.debug_set_tokens(m.context_tokens(), m.lead(), nullptr) != Status::Ok) die("control");
        std::vector<WordScore> wc;
        if (control.score_words(cands, wc, nullptr) != Status::Ok) die("control score_words");
        double d = row_diff(m.root_logprobs(), fresh.root_logprobs(), 1e-3);
        double dall = row_diff(m.root_logprobs(), fresh.root_logprobs(), 0);
        double dc = row_diff(control.root_logprobs(), fresh.root_logprobs(), 1e-3);
        double ds = 0, dcs = 0;
        for (size_t k = 0; k < cands.size(); k++) {
            if (!std::isfinite(wf[k].lp)) continue;
            if (wf[k].lp < -10) continue;   // candidates that are at least plausible
            ds = std::max(ds, (double)std::fabs(ws[k].lp - wf[k].lp));
            dcs = std::max(dcs, (double)std::fabs(wc[k].lp - wf[k].lp));
        }
        a.n++; a.evaluated += cs.n_evaluated; a.total += cs.n_tokens; a.restored += cs.restored; a.fresh += cs.fresh;
        a.root = std::max(a.root, d); a.root_all = std::max(a.root_all, dall); a.score = std::max(a.score, ds);
        a.ctl = std::max(a.ctl, dc); a.ctl_score = std::max(a.ctl_score, dcs);
        worst = std::max(worst, d); worst_ctl = std::max(worst_ctl, dc); worst_score = std::max(worst_score, ds);
        worst_ctl_score = std::max(worst_ctl_score, dcs); worst_all = std::max(worst_all, dall);
        if ((int)cs.n_tokens < cfg.max_ctx_tokens - 1 && std::strcmp(e.what, "long-doc") != 0) {
            fresh.reset_cache();
            fresh.set_context(e.text, nullptr);
            text_checks++;
            if (fresh.context_tokens() != m.context_tokens()) text_bad++;
        }
        if (std::strcmp(e.what, "long-doc") == 0 && cs.fresh) long_slides++;
    }
    std::printf("%-17s %5s %8s %8s %8s %6s | %11s %11s %11s | %11s %11s\n", "edit kind", "steps", "tok eval", "tok ctx", "restored", "fresh",
                "dRoot p>1e-3", "dRoot all", "dScore", "ctl dRoot", "ctl dScore");
    for (auto &kv : acc) {
        const Acc &a = kv.second;
        std::printf("%-17s %5ld %8ld %8ld %8ld %6ld | %11.6f %11.6f %11.6f | %11.6f %11.6f\n", kv.first.c_str(), a.n, a.evaluated, a.total, a.restored,
                    a.fresh, a.root, a.root_all, a.score, a.ctl, a.ctl_score);
    }
    std::printf("window slides during long-doc: %ld; text-path token mismatches vs fresh model: %ld of %ld\n", long_slides, text_bad, text_checks);
    std::printf("incremental vs fresh: max dlogp over tokens with p>1e-3 = %.6f, over the whole vocabulary = %.6f, candidates with lp>-10 = %.6f\n", worst, worst_all, worst_score);
    std::printf("control (fresh vs fresh in 13-token chunks):      p>1e-3 = %.6f, candidates = %.6f\n", worst_ctl, worst_ctl_score);
    // pass: exact (<1e-3) wherever the control is exact, and never worse than twice the drift between two fresh evaluations
    bool ok = text_bad == 0 && worst <= std::max(1e-3, 2 * worst_ctl) && worst_score <= std::max(1e-3, 2 * worst_ctl_score);
    std::printf("TEST 2 %s\n", ok ? "PASS (within the numerical drift of fresh evaluations)" : "FAIL");
    return ok ? 0 : 1;
}

// ---------------------------------------------------------------------------------------------

static std::string text_with_tokens(Llm &m, int want) {
    std::string t;
    int i = 0;
    for (;;) {
        t += std::string(CORPUS[i % N_CORPUS]) + " ";
        i++;
        if ((int)m.tokenize(t).size() >= want) break;
    }
    // trim words until the token count is about right
    std::vector<std::string> w = split_words(t);
    std::string out;
    for (const std::string &x : w) {
        if ((int)m.tokenize(out + x).size() > want) break;
        out += x + " ";
    }
    return out;
}

static int test_time(Llm &m) {
    std::printf("== TEST 3: timing (threads=%d)\n", m.threads());
    std::printf("-- fresh context evaluation (priming prefix included in the token count)\n");
    std::printf("%8s %10s %12s\n", "tokens", "ms", "ms/token");
    for (int n : {16, 32, 64, 128, 250}) {
        std::string t = text_with_tokens(m, n - 6);
        double best = 1e9;
        ContextStats cs;
        for (int rep = 0; rep < 3; rep++) {
            m.reset_cache();
            m.set_context("warm up", nullptr);   // priming prefix state exists, like in the app
            m.reset_cache();
            Llm &mm = m;
            double t0 = now_ms();
            mm.set_context(t, &cs);
            best = std::min(best, now_ms() - t0);
        }
        std::printf("%8d %10.1f %12.2f   (evaluated %d)\n", cs.n_tokens, best, best / std::max(1, cs.n_evaluated), cs.n_evaluated);
    }
    std::printf("-- incremental updates on a 100-token context\n");
    {
        std::string t = text_with_tokens(m, 94);
        m.reset_cache();
        m.set_context(t, nullptr);
        double ms_append = 0, ms_partial = 0, ms_back = 0;
        int na = 0, np = 0, nbk = 0, tok_app = 0;
        std::vector<std::string> w = split_words(CORPUS[5]);
        std::string cur = t;
        for (size_t i = 0; i < w.size() && i < 12; i++) {
            std::string part = cur + w[i].substr(0, 2);
            ContextStats cs;
            double t0 = now_ms();
            m.set_context(part, &cs);
            ms_partial += now_ms() - t0; np++;
            cur += w[i] + " ";
            t0 = now_ms();
            m.set_context(cur, &cs);
            ms_append += now_ms() - t0; na++; tok_app += cs.n_evaluated;
        }
        for (int k = 0; k < 6; k++) {   // delete the last word, then type it again
            std::string shorter = cur.substr(0, cur.rfind(' ', cur.size() - 2) + 1);
            ContextStats cs;
            double t0 = now_ms();
            m.set_context(shorter, &cs);
            ms_back += now_ms() - t0; nbk++;
            m.set_context(cur, nullptr);
        }
        std::printf("typed-letters-only update (same context): %.2f ms avg; append one word: %.1f ms avg (%.1f tokens evaluated); backspace one word (snapshot restore): %.1f ms avg\n",
                    ms_partial / np, ms_append / na, (double)tok_app / na, ms_back / nbk);
    }
    const Strategy saved_strategy = m.strategy();
    for (Strategy sg : {Strategy::Batched, Strategy::Sequential}) {
    m.set_strategy(sg);
    std::printf("-- score_words on a ~60-token context, strategy %s\n", sg == Strategy::Batched ? "batched" : "sequential");
    std::printf("%6s %7s %6s %8s %9s %9s %9s %9s %9s\n", "cands", "unique", "nodes", "decodes", "total ms", "tokenize", "copy", "decode", "post");
    std::string t = text_with_tokens(m, 54);
    m.reset_cache();
    m.set_context(t, nullptr);
    std::mt19937 rng(5);
    for (int n : {1, 5, 10, 20, 40}) {
        double tot = 0, tk = 0, cp = 0, dc = 0, po = 0;
        ScoreStats last;
        int reps = 5;
        for (int r = 0; r <= reps; r++) {
            std::vector<std::string> c;
            std::set<std::string> seen;
            while ((int)c.size() < n) {
                std::string w = LEXICON[rng() % N_LEX];
                if (r == 0 || seen.insert(w).second) c.push_back(w);
            }
            std::vector<WordScore> res;
            ScoreStats ss;
            m.score_words(c, res, &ss);
            if (r == 0) continue;   // warm-up
            tot += ss.ms; tk += ss.ms_tokenize; cp += ss.ms_copy; dc += ss.ms_decode; po += ss.ms_post;
            last = ss;
        }
        std::printf("%6d %7d %6d %8d %9.1f %9.2f %9.2f %9.1f %9.2f\n", n, last.unique, last.nodes, last.decodes, tot / reps,
                    tk / reps, cp / reps, dc / reps, po / reps);
    }
    }
    m.set_strategy(saved_strategy);
    {
        double sv = 0, rs = 0;
        if (m.time_state_ops(20, sv, rs) == Status::Ok) std::printf("context state: save (copy to a spare sequence) %.2f ms, restore %.2f ms\n", sv, rs);
    }
    std::printf("-- next_words (beam, budget 64 nodes)\n");
    for (const char *pf : {"", "th", "wh"}) {
        for (int k : {5, 10}) {
            std::vector<NextWord> nw;
            ScoreStats ss;
            double t0 = now_ms();
            m.next_words(k, pf, nw, NextOptions(), &ss);
            double ms = now_ms() - t0;
            std::printf("prefix='%s' k=%d: %.1f ms (decodes=%d nodes=%d) ->", pf, k, ms, ss.decodes, ss.nodes);
            for (size_t i = 0; i < nw.size() && i < 6; i++) std::printf(" %s(%.2f)", nw[i].word.c_str(), nw[i].lp);
            std::printf("\n");
        }
    }
    return 0;
}

// ---------------------------------------------------------------------------------------------

static int test_prime(Llm &m) {
    std::printf("== priming experiment: log P(true next word) and rank among it + %d frequent words\n", N_COMMON);
    const char *variants[] = {"", "English text:\n", "Casual text messages:\n", "Notes:\n", "Text messages:\n", "Chat:\n",
                              "A casual conversation between friends:\n", "Messages typed on a phone:\n", "\n", "Casual text messages:\n\n"};
    std::vector<Ctx> ctxs;
    for (int s = 0; s < N_CORPUS; s++) {
        std::vector<std::string> w = split_words(CORPUS[s]);
        std::mt19937 rng(100 + (unsigned)s);
        for (int k = 0; k < 4; k++) {
            size_t p = 1 + rng() % (w.size() - 1);
            std::string pre;
            for (size_t i = 0; i < p; i++) pre += (i ? " " : "") + w[i];
            ctxs.push_back({pre + " ", strip_punct(w[p])});
        }
    }
    std::printf("%zu contexts\n%-28s %10s %8s %8s %8s\n", ctxs.size(), "priming", "mean lp", "top1", "MRR", "ms/ctx");
    for (const char *v : variants) {
        m.set_priming(v);
        double sum = 0, mrr = 0;
        int top1 = 0, n = 0;
        double t0 = now_ms();
        for (const Ctx &c : ctxs) {
            m.set_context(c.text, nullptr);
            std::vector<std::string> cands = {c.truth};
            for (int i = 0; i < N_COMMON; i++) if (c.truth != COMMON[i]) cands.push_back(COMMON[i]);
            // frequent words are scored in the spelling the text would use (capital at the start of a sentence is not needed here)
            std::vector<WordScore> r;
            m.score_words(cands, r, nullptr);
            if (!std::isfinite(r[0].lp)) continue;
            int rank = 1;
            for (size_t i = 1; i < r.size(); i++) if (r[i].lp > r[0].lp) rank++;
            sum += r[0].lp; mrr += 1.0 / rank; top1 += rank == 1; n++;
        }
        std::string label = v[0] ? std::string(v) : std::string("(none, BOS only)");
        for (char &ch : label) if (ch == '\n') ch = '|';
        std::printf("%-28s %10.3f %7.1f%% %8.3f %8.0f\n", label.c_str(), sum / n, 100.0 * top1 / n, mrr / n, (now_ms() - t0) / (double)ctxs.size());
    }
    return 0;
}

// ---------------------------------------------------------------------------------------------
// grow: what the keyboard does while typing: a growing text, read as its last `read` chars before every new word

static int g_read = 900;

static int test_grow(Llm &m) {
    std::printf("== GROW: tokens evaluated per word while the text grows (read = last %d chars, window_chars = %d, keep = %d)\n", g_read,
                m.window_chars(), m.window_keep());
    std::string text;
    for (int i = 0; i < N_CORPUS && text.size() < 6000; i++) text += std::string(CORPUS[i]) + (i % 4 == 3 ? "\n" : " ");
    std::vector<size_t> ends;   // positions after each word and its space
    for (size_t i = 0; i < text.size(); i++) if (text[i] == ' ' || text[i] == '\n') ends.push_back(i + 1);
    std::vector<double> ev, ms;
    long steps = 0, full = 0, jumps = 0, resets = 0, total = 0;
    size_t warm = 0;
    for (size_t k = 0; k < ends.size(); k++) {
        std::string t = text.substr(0, ends[k]);
        if (t.size() > (size_t)g_read) t = t.substr(t.size() - (size_t)g_read);
        ContextStats cs;
        if (m.set_context(t, &cs) != Status::Ok) die("set_context");
        if (ends[k] < (size_t)g_read + 300) { warm = k + 1; continue; }   // measure once the text is longer than what is read
        steps++; full += cs.fresh; jumps += cs.window_jump; resets += cs.window_reset; total += cs.n_evaluated;
        ev.push_back(cs.n_evaluated); ms.push_back(cs.ms);
    }
    std::printf("words %zu (measured %ld after the first %zu): tokens evaluated per word  median %.0f  p90 %.0f  max %.0f  total %ld\n", ends.size(), steps, warm,
                percentile(ev, 0.5), percentile(ev, 0.9), percentile(ev, 1.0), total);
    std::printf("ms per word  median %.1f  p90 %.1f   full re-evaluations %ld (%.0f%%)   window jumps %ld   window resets %ld\n", percentile(ms, 0.5),
                percentile(ms, 0.9), full, steps ? 100.0 * (double)full / (double)steps : 0.0, jumps, resets);
    return 0;
}

// ---------------------------------------------------------------------------------------------
// probe: the fixed cost of one decode call that carries one token: 20 in a row, per thread configuration

static int test_probe(Llm &m) {
    std::printf("== PROBE: decode of ONE token, 20 back to back (median / max / min ms); pool = persistent thread pool\n");
    std::string t = text_with_tokens(m, 54);
    m.set_context(t, nullptr);
    if (std::getenv("VB_PROBE_SWEEP")) {   // the benchmark's thread sweep: the pool is rebuilt for every thread count
        for (int n : {2, 3, 4, 5, 6, 4}) {
            m.set_threads(n);
            ContextStats cs;
            double t0 = now_ms();
            Status s = m.set_context(std::string(CORPUS[(size_t)n * 3 % N_CORPUS]) + " " + CORPUS[(size_t)n * 5 % N_CORPUS] + " ", &cs);
            std::printf("threads %d: set_context %s in %.1f ms (%d tokens)\n", n, s == Status::Ok ? "ok" : "FAILED", now_ms() - t0, cs.n_evaluated);
            std::fflush(stdout);
        }
    }
    struct Row { bool pool; int threads; int poll; };
    const Row rows[] = {{false, 4, 50}, {true, 4, 50}, {true, 4, 0}, {true, 4, 100}, {true, 2, 50}, {true, 1, 50}, {false, 2, 50}, {false, 1, 50}};
    for (const Row &r : rows) {
        ThreadConfig tc;
        tc.pool = r.pool; tc.batch_threads = r.pool ? r.threads : 4; tc.single_threads = r.threads; tc.poll = r.poll;   // a pool uses all of its threads
        std::string note;
        m.configure_threads(tc, &note);
        std::vector<double> ms;
        if (m.probe_decode(20, ms) != Status::Ok) die("probe_decode");
        std::printf("%-8s %d thr poll %3d: %6.2f / %6.2f / %6.2f ms  %s\n", r.pool ? "pool" : "no pool", r.threads, r.poll, percentile(ms, 0.5),
                    percentile(ms, 1.0), percentile(ms, 0.0), note.c_str());
    }
    return 0;
}

// ---------------------------------------------------------------------------------------------
// flow: the model calls the keyboard makes per word, in the app's order, over a growing text (like grow):
//   after the space before word k: prediction (context through word k-1, 24 next tokens, their words scored)
//   at the end of word k (the cascade's question, here asked for EVERY word): context through word k-1, 5 candidates
//   at the commit of word k (shadow scoring): the same context, 11 candidates
// --nopred: no prediction; --prefetch: (with --nopred) the context is evaluated right after the commit (the new design's
// prefetch at the next word's first key), timed separately. Candidates are synthetic but shaped like the real ones: the
// word, a typo of it (often several tokens), inflections, capitalised form, lexicon words.

static bool g_nopred = false, g_prefetch = false;
static int g_flow_words = 160;

static std::string typo_of(const std::string &w, std::mt19937 &rng) {
    if (w.size() < 3) return w + "h";
    std::string t = w;
    size_t i = 1 + rng() % (t.size() - 2);
    switch (rng() % 3) {
        case 0: std::swap(t[i], t[i + 1]); break;                          // transposition
        case 1: t[i] = "qwertyuiopasdfghjklzxcvbnm"[rng() % 26]; break;   // substitution
        default: t.erase(i, 1);                                           // omission
    }
    return t == w ? w + "e" : t;
}

struct FlowAcc {
    const char *name;
    std::vector<double> ms, ctx_ms, ctx_tok, decodes, nodes, rows, hits, cands, flat;
};

static void flow_print(const FlowAcc &a) {
    auto mean = [](const std::vector<double> &v) { double s = 0; for (double x : v) s += x; return v.empty() ? 0.0 : s / (double)v.size(); };
    std::printf("%-9s calls %4zu | total ms mean %6.2f p50 %6.2f p90 %6.2f | context ms mean %5.2f, tokens evaluated mean %4.2f | score: decodes %4.2f  nodes %5.2f  rows %5.2f  memo hits %4.2f of %4.2f words  flat groups %4.2f\n",
                a.name, a.ms.size(), mean(a.ms), percentile(a.ms, .5), percentile(a.ms, .9), mean(a.ctx_ms), mean(a.ctx_tok), mean(a.decodes), mean(a.nodes),
                mean(a.rows), mean(a.hits), mean(a.cands), mean(a.flat));
}

static void flow_call(Llm &m, const std::string &text, const std::vector<std::string> &cands, FlowAcc &acc) {
    double t0 = now_ms();
    ContextStats cs;
    if (m.set_context(text, &cs) != Status::Ok) die("flow set_context");
    std::vector<WordScore> r;
    ScoreStats ss;
    if (!cands.empty() && m.score_words(cands, r, &ss) != Status::Ok) die("flow score_words");
    acc.ms.push_back(now_ms() - t0);
    acc.ctx_ms.push_back(cs.ms); acc.ctx_tok.push_back(cs.n_evaluated);
    acc.decodes.push_back(ss.decodes); acc.nodes.push_back(ss.nodes); acc.cands.push_back(ss.unique);
#ifdef VB_LLM_FAST
    acc.rows.push_back(ss.rows); acc.hits.push_back(ss.memo_hits); acc.flat.push_back(ss.flat_groups);
#endif
}

static int test_flow(Llm &m) {
    std::printf("== FLOW: per-word model calls (threads=%d, strategy=%d, pred=%s, prefetch=%s, words=%d)\n", m.threads(), (int)m.strategy(),
                g_nopred ? "off" : "on", g_prefetch ? "on" : "off", g_flow_words);
    std::string text;
    for (int i = 0; i < N_CORPUS && text.size() < 9000; i++) text += std::string(CORPUS[i]) + (i % 4 == 3 ? "\n" : " ");
    std::vector<size_t> starts;   // start of every word
    for (size_t i = 0; i < text.size(); i++) if ((i == 0 || text[i - 1] == ' ' || text[i - 1] == '\n') && text[i] != ' ' && text[i] != '\n') starts.push_back(i);
    std::mt19937 rng(11);
    FlowAcc pred{"predict"}, casc{"cascade"}, shad{"shadow"}, pre{"prefetch"};
    const size_t first = 30;   // warm up on the first words (window, snapshots)
    for (size_t k = 1; k < starts.size() && k < first + (size_t)g_flow_words; k++) {
        std::string before = text.substr(0, starts[k]);
        if (before.size() > (size_t)g_read) before = before.substr(before.size() - (size_t)g_read);
        size_t e = text.find_first_of(" \n", starts[k]);
        std::string word = strip_punct(text.substr(starts[k], (e == std::string::npos ? text.size() : e) - starts[k]));
        if (word.empty()) continue;
        std::string lw = word;
        for (char &c : lw) c = (char)std::tolower((unsigned char)c);
        const bool measure = k >= first;
        FlowAcc dummy{"x"};
        if (g_prefetch) flow_call(m, before, {}, measure ? pre : dummy);
        if (!g_nopred) {
            // prediction: context, the 24 best word-start tokens, their words (the piece without the space) scored
            double t0 = now_ms();
            ContextStats cs;
            if (m.set_context(before, &cs) != Status::Ok) die("flow pred context");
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
            if (!pw.empty() && m.score_words(pw, r, &ss) != Status::Ok) die("flow pred score");
            FlowAcc &a = measure ? pred : dummy;
            a.ms.push_back(now_ms() - t0); a.ctx_ms.push_back(cs.ms); a.ctx_tok.push_back(cs.n_evaluated);
            a.decodes.push_back(ss.decodes); a.nodes.push_back(ss.nodes); a.cands.push_back(ss.unique);
#ifdef VB_LLM_FAST
            a.rows.push_back(ss.rows); a.hits.push_back(ss.memo_hits); a.flat.push_back(ss.flat_groups);
#endif
        }
        std::vector<std::string> cc = {lw, typo_of(lw, rng), lw + "s", LEXICON[rng() % N_LEX], COMMON[rng() % N_COMMON]};
        flow_call(m, before, cc, measure ? casc : dummy);
        std::vector<std::string> sc = {lw, typo_of(lw, rng), lw + "s", lw + "ing", lw + "ed", cap(lw)};
        while (sc.size() < 11) sc.push_back(LEXICON[rng() % N_LEX]);
        sc.push_back(cc[1]);   // the cascade's typo is among the keyboard's candidates too (its literal)
        flow_call(m, before, sc, measure ? shad : dummy);
    }
    if (!g_nopred) flow_print(pred);
    if (g_prefetch) flow_print(pre);
    flow_print(casc);
    flow_print(shad);
#ifdef VB_LLM_FAST
    { double a, b; m.cost_estimate(a, b); std::printf("decode cost model: %.2f ms + %.3f ms per row\n", a, b); }
#endif
    return 0;
}

#ifdef VB_LLM_FAST
// rowcost: what one llama_decode costs as a function of the rows it carries (n one-token sequences = a trie level, or one
// sequence of n tokens = a context chunk), and Flat vs Batched on the same candidate sets
static int test_rowcost(Llm &m) {
    std::printf("== ROWCOST: one llama_decode after a ~60-token context, median of 15 (threads=%d)\n%6s %14s %14s\n", m.threads(), "rows", "n seqs x 1", "1 seq x n");
    std::string t = text_with_tokens(m, 54);
    m.set_context(t, nullptr);
    for (int n : {1, 2, 4, 8, 12, 16, 24, 32, 48}) {
        double a = 0, b = 0;
        Status sa = m.probe_rows(n, false, 15, a), sb = m.probe_rows(n, true, 15, b);
        std::printf("%6d %14.2f %14.2f%s\n", n, a, b, sa != Status::Ok || sb != Status::Ok ? "  (failed)" : "");
    }
    return 0;
}

// memo: a word score is reused only after exactly the same context tokens (an edit, a cursor move, another field: never)
static int test_memo(Llm &m, Llm &ref) {
    std::printf("== MEMO: reuse only after identical context tokens\n");
    int fails = 0;
    auto check = [&](bool ok, const char *what) { if (!ok) { fails++; std::printf("  FAIL %s\n", what); } else std::printf("  ok   %s\n", what); };
    ref.set_memo(0);
    const std::vector<std::string> W = {"the", "there", "then", "restaurant", "teh", "tomorrow", "don't"};
    auto score = [&](Llm &x, const std::string &ctx, std::vector<WordScore> &r, ScoreStats &ss) {
        if (x.set_context(ctx, nullptr) != Status::Ok || x.score_words(W, r, &ss) != Status::Ok) die("memo score");
    };
    const std::string A = std::string(CORPUS[0]) + " " + CORPUS[1] + " and then ";
    std::string Aedit = A;   // one word in the middle changed (inside the window)
    size_t p = Aedit.find(' ', Aedit.size() / 2);
    Aedit.insert(p, " really");
    std::vector<WordScore> r1, r2, r3, r4, rr;
    ScoreStats s1, s2, s3, s4, sr;
    score(m, A, r1, s1);
    check(s1.memo_hits == 0 && s1.decodes > 0, "first scoring decodes, no hits");
    score(m, A, r2, s2);
    bool same = true;
    for (size_t i = 0; i < W.size(); i++) same = same && r1[i].lp == r2[i].lp && r1[i].first_lp == r2[i].first_lp;
    check(s2.memo_hits == (int)W.size() && s2.decodes == 0 && same, "same text again: all from the memo, identical values, no decode");
    score(m, A + "and", r3, s3);   // a word being typed after the context: the context tokens are unchanged
    check(s3.memo_hits == (int)W.size(), "typing the next word (partial split off): context unchanged, memo used");
    score(m, Aedit, r3, s3);
    check(s3.memo_hits == 0 && s3.decodes > 0, "edit in the middle of the text: no hit");
    score(ref, Aedit, rr, sr);
    double md = 0;
    for (size_t i = 0; i < W.size(); i++) if (std::isfinite(rr[i].lp)) md = std::max(md, (double)std::fabs(rr[i].lp - r3[i].lp));
    std::printf("       edited text vs a memo-less instance: max |diff| %.4f nats\n", md);
    check(md < 0.05, "edited text scored afresh (agrees with a memo-less instance)");
    std::string Acur = A.substr(0, A.size() - 9) + " ";   // cursor moved back two words
    score(m, Acur, r4, s4);
    check(s4.memo_hits == 0, "cursor moved back: no hit");
    score(m, A, r4, s4);
    same = true;
    for (size_t i = 0; i < W.size(); i++) same = same && r1[i].lp == r4[i].lp;
    check(s4.memo_hits == (int)W.size() && same, "back at the first text: its memo is still valid and used");
    m.set_context(std::string("Totally different field. ") + CORPUS[3] + " ", nullptr);
    std::vector<WordScore> r5; ScoreStats s5;
    m.score_words(W, r5, &s5);
    check(s5.memo_hits == 0, "another field: no hit");
    const int held = m.memo_size();
    m.set_strategy(m.strategy() == Strategy::Flat ? Strategy::Batched : Strategy::Flat);
    check(held > 0 && m.memo_size() == 0, "strategy change clears the memo");
    score(m, A, r1, s1);
    m.set_priming("Notes:\n");
    check(m.memo_size() == 0, "priming change clears the memo");
    score(m, A, r1, s1);
    m.reset_cache();
    check(m.memo_size() == 0, "reset_cache clears the memo");
    // Flat vs a memo-less Batched instance over many contexts: same numbers within the K-quant shape noise
    std::printf("== MEMO: %s\n", fails ? "FAILED" : "passed");
    return fails ? 1 : 0;
}
#endif

static long rss_mb() {
    FILE *f = std::fopen("/proc/self/status", "r");
    char line[256];
    long kb = 0;
    while (f && std::fgets(line, sizeof line, f))
        if (!std::strncmp(line, "VmRSS:", 6)) kb = std::atol(line + 6);
    if (f) std::fclose(f);
    return kb / 1024;
}


// ---------------------------------------------------------------------------------------------
// rows: does the logits row of a token depend on what else is in the same llama_decode call? Raw llama.cpp, no
// scoring logic: K tokens are decoded after one context, each in its own copy of the context sequence, `bs` of
// them per llama_decode call. Returns the log-softmax row of every token.

static bool run_rows(const std::string &path, int threads, int bs, std::vector<llama_token> &toks,
                     std::vector<std::vector<float>> &rows, int &nv_out) {
    llama_backend_init();
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    llama_model *model = llama_model_load_from_file(path.c_str(), mp);
    if (!model) return false;
    const llama_vocab *vocab = llama_model_get_vocab(model);
    const int nv = llama_vocab_n_tokens(vocab);
    nv_out = nv;
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = 512; cp.n_batch = 128; cp.n_ubatch = 128; cp.n_seq_max = 64; cp.kv_unified = true;
    cp.n_threads = threads; cp.n_threads_batch = threads; cp.offload_kqv = false; cp.op_offload = false; cp.no_perf = true;
    llama_context *ctx = llama_init_from_model(model, cp);
    if (!ctx) return false;
    llama_memory_t mem = llama_get_memory(ctx);
    const std::string text = "<|startoftext|>English text:\nHey, are you free tonight? I was thinking we could grab dinner at that new Thai place";
    std::vector<llama_token> ids(256);
    int n = llama_tokenize(vocab, text.c_str(), (int)text.size(), ids.data(), (int)ids.size(), false, true);
    ids.resize((size_t)n);
    auto decode = [&](const std::vector<llama_token> &t, const std::vector<int> &pos, const std::vector<int> &seq, bool last_only) {
        std::vector<int32_t> ns(t.size(), 1);
        std::vector<llama_seq_id> sq(seq.begin(), seq.end());
        std::vector<llama_seq_id *> sp(t.size());
        std::vector<int8_t> lg(t.size(), last_only ? 0 : 1);
        if (last_only) lg.back() = 1;
        for (size_t i = 0; i < t.size(); i++) sp[i] = &sq[i];
        llama_batch b{};
        b.n_tokens = (int)t.size(); b.token = const_cast<llama_token *>(t.data()); b.pos = const_cast<int *>(pos.data());
        b.n_seq_id = ns.data(); b.seq_id = sp.data(); b.logits = lg.data();
        return llama_decode(ctx, b);
    };
    {
        std::vector<int> pos((size_t)n), seq((size_t)n, 0);
        for (int i = 0; i < n; i++) pos[(size_t)i] = i;
        if (decode(ids, pos, seq, true) != 0) return false;
    }
    auto logsoft = [&](const float *l, std::vector<float> &out) {
        float mx = l[0];
        for (int i = 1; i < nv; i++) mx = std::max(mx, l[i]);
        double z = 0;
        for (int i = 0; i < nv; i++) z += std::exp((double)(l[i] - mx));
        out.resize((size_t)nv);
        for (int i = 0; i < nv; i++) out[(size_t)i] = l[i] - mx - (float)std::log(z);
    };
    if (toks.empty()) {   // the 24 most likely tokens after the context plus 24 spread over the vocabulary
        const float *l = llama_get_logits_ith(ctx, -1);
        std::vector<int> order((size_t)nv);
        std::iota(order.begin(), order.end(), 0);
        std::partial_sort(order.begin(), order.begin() + 24, order.end(), [&](int a, int b) { return l[a] > l[b]; });
        for (int i = 0; i < 24; i++) toks.push_back(order[(size_t)i]);
        for (int i = 0; i < 24; i++) toks.push_back((llama_token)(1000 + i * 2603));
    }
    const int K = (int)toks.size();
    rows.assign((size_t)K, std::vector<float>());
    for (int at = 0; at < K; at += bs) {
        int m = std::min(bs, K - at);
        std::vector<llama_token> t; std::vector<int> pos, seq;
        for (int j = 0; j < m; j++) {
            llama_memory_seq_cp(mem, 0, 1 + j, -1, -1);
            t.push_back(toks[(size_t)(at + j)]); pos.push_back(n); seq.push_back(1 + j);
        }
        if (decode(t, pos, seq, false) != 0) return false;
        for (int j = 0; j < m; j++) logsoft(llama_get_logits_ith(ctx, j), rows[(size_t)(at + j)]);
        for (int j = 0; j < m; j++) llama_memory_seq_rm(mem, 1 + j, -1, -1);
    }
    llama_free(ctx);
    llama_model_free(model);
    return true;
}

// max / mean over the 24 likely-token rows (and the 24 others) of the largest |difference| among tokens with p > 1e-3
static void row_diffs(const std::vector<std::vector<float>> &a, const std::vector<std::vector<float>> &b, double out[4]) {
    double mx[2] = {0, 0}, sum[2] = {0, 0};
    for (size_t k = 0; k < a.size(); k++) {
        double d = row_diff(a[k], b[k], 1e-3);
        int g = k < 24 ? 0 : 1;
        mx[g] = std::max(mx[g], d); sum[g] += d;
    }
    out[0] = mx[0]; out[1] = sum[0] / 24; out[2] = mx[1]; out[3] = sum[1] / 24;
}

static int test_rows(const std::string &path, const std::string &ref_path, int threads) {
    std::printf("== ROWS: row of one token decoded alone vs inside a batch of K sequences (llama.cpp only)\n");
    std::vector<llama_token> toks;
    std::vector<std::vector<float>> alone, ref;
    int nv = 0;
    if (!run_rows(ref_path.empty() ? path : ref_path, threads, 1, toks, ref, nv)) { std::printf("failed\n"); return 1; }
    if (!run_rows(path, threads, 1, toks, alone, nv)) { std::printf("failed\n"); return 1; }
    std::printf("%-26s | likely tokens max / mean | other tokens max / mean   (nats, tokens with p > 1e-3)\n", "comparison");
    double d[4];
    if (!ref_path.empty()) {
        row_diffs(alone, ref, d);
        std::printf("%-26s | %9.5f / %9.6f | %9.5f / %9.6f\n", "model alone vs reference", d[0], d[1], d[2], d[3]);
    }
    for (int bs : {2, 3, 4, 5, 8, 16, 48}) {
        std::vector<std::vector<float>> b;
        if (!run_rows(path, threads, bs, toks, b, nv)) { std::printf("failed\n"); return 1; }
        char label[64];
        std::snprintf(label, sizeof label, "batch %d vs alone", bs);
        row_diffs(b, alone, d);
        std::printf("%-26s | %9.5f / %9.6f | %9.5f / %9.6f\n", label, d[0], d[1], d[2], d[3]);
        if (!ref_path.empty() && (bs == 4 || bs == 8)) {
            row_diffs(b, ref, d);
            std::snprintf(label, sizeof label, "batch %d vs reference", bs);
            std::printf("%-26s | %9.5f / %9.6f | %9.5f / %9.6f\n", label, d[0], d[1], d[2], d[3]);
        }
    }
    return 0;
}

static int test_dbg(Llm &m) {
    std::printf("== DBG: score of one word vs the number of candidates scored with it\n");
    std::vector<Ctx> ctxs = make_contexts(3, 12345);
    for (const Ctx &c : ctxs) {
        m.set_context(c.text, nullptr);
        std::printf("context '%.40s' truth '%s' lead '%s'\n", c.text.c_str(), c.truth.c_str(), m.lead().c_str());
        std::vector<std::string> others = {"the", "and", "to", "of", "a", "is", "that", "because", "tomorrow", "definitely", "restaurant",
            "Wednesday", "okay", "ok", "lol", "pneumonia", "unbelievably", "don't", "I'm", "it's", "naive", "can't", "won't", "y'all",
            "thanks", "hello", "thx", "gonna", "wanna", "you", "your", "there", "were", "where", "we", "went", "want", "was", "what"};
        for (int n : {1, 2, 3, 4, 5, 8, 16, 38}) {
            std::vector<std::string> w = {"tonight"};
            for (int i = 0; i + 1 < n; i++) w.push_back(others[(size_t)i]);
            std::vector<WordScore> r;
            ScoreStats ss;
            m.score_words(w, r, &ss);
            double lpA, firstA;
            m.reference_from_cache(m.word_tokens("tonight"), lpA, firstA);
            std::printf("  n=%2d  lp(tonight)=%.5f  naive=%.5f  diff=%.5f  nodes=%d decodes=%d\n", n, (double)r[0].lp, lpA, (double)r[0].lp - lpA, ss.nodes, ss.decodes);
        }
    }
    return 0;
}

// A cancelled call must report Cancelled, never Error (the app counts errors towards blocking the model), and the next call without a
// cancel must work. Part 1 is deterministic: a cancel while the text is evaluated empties the cache, so the next call evaluates the
// priming prefix again; a cancel there must also be Cancelled. Part 2: a second thread cancels at random moments while calls run.
static int test_cancel(Llm &m, int calls) {
    std::printf("== CANCEL: a cancelled call is Cancelled, never Error; the next call works\n");
    auto nm = [](Status s) { return s == Status::Ok ? "ok" : s == Status::Cancelled ? "cancelled" : "ERROR"; };
    int bad = 0;
    const std::string a = "We could meet at the station after work and then walk down to the ";
    const std::string b = a + "old harbour where the boats come in every evening, if the weather holds and nobody is late again. ";
    std::vector<WordScore> ws;
    ScoreStats ss;
    m.clear_cancel();
    Status s0 = m.set_context(a, nullptr);
    m.request_cancel();
    Status s1 = m.set_context(b, nullptr);   // new tokens: cancelled, the cache is reset
    Status s2 = m.set_context(a, nullptr);   // the priming prefix is evaluated again, the cancel still stands
    m.clear_cancel();
    Status s3 = m.set_context(a, nullptr);
    Status s4 = m.score_words({"harbour", "house", "hotel"}, ws, &ss);
    std::printf("  context %s; cancelled while evaluating the text: %s; cancelled while evaluating the priming prefix: %s; next call: %s, scoring: %s\n",
                nm(s0), nm(s1), nm(s2), nm(s3), nm(s4));
    if (s0 != Status::Ok || s1 != Status::Cancelled || s2 != Status::Cancelled || s3 != Status::Ok || s4 != Status::Ok) bad++;
    std::printf("  part 1 %s\n", bad ? "FAIL" : "PASS");

    std::string text;
    for (int i = 0; i < N_CORPUS && text.size() < 9000; i++) text += std::string(CORPUS[i]) + " ";
    std::vector<size_t> starts;
    for (size_t i = 1; i < text.size(); i++) if (text[i - 1] == ' ' && text[i] != ' ') starts.push_back(i);
    std::atomic<bool> stop{false};
    std::thread canceller([&] {
        std::mt19937 r(5);
        while (!stop.load()) { std::this_thread::sleep_for(std::chrono::microseconds(2000 + r() % 100000)); m.request_cancel(); }
    });
    // [kind][ok, cancelled, error]
    int n[3][3] = {{0}};
    int recovered = 0, after_cancel = 0;
    bool last_cancelled = false;
    auto put = [&](int kind, Status s) { n[kind][s == Status::Ok ? 0 : s == Status::Cancelled ? 1 : 2]++; };
    for (int k = 0; k < calls && k < (int)starts.size(); k++) {
        std::string before = text.substr(0, starts[(size_t)k]);
        if (before.size() > 600) before = before.substr(before.size() - 600);
        size_t e = text.find(' ', starts[(size_t)k]);
        std::string word = strip_punct(text.substr(starts[(size_t)k], e - starts[(size_t)k]));
        if (word.empty()) continue;
        m.clear_cancel();   // like the app's worker: a cancel belongs to the request it was meant for
        Status s = m.set_context(before, nullptr);
        put(0, s);
        if (last_cancelled) { after_cancel++; if (s == Status::Ok) recovered++; }
        last_cancelled = s == Status::Cancelled;
        if (s != Status::Ok) continue;
        std::vector<TokenLp> top;
        put(1, m.top_tokens(24, true, top));
        Status sc = m.score_words({word, word + "s", "the", "and", "really"}, ws, &ss);
        put(2, sc);
        if (sc == Status::Cancelled) last_cancelled = true;
    }
    stop = true;
    canceller.join();
    m.clear_cancel();
    const char *kinds[3] = {"set_context", "top_tokens", "score_words"};
    int errors = 0;
    for (int i = 0; i < 3; i++) {
        std::printf("  %-12s ok %d, cancelled %d, error %d\n", kinds[i], n[i][0], n[i][1], n[i][2]);
        errors += n[i][2];
    }
    std::printf("  a call after a cancelled one: %d, of them ok %d (the rest were cancelled again)\n", after_cancel, recovered);
    std::printf("  part 2 %s\n", errors ? "FAIL" : "PASS");
    std::printf("TEST CANCEL %s\n", bad || errors ? "FAIL" : "PASS");
    return bad || errors ? 1 : 0;
}

int main(int argc, char **argv) {
    if (argc < 2) { std::fprintf(stderr, "usage: %s MODEL [--threads N] [acc|edit|time|prime|all]\n", argv[0]); return 2; }
    std::string path = argv[1], mode = "all";
    Config cfg;
    cfg.n_threads = 8;
    int n_ctx = 240;
    std::string ref_path;
    for (int i = 2; i < argc; i++) {
        if (!std::strcmp(argv[i], "--threads") && i + 1 < argc) cfg.n_threads = std::atoi(argv[++i]);
        else if (!std::strcmp(argv[i], "--ref") && i + 1 < argc) ref_path = argv[++i];
        else if (!std::strcmp(argv[i], "--tol") && i + 1 < argc) g_tol = std::atof(argv[++i]);
        else if (!std::strcmp(argv[i], "--read") && i + 1 < argc) g_read = std::atoi(argv[++i]);
        else if (!std::strcmp(argv[i], "--strategy") && i + 1 < argc) cfg.strategy = (Strategy)std::atoi(argv[++i]);   // 0 auto, 1 batched, 2 sequential
        else if (!std::strcmp(argv[i], "--window") && i + 1 < argc) cfg.window_chars = std::atoi(argv[++i]);
        else if (!std::strcmp(argv[i], "--keep") && i + 1 < argc) cfg.window_keep = std::atoi(argv[++i]);
        else if (!std::strcmp(argv[i], "--nosnap")) cfg.snapshots = false;
        else if (!std::strcmp(argv[i], "--group") && i + 1 < argc) cfg.max_group = std::atoi(argv[++i]);
        else if (!std::strcmp(argv[i], "--contexts") && i + 1 < argc) n_ctx = std::atoi(argv[++i]);
        else if (!std::strcmp(argv[i], "--nopred")) g_nopred = true;
        else if (!std::strcmp(argv[i], "--prefetch")) g_prefetch = true;
        else if (!std::strcmp(argv[i], "--words") && i + 1 < argc) g_flow_words = std::atoi(argv[++i]);
#ifdef VB_LLM_FAST
        else if (!std::strcmp(argv[i], "--nomemo")) cfg.memo_contexts = 0;
        else if (!std::strcmp(argv[i], "--cost") && i + 1 < argc) { double a = 0, b = 0; std::sscanf(argv[++i], "%lf,%lf", &a, &b); cfg.cost_fixed_ms = a; cfg.cost_row_ms = b; }
#endif
        else mode = argv[i];
    }
    if (mode == "rows") return test_rows(path, ref_path, cfg.n_threads);
    Llm m, ref;
    std::string err;
    double t0 = now_ms();
    if (!m.load(path, cfg, &err)) { std::fprintf(stderr, "load failed: %s\n", err.c_str()); return 1; }
    std::printf("loaded in %.0f ms; vocab=%d threads=%d n_ctx=%d; RSS after load (one instance) %ld MB\n", now_ms() - t0, m.vocab_size(), cfg.n_threads, cfg.n_ctx, rss_mb());
    if (!ref.load(path, cfg, &err)) { std::fprintf(stderr, "load failed: %s\n", err.c_str()); return 1; }
    // vocabulary sanity: classification of a few tokens
    {
        int n_end = 0, n_start = 0;
        for (int t = 0; t < m.vocab_size(); t++) { n_end += m.token_ends_word(t); n_start += !m.piece(t).empty(); }
        std::printf("tokens with a piece: %d, word-ending tokens: %d\n", n_start, n_end);
        m.set_context("I am going to th", nullptr);
        std::vector<Token> a = m.word_tokens("the"), b = m.word_tokens("don't"), c = m.word_tokens("unbelievably");
        std::printf("tokens: ' the'=%zu, \" don't\"=%zu, ' unbelievably'=%zu; lead='%s' partial='%s'\n", a.size(), b.size(), c.size(), m.lead().c_str(), m.partial().c_str());
        for (Token t : c) std::printf("  [%s]", m.piece(t).c_str());
        std::printf("\n");
    }
    int rc = 0;
    if (mode == "dbg") return test_dbg(m);
    if (mode == "grow") return test_grow(m);
    if (mode == "probe") return test_probe(m);
    if (mode == "flow") return test_flow(m);
    if (mode == "cancel") return test_cancel(m, g_flow_words > 0 ? g_flow_words : 400);
#ifdef VB_LLM_FAST
    if (mode == "rowcost") return test_rowcost(m);
    if (mode == "memo" || mode == "all") rc |= test_memo(m, ref);
#endif
    if (mode == "acc" || mode == "all") rc |= test_acc(m, ref, n_ctx);
    if (mode == "edit" || mode == "all") rc |= test_edit(m, path, cfg);
    if (mode == "time" || mode == "all") rc |= test_time(m);
    if (mode == "prime") rc |= test_prime(m);
    std::printf("RSS at end: %ld MB\n", rss_mb());
    return rc;
}
