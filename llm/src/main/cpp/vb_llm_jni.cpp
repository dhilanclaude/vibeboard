// SPDX-License-Identifier: GPL-3.0-only
// JNI bridge for dev.vibeboard.llm.NativeLlm. One model per process; the Kotlin worker thread is the only
// caller except cancel(). Every entry is guarded: no C++ exception may cross into the JVM and no call touches
// the model when it is not loaded.
#include <jni.h>

#include <cstring>
#include <exception>
#include <mutex>
#include <string>
#include <vector>

#include "vb_llm.h"

namespace {

// Two model slots: the live model (0) and the comparison model (1). The slot a call uses is the calling thread's (NativeLlm.select, set once by each engine's worker thread); cancel and clearCancel name the slot.
struct Slot { vb::Llm llm; std::mutex mu; std::vector<vb::NextWord> next; };
Slot g_slots[2];
thread_local int t_slot = 0;
std::mutex g_init_mutex;
#define g_llm (g_slots[t_slot].llm)
#define g_mutex (g_slots[t_slot].mu)
#define g_next (g_slots[t_slot].next)

std::string to_utf8(JNIEnv *env, jstring s) {
    if (!s) return std::string();
    const jsize n = env->GetStringLength(s);
    const jchar *u = env->GetStringChars(s, nullptr);
    if (!u) return std::string();
    std::string out;
    out.reserve((size_t)n * 2);
    for (jsize i = 0; i < n; i++) {
        uint32_t c = u[i];
        if (c >= 0xD800 && c <= 0xDBFF && i + 1 < n && u[i + 1] >= 0xDC00 && u[i + 1] <= 0xDFFF) {
            c = 0x10000 + ((c - 0xD800) << 10) + (u[i + 1] - 0xDC00);
            i++;
        } else if (c >= 0xD800 && c <= 0xDFFF) {
            c = 0xFFFD;
        }
        if (c < 0x80) out += (char)c;
        else if (c < 0x800) { out += (char)(0xC0 | (c >> 6)); out += (char)(0x80 | (c & 0x3F)); }
        else if (c < 0x10000) { out += (char)(0xE0 | (c >> 12)); out += (char)(0x80 | ((c >> 6) & 0x3F)); out += (char)(0x80 | (c & 0x3F)); }
        else { out += (char)(0xF0 | (c >> 18)); out += (char)(0x80 | ((c >> 12) & 0x3F)); out += (char)(0x80 | ((c >> 6) & 0x3F)); out += (char)(0x80 | (c & 0x3F)); }
    }
    env->ReleaseStringChars(s, u);
    return out;
}

jstring from_utf8(JNIEnv *env, const std::string &s) {
    std::vector<jchar> u;
    u.reserve(s.size());
    for (size_t i = 0; i < s.size();) {
        uint32_t cp;
        size_t at = i;
        if (!vb::next_cp(s, at, cp)) { u.push_back(0xFFFD); i++; continue; }
        i = at;
        if (cp >= 0x10000) {
            cp -= 0x10000;
            u.push_back((jchar)(0xD800 + (cp >> 10)));
            u.push_back((jchar)(0xDC00 + (cp & 0x3FF)));
        } else {
            u.push_back((jchar)cp);
        }
    }
    return env->NewString(u.data(), (jsize)u.size());
}

jdoubleArray doubles(JNIEnv *env, const std::vector<double> &v) {
    jdoubleArray a = env->NewDoubleArray((jsize)v.size());
    if (a && !v.empty()) env->SetDoubleArrayRegion(a, 0, (jsize)v.size(), v.data());
    return a;
}

double code(vb::Status s) { return s == vb::Status::Ok ? 0 : s == vb::Status::Cancelled ? 1 : 2; }

}  // namespace

extern "C" {

// Returns llama.cpp's CPU feature string, or "" if no ggml CPU backend could be loaded.
JNIEXPORT jstring JNICALL Java_dev_vibeboard_llm_NativeLlm_init(JNIEnv *env, jclass, jstring libDir) {
    try {
        std::lock_guard<std::mutex> lock(g_init_mutex);
        return from_utf8(env, vb::Llm::init_backends(to_utf8(env, libDir)));
    } catch (...) {
        return from_utf8(env, std::string());
    }
}

// Returns "" on success, else a short error description (never contains user text).
JNIEXPORT jstring JNICALL Java_dev_vibeboard_llm_NativeLlm_load(JNIEnv *env, jclass, jstring path, jint nCtx, jint threads) {
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        vb::Config cfg;
        cfg.n_ctx = nCtx > 0 ? nCtx : 512;
        cfg.n_threads = threads > 0 ? threads : 4;
        std::string err;
        g_llm.clear_cancel();
        if (g_llm.load(to_utf8(env, path), cfg, &err)) return from_utf8(env, std::string());
        return from_utf8(env, err.empty() ? std::string("load failed") : err);
    } catch (const std::exception &e) {
        return from_utf8(env, std::string("load exception: ") + e.what());
    } catch (...) {
        return from_utf8(env, "load exception");
    }
}

JNIEXPORT void JNICALL Java_dev_vibeboard_llm_NativeLlm_unload(JNIEnv *, jclass) {
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        g_llm.unload();
    } catch (...) {
    }
}

JNIEXPORT jboolean JNICALL Java_dev_vibeboard_llm_NativeLlm_isLoaded(JNIEnv *, jclass) {
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        return g_llm.loaded() ? JNI_TRUE : JNI_FALSE;
    } catch (...) {
        return JNI_FALSE;
    }
}

JNIEXPORT void JNICALL Java_dev_vibeboard_llm_NativeLlm_setThreads(JNIEnv *, jclass, jint n) {
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (g_llm.loaded()) g_llm.set_threads(n);
    } catch (...) {
    }
}

// Lock-free on purpose: called from other threads while a long operation holds the mutex.
JNIEXPORT void JNICALL Java_dev_vibeboard_llm_NativeLlm_cancel(JNIEnv *, jclass) { g_llm.request_cancel(); }
JNIEXPORT void JNICALL Java_dev_vibeboard_llm_NativeLlm_clearCancel(JNIEnv *, jclass) { g_llm.clear_cancel(); }
JNIEXPORT void JNICALL Java_dev_vibeboard_llm_NativeLlm_select(JNIEnv *, jclass, jint slot) { t_slot = slot == 1 ? 1 : 0; }
JNIEXPORT void JNICALL Java_dev_vibeboard_llm_NativeLlm_cancelSlot(JNIEnv *, jclass, jint slot) { g_slots[slot == 1 ? 1 : 0].llm.request_cancel(); }
JNIEXPORT void JNICALL Java_dev_vibeboard_llm_NativeLlm_clearCancelSlot(JNIEnv *, jclass, jint slot) { g_slots[slot == 1 ? 1 : 0].llm.clear_cancel(); }

// [status, ms, msTokenize, nTokens, nEvaluated, nReused, restored, fresh, windowJump, windowReset]
JNIEXPORT jdoubleArray JNICALL Java_dev_vibeboard_llm_NativeLlm_setContext(JNIEnv *env, jclass, jstring text) {
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (!g_llm.loaded()) return doubles(env, {2});
        vb::ContextStats st;
        vb::Status s = g_llm.set_context(to_utf8(env, text), &st);
        return doubles(env, {code(s), st.ms, st.ms_tokenize, (double)st.n_tokens, (double)st.n_evaluated,
                             (double)st.n_reused, st.restored ? 1.0 : 0.0, st.fresh ? 1.0 : 0.0,
                             st.window_jump ? 1.0 : 0.0, st.window_reset ? 1.0 : 0.0, (double)st.n_prefix, (double)st.n_words});
    } catch (...) {
        return doubles(env, {2});
    }
}

// [status, ms, msTokenize, msCopy, msDecode, msPost, nodes, decodes, unique, groups, memoHits, rows, flatGroups, costFixedMs,
//  costRowMs, then 3 per word:
//  firstLogProb, wholeWordLogProb, tokenCount]; -inf where a word could not be scored.
JNIEXPORT jdoubleArray JNICALL Java_dev_vibeboard_llm_NativeLlm_scoreWords(JNIEnv *env, jclass, jobjectArray words) {
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (!g_llm.loaded()) return doubles(env, {2});
        const jsize n = env->GetArrayLength(words);
        std::vector<std::string> w;
        w.reserve((size_t)n);
        for (jsize i = 0; i < n; i++) {
            jstring s = (jstring)env->GetObjectArrayElement(words, i);
            w.push_back(to_utf8(env, s));
            env->DeleteLocalRef(s);
        }
        std::vector<vb::WordScore> res;
        vb::ScoreStats st;
        vb::Status s = g_llm.score_words(w, res, &st);
        std::vector<double> out = {code(s), st.ms, st.ms_tokenize, st.ms_copy, st.ms_decode, st.ms_post,
                                   (double)st.nodes, (double)st.decodes, (double)st.unique, (double)st.groups,
                                   (double)st.memo_hits, (double)st.rows, (double)st.flat_groups, st.cost_fixed, st.cost_row};
        for (size_t i = 0; i < w.size(); i++) {
            const vb::WordScore r = i < res.size() ? res[i] : vb::WordScore();
            out.push_back(r.first_lp);
            out.push_back(r.lp);
            out.push_back(r.n_tokens);
            out.push_back(r.end_c);
            out.push_back(r.end_p);
            out.push_back(r.end_s);
            out.push_back(r.end_e);
        }
        return doubles(env, out);
    } catch (...) {
        return doubles(env, {2});
    }
}

// Thread pool, thread counts per decode kind, spin level and cpu mask (0 = none) of the loaded model; "" or what was refused.
JNIEXPORT jstring JNICALL Java_dev_vibeboard_llm_NativeLlm_configureThreads(JNIEnv *env, jclass, jboolean pool, jint batch, jint single, jint poll, jlong mask) {
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (!g_llm.loaded()) return from_utf8(env, "not loaded");
        vb::ThreadConfig c;
        c.pool = pool == JNI_TRUE;
        c.batch_threads = batch;
        c.single_threads = single;
        c.poll = poll;
        c.cpu_mask = (uint64_t)mask;
        std::string note;
        if (g_llm.configure_threads(c, &note) != vb::Status::Ok && note.empty()) note = "failed";
        return from_utf8(env, note);
    } catch (...) {
        return from_utf8(env, "exception");
    }
}

// Milliseconds of `reps` back-to-back decodes of one token each (empty on failure).
JNIEXPORT jdoubleArray JNICALL Java_dev_vibeboard_llm_NativeLlm_probeDecode(JNIEnv *env, jclass, jint reps) {
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (!g_llm.loaded()) return doubles(env, {});
        std::vector<double> ms;
        if (g_llm.probe_decode(reps, ms) != vb::Status::Ok) return doubles(env, {});
        return doubles(env, ms);
    } catch (...) {
        return doubles(env, {});
    }
}

// strategy: 0 auto, 1 batched, 2 sequential, 3 flat (one decode per group), 4 cost (flat or batched per group, by the measured decode cost)
JNIEXPORT void JNICALL Java_dev_vibeboard_llm_NativeLlm_setStrategy(JNIEnv *, jclass, jint s) {
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        g_llm.set_strategy(s == 4 ? vb::Strategy::Cost : s == 3 ? vb::Strategy::Flat : s == 2 ? vb::Strategy::Sequential : s == 1 ? vb::Strategy::Batched : vb::Strategy::Auto);
    } catch (...) {
    }
}

// [status, saveMs, restoreMs]: copying the context state to a spare sequence and back
JNIEXPORT jdoubleArray JNICALL Java_dev_vibeboard_llm_NativeLlm_stateOps(JNIEnv *env, jclass) {
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (!g_llm.loaded()) return doubles(env, {2, 0, 0});
        double a = 0, b = 0;
        vb::Status s = g_llm.time_state_ops(20, a, b);
        return doubles(env, {code(s), a, b});
    } catch (...) {
        return doubles(env, {2, 0, 0});
    }
}

// [status, maxLogProbDifference] between evaluating the text in one decode and in chunks of `chunk` tokens
JNIEXPORT jdoubleArray JNICALL Java_dev_vibeboard_llm_NativeLlm_consistency(JNIEnv *env, jclass, jstring text, jint chunk) {
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (!g_llm.loaded()) return doubles(env, {2, 0});
        double diff = 0;
        vb::Status s = g_llm.consistency_check(to_utf8(env, text), diff, chunk > 0 ? chunk : 13);
        return doubles(env, {code(s), diff});
    } catch (...) {
        return doubles(env, {2, 0});
    }
}

// Words of the best continuations; the matching numbers come from nextWordScores().
JNIEXPORT jobjectArray JNICALL Java_dev_vibeboard_llm_NativeLlm_nextWords(JNIEnv *env, jclass, jint k, jstring prefix) {
    jclass str = env->FindClass("java/lang/String");
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        g_next.clear();
        if (g_llm.loaded()) {
            vb::ScoreStats st;
            g_llm.next_words(k, to_utf8(env, prefix), g_next, vb::NextOptions(), &st);
        }
        jobjectArray a = env->NewObjectArray((jsize)g_next.size(), str, nullptr);
        for (size_t i = 0; a && i < g_next.size(); i++) {
            jstring s = from_utf8(env, g_next[i].word);
            env->SetObjectArrayElement(a, (jsize)i, s);
            env->DeleteLocalRef(s);
        }
        return a;
    } catch (...) {
        return env->NewObjectArray(0, str, nullptr);
    }
}

// 3 per word of the last nextWords() call: firstLogProb, wholeWordLogProb, tokenCount
JNIEXPORT jdoubleArray JNICALL Java_dev_vibeboard_llm_NativeLlm_nextWordScores(JNIEnv *env, jclass) {
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        std::vector<double> out;
        for (const vb::NextWord &w : g_next) { out.push_back(w.first_lp); out.push_back(w.lp); out.push_back(w.n_tokens); }
        return doubles(env, out);
    } catch (...) {
        return doubles(env, {});
    }
}

// [status, then (token id, log-prob) per token]: the k best next tokens (word starts only if asked), best first. Needs setContext first.
JNIEXPORT jdoubleArray JNICALL Java_dev_vibeboard_llm_NativeLlm_topTokens(JNIEnv *env, jclass, jint k, jboolean wordStartsOnly) {
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (!g_llm.loaded()) return doubles(env, {2});
        std::vector<vb::TokenLp> t;
        vb::Status s = g_llm.top_tokens(k, wordStartsOnly != JNI_FALSE, t);
        std::vector<double> out;
        out.push_back(code(s));
        for (const vb::TokenLp &x : t) { out.push_back(x.tok); out.push_back(x.lp); }
        return doubles(env, out);
    } catch (...) {
        return doubles(env, {2});
    }
}

// P(the next token begins with a space and an emoji) after the context, -1 without one. Needs setContext first.
JNIEXPORT jdouble JNICALL Java_dev_vibeboard_llm_NativeLlm_emojiStart(JNIEnv *, jclass) {
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        return g_llm.loaded() ? g_llm.emoji_start() : -1.0;
    } catch (...) {
        return -1.0;
    }
}

// The first token of lead+word for each word (-1: cannot be tokenised). Independent of the context.
JNIEXPORT jintArray JNICALL Java_dev_vibeboard_llm_NativeLlm_firstTokens(JNIEnv *env, jclass, jobjectArray words, jstring lead) {
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        const jsize n = words ? env->GetArrayLength(words) : 0;
        std::vector<jint> out((size_t)n, -1);
        if (g_llm.loaded()) {
            std::vector<std::string> w((size_t)n);
            for (jsize i = 0; i < n; i++) {
                jstring s = (jstring)env->GetObjectArrayElement(words, i);
                w[(size_t)i] = to_utf8(env, s);
                if (s) env->DeleteLocalRef(s);
            }
            std::vector<vb::Token> t = g_llm.first_tokens(w, to_utf8(env, lead));
            for (jsize i = 0; i < n; i++) out[(size_t)i] = t[(size_t)i];
        }
        jintArray a = env->NewIntArray(n);
        if (a && n > 0) env->SetIntArrayRegion(a, 0, n, out.data());
        return a;
    } catch (...) {
        return env->NewIntArray(0);
    }
}

// Word memo: contexts kept (0 = off; see vb::Config::memo_contexts). Any change drops what is held.
JNIEXPORT void JNICALL Java_dev_vibeboard_llm_NativeLlm_setMemo(JNIEnv *, jclass, jint contexts) {
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        g_llm.clear_memo();
        g_llm.set_memo(contexts);
    } catch (...) {
    }
}

// Replaces the priming text (the prefix the model reads before the user's text); "" on success.
JNIEXPORT jstring JNICALL Java_dev_vibeboard_llm_NativeLlm_setPriming(JNIEnv *env, jclass, jstring text) {
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        if (g_llm.set_priming(to_utf8(env, text))) return from_utf8(env, std::string());
        return from_utf8(env, "priming evaluation failed");
    } catch (...) {
        return from_utf8(env, "priming exception");
    }
}

}  // extern "C"

// The text of each token id as the vocabulary spells it ("" for an id out of range or text that is not valid UTF-8). Context independent: the key
// prior's letter table (dev.vibeboard.engine.decode.ModelLetterTable) needs the texts of the word-start tokens that topTokens ranked.
extern "C" JNIEXPORT jobjectArray JNICALL Java_dev_vibeboard_llm_NativeLlm_tokenPieces(JNIEnv *env, jclass, jintArray ids) {
    jclass str = env->FindClass("java/lang/String");
    try {
        std::lock_guard<std::mutex> lock(g_mutex);
        const jsize n = ids == nullptr ? 0 : env->GetArrayLength(ids);
        std::vector<jint> v((size_t)n);
        if (n > 0) env->GetIntArrayRegion(ids, 0, n, v.data());
        jobjectArray a = env->NewObjectArray(n, str, nullptr);
        const std::string none;
        for (jsize i = 0; a && i < n; i++) {
            const bool ok = g_llm.loaded() && v[(size_t)i] >= 0 && v[(size_t)i] < g_llm.vocab_size();
            const std::string &p = ok ? g_llm.piece((vb::Token)v[(size_t)i]) : none;
            jstring s = from_utf8(env, vb::is_valid_utf8(p) ? p : none);
            env->SetObjectArrayElement(a, i, s);
            env->DeleteLocalRef(s);
        }
        return a;
    } catch (...) {
        return env->NewObjectArray(0, str, nullptr);
    }
}
