// SPDX-License-Identifier: GPL-3.0-only
// Portions derived from Lokey (MIT), Copyright (c) 2026 Nicolo' D'Evangelista; see NOTICE.
// Vibeboard on-device language model core. See vb_llm.h and NOTICE (Lokey, MIT).
#include "vb_llm.h"

#include <algorithm>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <map>
#include <unordered_map>

#include "llama.h"
#include "ggml-backend.h"
#if defined(__linux__) || defined(__ANDROID__)
#include <sched.h>
#endif

namespace vb {

namespace {

constexpr int SEQ_MAIN = 0;
constexpr int SEQ_SNAP_FIRST = 1;      // 1..4 ring of snapshots
constexpr int SNAP_RING = 4;
constexpr int SEQ_PINNED = 5;          // the priming prefix
constexpr int SEQ_SCRATCH = 6;         // reference scoring
constexpr int SEQ_BRANCH_FIRST = 7;    // scoring branches
constexpr int MAX_WORD_TOKENS = 24;
constexpr int MAX_BODY_BYTES = 4096;
constexpr int FLAT_MAX_OUTPUTS = 64;   // = n_outputs_max of the context: logits rows one decode can return

double now_ms() {
    using namespace std::chrono;
    return duration<double, std::milli>(steady_clock::now().time_since_epoch()).count();
}

std::string g_log;  // diagnostics only (llama.cpp warnings/errors never contain user text)

void log_cb(ggml_log_level level, const char *text, void *) {
    if (level == GGML_LOG_LEVEL_ERROR || level == GGML_LOG_LEVEL_WARN) {
        g_log += text;
        if (g_log.size() > 4000) g_log.erase(0, g_log.size() - 2000);
    }
    if (std::getenv("VB_LLM_VERBOSE")) std::fputs(text, stderr);
}

bool abort_cb(void *data) { return static_cast<std::atomic<bool> *>(data)->load(std::memory_order_relaxed); }

size_t lcp(const std::vector<Token> &a, const std::vector<Token> &b) {
    size_t n = std::min(a.size(), b.size()), i = 0;
    while (i < n && a[i] == b[i]) i++;
    return i;
}

bool starts_with(const std::vector<Token> &a, const std::vector<Token> &prefix) {
    return a.size() >= prefix.size() && std::equal(prefix.begin(), prefix.end(), a.begin());
}

char lower_ascii(char c) { return (c >= 'A' && c <= 'Z') ? char(c + 32) : c; }

}  // namespace

// ---------------------------------------------------------------------------------------------
// text classification

bool next_cp(const std::string &s, size_t &i, uint32_t &cp) {
    size_t n = s.size();
    if (i >= n) return false;
    unsigned char c = (unsigned char)s[i];
    int len;
    uint32_t v;
    if (c < 0x80) { cp = c; i++; return true; }
    if (c >= 0xC2 && c <= 0xDF) { len = 2; v = c & 0x1F; }
    else if (c >= 0xE0 && c <= 0xEF) { len = 3; v = c & 0x0F; }
    else if (c >= 0xF0 && c <= 0xF4) { len = 4; v = c & 0x07; }
    else return false;
    if (i + len > n) return false;
    for (int k = 1; k < len; k++) {
        unsigned char d = (unsigned char)s[i + k];
        if ((d & 0xC0) != 0x80) return false;
        v = (v << 6) | (d & 0x3F);
    }
    if ((len == 3 && v < 0x800) || (len == 4 && (v < 0x10000 || v > 0x10FFFF)) || (v >= 0xD800 && v <= 0xDFFF))
        return false;
    cp = v;
    i += len;
    return true;
}

bool is_valid_utf8(const std::string &s) {
    for (size_t i = 0; i < s.size();) {
        uint32_t cp;
        if (!next_cp(s, i, cp)) return false;
    }
    return true;
}

bool is_word_cp(uint32_t c) {
    if (c < 0x80) return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || c == '\'' || c == '_';
    if (c == 0x2019) return true;                       // typographic apostrophe
    if (c < 0xC0) return c == 0xAA || c == 0xB5 || c == 0xBA;
    if (c == 0xD7 || c == 0xF7) return false;
    if (c >= 0x2000 && c <= 0x2BFF) return false;       // punctuation, symbols, arrows
    if (c >= 0x3000 && c <= 0x303F) return false;       // CJK punctuation
    if ((c >= 0xFE30 && c <= 0xFE6F) || (c >= 0xFF00 && c <= 0xFF0F) || (c >= 0xFF1A && c <= 0xFF20)) return false;
    if ((c >= 0x1F000 && c <= 0x1FAFF) || (c >= 0xE000 && c <= 0xF8FF) || c == 0xFEFF) return false;
    return true;
}

namespace {
bool ends_with_bytes(const std::string &s, const char *suffix) {
    size_t n = std::strlen(suffix);
    return s.size() >= n && std::memcmp(s.data() + s.size() - n, suffix, n) == 0;
}
}  // namespace

Split split_text(const std::string &text) {
    Split out;
    // Start of the trailing run of word characters.
    size_t run = std::string::npos;
    for (size_t i = 0; i < text.size();) {
        size_t at = i;
        uint32_t cp;
        if (!next_cp(text, i, cp)) { i = at + 1; run = std::string::npos; continue; }
        if (!is_word_cp(cp)) run = std::string::npos;
        else if (run == std::string::npos) run = at;
    }
    if (run == std::string::npos) run = text.size();
    while (run < text.size()) {  // an opening quote is not part of the word
        if (text[run] == '\'') run++;
        else if (text.compare(run, 3, "\xE2\x80\x99") == 0) run += 3;
        else break;
    }
    out.partial = text.substr(run);
    std::string r = text.substr(0, run);
    bool had_space = false;
    for (;;) {
        if (!r.empty() && (r.back() == ' ' || r.back() == '\t')) { r.pop_back(); had_space = true; }
        else if (ends_with_bytes(r, "\xC2\xA0")) { r.resize(r.size() - 2); had_space = true; }
        else break;
    }
    if (r.empty() || r.back() == '\n') out.lead = "";
    else if (had_space) out.lead = " ";
    else {
        const char last = r.back();
        bool opening = std::strchr("([{\"'<-/@#$&", last) != nullptr || ends_with_bytes(r, "\xE2\x80\x9C") ||
                       ends_with_bytes(r, "\xE2\x80\x98");
        out.lead = opening ? "" : " ";
    }
    out.body = std::move(r);
    return out;
}

// ---------------------------------------------------------------------------------------------
// batch helper

struct Llm::Batch {
    std::vector<llama_token> tok;
    std::vector<llama_pos> pos;
    std::vector<int32_t> nseq;
    std::vector<llama_seq_id> seq;
    std::vector<llama_seq_id *> seqp;
    std::vector<int8_t> lg;
    void clear() { tok.clear(); pos.clear(); nseq.clear(); seq.clear(); lg.clear(); }
    void add(Token t, int p, int s, bool logits) {
        tok.push_back(t); pos.push_back(p); nseq.push_back(1); seq.push_back(s); lg.push_back(logits ? 1 : 0);
    }
    llama_batch view() {
        seqp.resize(tok.size());
        for (size_t i = 0; i < tok.size(); i++) seqp[i] = &seq[i];
        llama_batch b{};
        b.n_tokens = (int32_t)tok.size();
        b.token = tok.data();
        b.pos = pos.data();
        b.n_seq_id = nseq.data();
        b.seq_id = seqp.data();
        b.logits = lg.data();
        return b;
    }
};

// ---------------------------------------------------------------------------------------------
// lifecycle

namespace {
bool g_backends_ready = false;
std::string g_system_info;
}  // namespace

std::string Llm::init_backends(const std::string &lib_dir) {
    if (!g_backends_ready) {
        llama_log_set(log_cb, nullptr);
        // The pinned llama.cpp has a tiled K-quant matmul that is used from 8 rows up. Measured (llm/NOTICE, host test
        // "rows"): it changes log-probs of Q4_K/Q6_K models by 0.3-0.7 nats against the standard kernel, so scores would
        // depend on how many candidates share a decode. Off, the standard kernel is used for every batch size.
        // Read once by ggml at its first matmul, so it must be set before the backend is initialised.
        setenv("GGML_CPU_TILED_MM", "0", 1);
#ifdef VB_BACKEND_DL
        if (!lib_dir.empty()) ggml_backend_load_all_from_path(lib_dir.c_str());
        if (ggml_backend_dev_count() == 0) return std::string();
#else
        (void)lib_dir;
#endif
        llama_backend_init();
        const char *info = llama_print_system_info();
        g_system_info = info ? info : "";
        g_backends_ready = true;
    }
    return g_system_info;
}

Llm::Llm() {}
Llm::~Llm() { unload(); }

const std::string &Llm::last_log() const { return g_log; }

bool Llm::load(const std::string &path, const Config &cfg, std::string *error) {
    unload();
    cfg_ = cfg;
    threads_ = cfg.n_threads;
    if (!g_backends_ready && init_backends(std::string()).empty() && !g_backends_ready) {
        if (error) *error = "no ggml CPU backend available";
        return false;
    }
    g_log.clear();
    llama_model_params mp = llama_model_default_params();
    mp.n_gpu_layers = 0;
    model_ = llama_model_load_from_file(path.c_str(), mp);
    if (!model_) {
        if (error) *error = "model load failed: " + g_log.substr(0, 300);
        return false;
    }
    n_batch_ = 128;
    llama_context_params cp = llama_context_default_params();
    cp.n_ctx = (uint32_t)cfg.n_ctx;
    cp.n_batch = (uint32_t)n_batch_;
    cp.n_ubatch = (uint32_t)n_batch_;
    cp.n_seq_max = (uint32_t)(SEQ_BRANCH_FIRST + cfg.max_group);
    cp.n_outputs_max = 64;
    cp.n_threads = threads_;
    cp.n_threads_batch = threads_;
    cp.kv_unified = true;       // sequences share cells, so snapshots and branches cost no extra context
    cp.offload_kqv = false;
    cp.op_offload = false;
    cp.no_perf = true;
    cp.abort_callback = abort_cb;
    cp.abort_callback_data = &cancel_;
    ctx_ = llama_init_from_model(model_, cp);
    if (!ctx_) {
        if (error) *error = "context creation failed: " + g_log.substr(0, 300);
        llama_model_free(model_);
        model_ = nullptr;
        return false;
    }
    vocab_ = llama_model_get_vocab(model_);
    build_vocab();
    configure_threads(cfg.thread, nullptr);
    free_seqs_.clear();
    seq_used_.assign(SEQ_BRANCH_FIRST + cfg.max_group, 0);
    for (int s = SEQ_BRANCH_FIRST + cfg.max_group - 1; s >= SEQ_BRANCH_FIRST; s--) free_seqs_.push_back(s);
    if (!build_prefix()) {
        if (error) *error = "priming evaluation failed: " + g_log.substr(0, 300);
        unload();
        return false;
    }
    return true;
}

void Llm::unload() {
    has_anchor_ = false;
    drop_pool();
    snaps_.clear();
    memo_.clear();
    cache_.clear();
    root_.clear();
    root_valid_ = false;
    if (ctx_) llama_free(ctx_);
    free_retired();
    if (model_) llama_model_free(model_);
    ctx_ = nullptr;
    model_ = nullptr;
    vocab_ = nullptr;
    pieces_.clear();
    is_end_.clear();
    cls_.clear();
    emoji_starts_.clear();
    start_plain_.clear();
    start_space_.clear();
    n_vocab_ = 0;
}

void Llm::set_threads(int n) {
    threads_ = std::max(1, n);
    ThreadConfig t = cfg_.thread;
    t.batch_threads = threads_;
    t.single_threads = t.single_threads > 0 ? std::min(t.single_threads, threads_) : 0;
    cfg_.thread = t;
    if (ctx_) configure_threads(t, nullptr);   // the pool has a fixed size
}


// ---------------------------------------------------------------------------------------------
// threads

namespace {
typedef ggml_threadpool_t (*pool_new_fn)(struct ggml_threadpool_params *);
typedef void (*pool_free_fn)(ggml_threadpool_t);

ggml_backend_reg_t cpu_reg() {
    ggml_backend_dev_t dev = ggml_backend_dev_by_type(GGML_BACKEND_DEVICE_TYPE_CPU);
    return dev ? ggml_backend_dev_backend_reg(dev) : nullptr;
}
}  // namespace

// The CPU backend keeps the pointer of the pool it used last and pauses it when it is handed another one (or none) at the
// next decode: a pool must not be freed before a decode has moved the backend on, or that pause touches freed memory
// (the model layer hung in the JVM tests). A dropped pool is retired and freed after the next decode, or with the context.
void Llm::drop_pool() {
    if (!pool_) return;
    if (ctx_) llama_detach_threadpool(ctx_);
    retired_.push_back(pool_);
    pool_ = nullptr;
}

void Llm::free_retired() {
    if (retired_.empty()) return;
    ggml_backend_reg_t reg = cpu_reg();
    pool_free_fn fr = reg ? (pool_free_fn)ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_free") : nullptr;
    if (fr) for (void *p : retired_) fr((ggml_threadpool_t)p);
    retired_.clear();
}

int Llm::decode_call(llama_batch b) {
    const double t0 = now_ms();
    int rc = llama_decode(ctx_, b);
    if (rc == 0) cost_observe(b.n_tokens, now_ms() - t0);
    free_retired();
    return rc;
}

// ms = fixed + per_row * rows, weighted least squares with a forgetting factor (recent decodes count most: thermal state, other load)
void Llm::cost_observe(int rows, double ms) {
    if (rows <= 0 || !(ms >= 0) || ms > 5000) return;
    const double f = 0.98, x = rows;
    cs0_ = cs0_ * f + 1; cs1_ = cs1_ * f + x; cs2_ = cs2_ * f + x * x; ct0_ = ct0_ * f + ms; ct1_ = ct1_ * f + x * ms;
}

void Llm::cost_model(double &fixed, double &per_row) const {
    fixed = 6.0; per_row = 2.0;   // until there is enough data: a desktop core's numbers (host test rowcost)
    if (cfg_.cost_fixed_ms > 0 && cfg_.cost_row_ms > 0) { fixed = cfg_.cost_fixed_ms; per_row = cfg_.cost_row_ms; return; }
    const double det = cs0_ * cs2_ - cs1_ * cs1_;
    if (cs0_ < 8 || det <= 1e-6 * cs0_ * cs2_ || det <= 0) return;   // too few decodes, or all of the same size
    double b = (cs0_ * ct1_ - cs1_ * ct0_) / det;
    double a = (ct0_ - b * cs1_) / cs0_;
    per_row = std::max(0.01, b);
    fixed = std::max(0.1, a);
}

Status Llm::configure_threads(const ThreadConfig &c, std::string *note) {
    if (!ctx_) return Status::Error;
    auto say = [&](const char *s) { if (note) { if (!note->empty()) *note += "; "; *note += s; } };
    drop_pool();
    ThreadConfig t = c;
    if (t.batch_threads <= 0) t.batch_threads = threads_;
    if (t.single_threads <= 0) t.single_threads = t.batch_threads;
    t.batch_threads = std::min(std::max(1, t.batch_threads), 32);
    t.single_threads = std::min(std::max(1, t.single_threads), t.batch_threads);
    // a pool is as large as its decodes use: a smaller thread count than the pool has (n_threads_cur) hung ggml in the JVM tests
    if (t.pool) t.single_threads = t.batch_threads;
    t.poll = std::min(std::max(0, t.poll), 100);
    cfg_.thread = t;
    threads_ = t.batch_threads;
#if defined(__linux__) || defined(__ANDROID__)
    // the pool's threads inherit the cpu mask of the thread that creates them
    cpu_set_t cur;
    if (!affinity_saved_ && sched_getaffinity(0, sizeof(cur), &cur) == 0) {
        affinity_orig_.assign((const char *)&cur, (const char *)&cur + sizeof(cur));
        affinity_saved_ = true;
    }
    if (t.cpu_mask != 0) {
        cpu_set_t set;
        CPU_ZERO(&set);
        for (int i = 0; i < 64; i++) if (t.cpu_mask >> i & 1) CPU_SET(i, &set);
        if (sched_setaffinity(0, sizeof(set), &set) != 0) say("cpu affinity refused");
    } else if (affinity_saved_) {
        if (sched_setaffinity(0, affinity_orig_.size(), (const cpu_set_t *)affinity_orig_.data()) != 0) say("cpu affinity not restored");
    }
#else
    if (t.cpu_mask != 0) say("cpu affinity not supported");
#endif
    if (t.pool) {
        ggml_backend_reg_t reg = cpu_reg();
        pool_new_fn mk = reg ? (pool_new_fn)ggml_backend_reg_get_proc_address(reg, "ggml_threadpool_new") : nullptr;
        if (mk) {
            struct ggml_threadpool_params p = ggml_threadpool_params_default(t.batch_threads);
            p.poll = (uint32_t)t.poll;
            pool_ = mk(&p);
        }
        if (pool_) llama_attach_threadpool(ctx_, (ggml_threadpool_t)pool_, nullptr);
        else say("thread pool not available");
    }
    llama_set_n_threads(ctx_, t.single_threads, t.batch_threads);
    return Status::Ok;
}

Status Llm::probe_decode(int reps, std::vector<double> &ms) {
    ms.clear();
    if (!ctx_ || !root_valid_ || reps < 1) return Status::Error;
    llama_memory_t mem = llama_get_memory(ctx_);
    std::vector<Token> tok = tokenize(" the");
    if (tok.empty()) return Status::Error;
    llama_memory_seq_rm(mem, SEQ_SCRATCH, -1, -1);
    llama_memory_seq_cp(mem, SEQ_MAIN, SEQ_SCRATCH, -1, -1);
    Batch b;
    Status result = Status::Ok;
    for (int i = 0; i < reps + 1 && result == Status::Ok; i++) {   // the first decode is a warm-up and not reported
        b.clear();
        b.add(tok[0], (int)cache_.size() + i, SEQ_SCRATCH, true);
        double t0 = now_ms();
        int rc = decode_call(b.view());
        double t1 = now_ms();
        if (rc != 0) result = rc == 2 ? Status::Cancelled : Status::Error;
        else if (i > 0) ms.push_back(t1 - t0);
    }
    llama_memory_seq_rm(mem, SEQ_SCRATCH, -1, -1);
    return result;
}

void Llm::build_vocab() {
    n_vocab_ = llama_vocab_n_tokens(vocab_);
    pieces_.assign(n_vocab_, std::string());
    is_end_.assign(n_vocab_, 0);
    cls_.assign(n_vocab_, 0);
    emoji_starts_.clear();
    start_plain_.assign(n_vocab_, 0);
    start_space_.assign(n_vocab_, 0);
    char buf[256];
    for (int i = 0; i < n_vocab_; i++) {
        bool eog = llama_vocab_is_eog(vocab_, i);
        bool control = llama_vocab_is_control(vocab_, i);
        if (eog) is_end_[i] = 1;
        if (eog || control) continue;
        int n = llama_token_to_piece(vocab_, i, buf, sizeof(buf), 0, false);
        if (n < 0) {
            std::vector<char> big((size_t)-n + 1);
            n = llama_token_to_piece(vocab_, i, big.data(), (int32_t)big.size(), 0, false);
            if (n > 0) pieces_[i].assign(big.data(), (size_t)n);
        } else if (n > 0) {
            pieces_[i].assign(buf, (size_t)n);
        }
        const std::string &p = pieces_[i];
        if (p.empty()) continue;
        cls_[i] = p[0] == ',' ? 1 : p[0] == '.' ? 2 : p[0] == ' ' ? 4 : 0;
        // U+1F000 to U+1FFFF in UTF-8 (byte-level vocabularies spell an emoji in two or three tokens: the first of them tells)
        if (p.size() >= 3 && p[0] == ' ' && (unsigned char)p[1] == 0xF0 && (unsigned char)p[2] == 0x9F) { cls_[i] = 12; emoji_starts_.push_back(i); }
        size_t at = 0;
        uint32_t cp;
        if (next_cp(p, at, cp)) {
            if (is_word_cp(cp)) start_plain_[i] = 1;
            else is_end_[i] = 1;
            if (cp == ' ' && at < p.size()) {
                uint32_t c2;
                size_t at2 = at;
                if (next_cp(p, at2, c2) && is_word_cp(c2)) start_space_[i] = 1;
            }
        }
        // Incomplete multi-byte start (byte-level BPE): neither an ender nor a clean word start.
    }
    end_maskf_.assign((size_t)n_vocab_, 0.0f);
    space_maskf_.assign((size_t)n_vocab_, 0.0f);
    idx_comma_.clear(); idx_period_.clear(); idx_emoji_.clear();
    xbuf_.assign((size_t)n_vocab_, 0.0f);
    for (int i = 0; i < n_vocab_; i++) {
        end_maskf_[(size_t)i] = is_end_[(size_t)i] ? 1.0f : 0.0f;
        const uint8_t k = cls_[(size_t)i];
        if (k >= 4) space_maskf_[(size_t)i] = 1.0f;
        if (k == 1) idx_comma_.push_back(i);
        else if (k == 2) idx_period_.push_back(i);
        else if (k == 12) idx_emoji_.push_back(i);
    }
}

bool Llm::build_prefix() {
    llama_memory_clear(llama_get_memory(ctx_), true);
    snaps_.clear();
    memo_.clear();   // the priming prefix may have changed: scores of the old one must not be reused
    cache_.clear();
    root_valid_ = false;
    prefix_.clear();
    Token bos = llama_vocab_bos(vocab_);
    if (bos != LLAMA_TOKEN_NULL && llama_vocab_get_add_bos(vocab_)) prefix_.push_back(bos);
    if (!cfg_.priming.empty()) {
        std::vector<Token> p = tokenize(cfg_.priming);
        prefix_.insert(prefix_.end(), p.begin(), p.end());
    }
    if (prefix_.empty()) {  // a context needs at least one token to have logits
        std::vector<Token> p = tokenize("\n");
        prefix_ = p;
    }
    if (decode_chunks(prefix_, 0, SEQ_MAIN, &root_) != Status::Ok) { reset_cache(); return false; }
    cache_ = prefix_;
    root_valid_ = true;
    Snapshot s;
    s.seq = SEQ_PINNED;
    s.tokens = prefix_;
    s.root = root_;
    s.pinned = true;
    s.stamp = ++stamp_;
    if (cfg_.snapshots) {
        llama_memory_seq_cp(llama_get_memory(ctx_), SEQ_MAIN, SEQ_PINNED, -1, -1);
        snaps_.push_back(std::move(s));
    }
    return true;
}

bool Llm::set_priming(const std::string &priming) {
    has_anchor_ = false;
    if (!ctx_) return false;
    cfg_.priming = priming;
    return build_prefix();
}

void Llm::reset_cache() {
    if (!ctx_) return;
    llama_memory_clear(llama_get_memory(ctx_), true);
    snaps_.clear();
    memo_.clear();
    cache_.clear();
    root_.clear();
    root_valid_ = false;
    std::fill(seq_used_.begin(), seq_used_.end(), 0);
    free_seqs_.clear();
    for (int s = SEQ_BRANCH_FIRST + cfg_.max_group - 1; s >= SEQ_BRANCH_FIRST; s--) free_seqs_.push_back(s);
}

int Llm::snapshot_count() const { return (int)snaps_.size(); }

// ---------------------------------------------------------------------------------------------
// tokenisation

std::vector<Token> Llm::tokenize(const std::string &s) const {
    if (!vocab_ || s.empty()) return {};
    int n = llama_tokenize(vocab_, s.data(), (int32_t)s.size(), nullptr, 0, false, false);
    if (n < 0) n = -n;
    std::vector<Token> out((size_t)n);
    int m = llama_tokenize(vocab_, s.data(), (int32_t)s.size(), out.data(), n, false, false);
    if (m < 0) return {};
    out.resize((size_t)m);
    return out;
}

bool Llm::continuation_tokens(const std::string &word, std::vector<Token> &out) const {
    out.clear();
    if (word.empty() || !is_valid_utf8(word)) return false;
    size_t at = 0;
    uint32_t cp;
    next_cp(word, at, cp);
    std::string s = (is_word_cp(cp) ? lead_ : std::string()) + word;
    out = tokenize(s);
    if (out.empty() || (int)out.size() > MAX_WORD_TOKENS) { out.clear(); return false; }
    return true;
}

std::vector<Token> Llm::word_tokens(const std::string &word) const {
    std::vector<Token> t;
    continuation_tokens(word, t);
    return t;
}

// ---------------------------------------------------------------------------------------------
// decoding and state

Status Llm::decode_chunks(const std::vector<Token> &toks, size_t from, int seq, std::vector<float> *root_out) {
    Batch b;
    size_t n = toks.size();
    for (size_t at = from; at < n;) {
        if (cancelled()) return Status::Cancelled;
        size_t chunk = cfg_.eval_chunk > 0 ? (size_t)std::min(cfg_.eval_chunk, n_batch_) : (size_t)n_batch_;
        size_t end = std::min(n, at + chunk);
        b.clear();
        for (size_t i = at; i < end; i++) b.add(toks[i], (int)i, seq, i + 1 == n);
        int rc = decode_call(b.view());
        if (rc == 2) return Status::Cancelled;
        if (rc != 0) return Status::Error;
        at = end;
    }
    if (root_out && n > from) {
        const float *l = llama_get_logits_ith(ctx_, -1);
        if (!l) return Status::Error;
        float lse, end_lp;
        row_stats(l, lse, end_lp);
        root_out->resize((size_t)n_vocab_);
        for (int i = 0; i < n_vocab_; i++) (*root_out)[i] = l[i] - lse;
    }
    return Status::Ok;
}

// The whole-vocabulary statistics of one logits row: the log-normalizer, the log-probability that the word ends here (the mass of the tokens that
// begin a new word) and the four word-end odds. Called for every output row of every request, so it is the one loop that touches the whole
// vocabulary: written with 4-lane vectors (GCC/Clang vector extensions: NEON on a phone, SSE on x86), a float exponential from a polynomial and
// partial sums in float over blocks of 128 tokens, blocks added in double. It matches row_stats_reference (the scalar double-precision loop it
// replaced) to about 1e-6 relative; a tail below e^-24 of the best token is dropped in both.
namespace {
typedef float v4f __attribute__((vector_size(16), aligned(4)));
typedef int32_t v4i __attribute__((vector_size(16), aligned(4)));

inline v4f splat(float f) { return v4f{f, f, f, f}; }
inline v4f vload(const float *p) { v4f v; std::memcpy(&v, p, sizeof v); return v; }
inline void vstore(float *p, v4f v) { std::memcpy(p, &v, sizeof v); }
inline v4f vsel(v4i mask, v4f a, v4f b) { return (v4f)(((v4i)a & mask) | ((v4i)b & ~mask)); }   // lanes where mask is set from a, else from b
inline float hsum(v4f v) { return (v[0] + v[1]) + (v[2] + v[3]); }

// exp(x) for x in [-87, 0] (anything lower is clamped): x = n ln 2 + r with |r| <= ln 2 / 2, a degree-6 polynomial for e^r, scaled by 2^n through the exponent bits.
// The reduction is done in float: relative error about 2e-6 at x = -24, below 3e-7 for x above -3, where nearly all of the probability mass is.
inline v4f vexp_neg(v4f x) {
    x = vsel((v4i)(x < splat(-87.0f)), splat(-87.0f), x);
    const v4f t = x * splat(1.44269504089f);
    const v4f magic = splat(12582912.0f);   // 1.5 * 2^23: adding and subtracting rounds to the nearest integer
    const v4f n = (t + magic) - magic;
    const v4f r = (t - n) * splat(0.693147180560f);
    v4f p = splat(1.0f / 720.0f);
    p = p * r + splat(1.0f / 120.0f);
    p = p * r + splat(1.0f / 24.0f);
    p = p * r + splat(1.0f / 6.0f);
    p = p * r + splat(0.5f);
    p = p * r + splat(1.0f);
    p = p * r + splat(1.0f);
    const v4i bits = (__builtin_convertvector(n, v4i) + 127) << 23;
    return p * (v4f)bits;
}

inline float exp_neg(float x) {   // the same for one value (the tail of a row)
    v4f v = vexp_neg(splat(x));
    return v[0];
}
}  // namespace

void Llm::row_stats(const float *l, float &lse, float &end_lp, float *odds) const {
    const int n = n_vocab_;
    const int n4 = n & ~3;
    v4f mv = splat(-INFINITY);
    for (int i = 0; i < n4; i += 4) { const v4f v = vload(l + i); mv = vsel((v4i)(v > mv), v, mv); }
    float mx = -INFINITY;
    for (int k = 0; k < 4; k++) mx = mv[k] > mx ? mv[k] : mx;
    for (int i = n4; i < n; i++) mx = l[i] > mx ? l[i] : mx;
    const float floor = mx - 24.0f;  // exp(-24) = 4e-11: dropping the tail is exact to ~1e-6 nats
    if (xbuf_.size() != (size_t)n) xbuf_.assign((size_t)n, 0.0f);
    float *x = xbuf_.data();
    const float *em = end_maskf_.data();
    const float *sm = space_maskf_.data();
    const v4f vmx = splat(mx), vfloor = splat(floor), zero = splat(0.0f);
    double z = 0, e = 0, os = 0;
    constexpr int BLOCK = 128;   // partial sums in float over a block, blocks added in double
    for (int b = 0; b < n4; b += BLOCK) {
        const int hi = std::min(n4, b + BLOCK);
        v4f zv = zero, ev = zero, sv = zero;
        for (int j = b; j < hi; j += 4) {
            const v4f v = vload(l + j);
            const v4f xv = vsel((v4i)(v > vfloor), vexp_neg(v - vmx), zero);
            vstore(x + j, xv);
            zv += xv;
            ev += xv * vload(em + j);
            sv += xv * vload(sm + j);
        }
        z += hsum(zv); e += hsum(ev); os += hsum(sv);
    }
    for (int j = n4; j < n; j++) {
        const float xv = l[j] > floor ? exp_neg(l[j] - mx) : 0.0f;
        x[j] = xv;
        z += xv; e += xv * em[j]; os += xv * sm[j];
    }
    double oc = 0, op = 0, oe = 0;
    for (int t : idx_comma_) oc += x[t];
    for (int t : idx_period_) op += x[t];
    for (int t : idx_emoji_) oe += x[t];
    lse = mx + (float)std::log(z);
    end_lp = e > 0 ? (float)std::log(e / z) : -INFINITY;
    if (odds) { odds[0] = (float)(oc / z); odds[1] = (float)(op / z); odds[2] = (float)(os / z); odds[3] = (float)(oe / z); }
}

// The scalar double-precision loop that row_stats replaced (test hook: the host tool compares the two on real logits).
void Llm::row_stats_reference(const float *l, float &lse, float &end_lp, float *odds) const {
    float mx = -INFINITY;
    for (int i = 0; i < n_vocab_; i++) mx = l[i] > mx ? l[i] : mx;
    const float floor = mx - 24.0f;  // exp(-24) = 4e-11: dropping the tail is exact to ~1e-6 nats
    double z = 0, e = 0;
    const uint8_t *ends = is_end_.data();
    double oc = 0, op = 0, os = 0, oe = 0;
    const uint8_t *cls = cls_.data();
    for (int i = 0; i < n_vocab_; i++) {
        float v = l[i];
        if (v > floor) {
            double x = std::exp((double)(v - mx));
            z += x;
            e += x * ends[i];
            const uint8_t k = cls[i];
            if (k) { if (k == 1) oc += x; else if (k == 2) op += x; else { os += x; if (k == 12) oe += x; } }
        }
    }
    lse = mx + (float)std::log(z);
    end_lp = e > 0 ? (float)std::log(e / z) : -INFINITY;
    if (odds) { odds[0] = (float)(oc / z); odds[1] = (float)(op / z); odds[2] = (float)(os / z); odds[3] = (float)(oe / z); }
}

void Llm::free_snapshot(Snapshot &s) {
    if (s.seq >= 0) llama_memory_seq_rm(llama_get_memory(ctx_), s.seq, -1, -1);
    s.seq = -1;
}

void Llm::drop_snapshots_not_matching(const std::vector<Token> &want) {
    for (size_t i = 0; i < snaps_.size();) {
        Snapshot &s = snaps_[i];
        bool drop = false;
        if (!s.pinned) {
            size_t m = std::min(s.tokens.size(), want.size());
            drop = !std::equal(s.tokens.begin(), s.tokens.begin() + m, want.begin()) || s.tokens.size() > want.size() + 24;
        }
        if (drop) { free_snapshot(s); snaps_.erase(snaps_.begin() + i); }
        else i++;
    }
}

void Llm::take_snapshot() {
    if (!cfg_.snapshots) return;
    for (Snapshot &s : snaps_)
        if (s.tokens == cache_) { s.stamp = ++stamp_; return; }
    int unpinned = 0, oldest = -1;
    bool used[SNAP_RING + 1] = {false};
    for (size_t i = 0; i < snaps_.size(); i++) {
        if (snaps_[i].pinned) continue;
        unpinned++;
        used[snaps_[i].seq - SEQ_SNAP_FIRST] = true;
        if (oldest < 0 || snaps_[i].stamp < snaps_[(size_t)oldest].stamp) oldest = (int)i;
    }
    int seq = -1;
    if (unpinned >= SNAP_RING) {
        seq = snaps_[(size_t)oldest].seq;
        free_snapshot(snaps_[(size_t)oldest]);
        snaps_.erase(snaps_.begin() + oldest);
    } else {
        for (int k = 0; k < SNAP_RING; k++) if (!used[k]) { seq = SEQ_SNAP_FIRST + k; break; }
    }
    if (seq < 0) return;
    llama_memory_seq_cp(llama_get_memory(ctx_), SEQ_MAIN, seq, -1, -1);
    Snapshot s;
    s.seq = seq;
    s.tokens = cache_;
    s.root = root_;
    s.stamp = ++stamp_;
    snaps_.push_back(std::move(s));
}

Status Llm::sync_tokens(const std::vector<Token> &want, ContextStats *st) {
    llama_memory_t mem = llama_get_memory(ctx_);
    if (want.empty()) return Status::Error;
    if ((cfg_.snapshots && snaps_.empty()) || !root_valid_) {
        // a cancel while the priming prefix is evaluated again is a cancellation, not an error (the app counts errors towards blocking the model)
        if (!build_prefix()) return cancelled() ? Status::Cancelled : Status::Error;
    }
    // The best starting point: the live state if it is a prefix of `want`, else the longest matching snapshot.
    long best = -1;
    int best_snap = -1;
    bool live = false;
    if (root_valid_ && starts_with(want, cache_)) { best = (long)cache_.size(); live = true; }
    for (size_t i = 0; i < snaps_.size(); i++) {
        const Snapshot &s = snaps_[i];
        if ((long)s.tokens.size() > best && starts_with(want, s.tokens)) {
            best = (long)s.tokens.size();
            best_snap = (int)i;
            live = false;
        }
    }
    bool restored = false;
    if (best < 0) {
        // seq_rm + decode from position 0 does NOT reset a recurrent state in this fork: clear the memory instead.
        reset_cache();
        best = 0;
    } else if (!live) {
        const Snapshot &s = snaps_[(size_t)best_snap];
        llama_memory_seq_rm(mem, SEQ_MAIN, -1, -1);
        llama_memory_seq_cp(mem, s.seq, SEQ_MAIN, -1, -1);
        cache_ = s.tokens;
        root_ = s.root;
        root_valid_ = true;
        restored = true;
    }
    if (st) {
        st->n_reused = (int)best;
        st->n_evaluated = (int)(want.size() - (size_t)best);
        st->restored = restored;
        st->fresh = best <= (long)prefix_.size();
        st->n_tokens = (int)want.size();
    }
    if ((size_t)best < want.size()) {
        root_valid_ = false;
        Status s = decode_chunks(want, (size_t)best, SEQ_MAIN, &root_);
        if (s != Status::Ok) {
            reset_cache();   // the sequence may be half-written: start clean next time
            return s;
        }
        cache_ = want;
        root_valid_ = true;
    }
    drop_snapshots_not_matching(want);
    take_snapshot();
    return Status::Ok;
}

namespace {
constexpr size_t ANCHOR_LEN = 32;

uint64_t fnv(const std::string &s, size_t at, size_t n) {
    uint64_t h = 1469598103934665603ull;
    for (size_t i = at; i < at + n; i++) { h ^= (unsigned char)s[i]; h *= 1099511628211ull; }
    return h;
}

// Start of a window that keeps about `keep` chars at the end: after the next space or newline, at a character boundary.
size_t jump_start(const std::string &s, size_t keep) {
    size_t at = s.size() > keep ? s.size() - keep : 0;
    while (at < s.size() && ((unsigned char)s[at] & 0xC0) == 0x80) at++;
    size_t stop = std::min(s.size(), at + 120);
    for (size_t i = at; i < stop; i++)
        if (s[i] == ' ' || s[i] == '\n') {
            size_t j = i;
            while (j < s.size() && (s[j] == ' ' || s[j] == '\n')) j++;
            return j < s.size() ? j : at;
        }
    return at;
}
}  // namespace

// The text window: what makes the evaluated token prefix stay the same from word to word. A window that always ended
// at the newest word and began a fixed number of chars before it would start somewhere else every time, share no
// tokens with the cached state and be evaluated again from scratch.
std::string Llm::apply_window(std::string body, ContextStats *st) {
    const size_t W = (size_t)std::max(0, cfg_.window_chars);
    if (W == 0) return body;
    const size_t keep = (size_t)std::max(1, std::min(cfg_.window_keep, cfg_.window_chars / 2 + 1));
    size_t start = std::string::npos;
    if (has_anchor_ && body.size() >= ANCHOR_LEN) {
        // the leftmost place where the previous window started (further back than the limit: the window moves on below)
        for (size_t i = 0; i + ANCHOR_LEN <= body.size(); i++)
            if (fnv(body, i, ANCHOR_LEN) == anchor_) { start = i; break; }
    }
    if (start == std::string::npos) {
        if (has_anchor_) st->window_reset = true;
        start = body.size() <= W ? 0 : jump_start(body, keep);
        if (start > 0) st->window_jump = true;
    } else if (body.size() - start > W) {
        start = jump_start(body, keep);
        st->window_jump = true;
    }
    if (body.size() - start >= ANCHOR_LEN) { anchor_ = fnv(body, start, ANCHOR_LEN); has_anchor_ = true; }
    else has_anchor_ = false;
    return start == 0 ? body : body.substr(start);
}

Status Llm::set_context(const std::string &text, ContextStats *stats) {
    if (!ctx_) return Status::Error;
    double t0 = now_ms();
    ContextStats local;
    ContextStats *st = stats ? stats : &local;
    *st = ContextStats();
    Split sp = split_text(text);
    lead_ = sp.lead;
    partial_ = sp.partial;
    std::string body = apply_window(sp.body, st);
    if (body.size() > (size_t)MAX_BODY_BYTES) {
        size_t cut = body.size() - MAX_BODY_BYTES;
        while (cut < body.size() && ((unsigned char)body[cut] & 0xC0) == 0x80) cut++;
        size_t ws = body.find_first_of(" \n", cut);
        if (ws != std::string::npos && ws + 1 < body.size()) cut = ws + 1;
        body.erase(0, cut);
    }
    double t1 = now_ms();
    std::vector<Token> B = tokenize(body);
    st->ms_tokenize = now_ms() - t1;
    const long max_body = std::max<long>(8, cfg_.max_ctx_tokens - (long)prefix_.size());
    const long hop = std::max<long>(8, max_body / 4);
    const long nb = (long)B.size();
    // Keep the window start where it was (so cached state stays valid) unless the text outgrows the budget.
    long o = -1;
    if (root_valid_ && starts_with(cache_, prefix_) && cache_.size() > prefix_.size()) {
        std::vector<Token> cur(cache_.begin() + (long)prefix_.size(), cache_.end());
        long best_l = 0;
        for (long i = 0; i < nb; i++) {
            if (B[(size_t)i] != cur[0]) continue;
            long l = 0;
            while (i + l < nb && l < (long)cur.size() && B[(size_t)(i + l)] == cur[(size_t)l]) l++;
            if (l > best_l) { best_l = l; o = i; }
        }
        if (best_l < std::min<long>((long)cur.size(), 4)) o = -1;
    }
    auto jump = [&]() { return nb <= max_body ? 0L : nb - (max_body - hop); };
    if (o < 0) o = jump();
    else if (o > 0 && nb - o < max_body / 2) o = jump();
    if (nb - o > max_body) o = jump();
    std::vector<Token> want = prefix_;
    want.insert(want.end(), B.begin() + o, B.end());
    Status s = sync_tokens(want, st);
    st->ms = now_ms() - t0;
    if (s == Status::Ok) {
        st->n_prefix = (int)prefix_.size();
        int words = 0;
        for (size_t i = prefix_.size(); i < want.size(); i++) {
            const Token t = want[i];
            if (t >= 0 && t < n_vocab_ && (start_space_[(size_t)t] || (start_plain_[(size_t)t] && (i == prefix_.size() || is_end_[(size_t)want[i - 1]])))) words++;
        }
        st->n_words = words;
    }
    return s;
}

Status Llm::top_tokens(int k, bool word_starts_only, std::vector<TokenLp> &out) const {
    out.clear();
    if (!ctx_ || !root_valid_ || root_.size() != (size_t)n_vocab_ || k <= 0) return Status::Error;
    const bool want_space = lead_ == " ";
    std::vector<int> idx;
    idx.reserve((size_t)n_vocab_ / 8);
    for (int i = 0; i < n_vocab_; i++) {
        if (word_starts_only && !(want_space ? start_space_[(size_t)i] != 0 : start_plain_[(size_t)i] != 0)) continue;
        idx.push_back(i);
    }
    const size_t n = std::min<size_t>((size_t)k, idx.size());
    std::partial_sort(idx.begin(), idx.begin() + (long)n, idx.end(), [&](int a, int b) { return root_[(size_t)a] > root_[(size_t)b]; });
    for (size_t i = 0; i < n; i++) out.push_back({idx[i], root_[(size_t)idx[i]]});
    return Status::Ok;
}

double Llm::emoji_start() const {
    if (!ctx_ || !root_valid_ || root_.size() != (size_t)n_vocab_ || lead_ != " ") return -1;
    double p = 0;
    for (Token t : emoji_starts_) p += std::exp((double)root_[(size_t)t]);
    return p;
}

std::vector<Token> Llm::first_tokens(const std::vector<std::string> &words, const std::string &lead) const {
    std::vector<Token> out(words.size(), -1);
    for (size_t i = 0; i < words.size(); i++) {
        const std::string &w = words[i];
        if (w.empty() || !is_valid_utf8(w)) continue;
        size_t at = 0;
        uint32_t cp;
        next_cp(w, at, cp);
        std::vector<Token> t = tokenize((is_word_cp(cp) ? lead : std::string()) + w);
        if (!t.empty()) out[i] = t[0];
    }
    return out;
}

Status Llm::consistency_check(const std::string &text, double &max_diff, int chunk) {
    has_anchor_ = false;
    if (!ctx_) return Status::Error;
    const int saved = cfg_.eval_chunk;
    std::vector<float> a, b;
    Status s = Status::Ok;
    for (int pass = 0; pass < 2 && s == Status::Ok; pass++) {
        cfg_.eval_chunk = pass == 0 ? 0 : std::max(1, chunk);
        reset_cache();
        s = set_context(text, nullptr);
        if (s == Status::Ok) (pass == 0 ? a : b) = root_;
    }
    cfg_.eval_chunk = saved;
    reset_cache();
    if (s != Status::Ok) return s;
    max_diff = 0;
    for (size_t i = 0; i < a.size(); i++)
        if (std::max(a[i], b[i]) > std::log(1e-3f)) max_diff = std::max(max_diff, (double)std::fabs(a[i] - b[i]));
    return Status::Ok;
}

Status Llm::debug_set_tokens(const std::vector<Token> &tokens, const std::string &lead, ContextStats *stats) {
    if (!ctx_) return Status::Error;
    double t0 = now_ms();
    ContextStats local;
    ContextStats *st = stats ? stats : &local;
    *st = ContextStats();
    lead_ = lead;
    partial_.clear();
    Status s = sync_tokens(tokens, st);
    st->ms = now_ms() - t0;
    return s;
}

// ---------------------------------------------------------------------------------------------
// branches: a copy of the context state per live trie node

int Llm::alloc_seq() {
    if (free_seqs_.empty()) return -1;
    int s = free_seqs_.back();
    free_seqs_.pop_back();
    seq_used_[(size_t)s] = 1;
    return s;
}

void Llm::free_seq(int seq) {
    if (seq < SEQ_BRANCH_FIRST || !seq_used_[(size_t)seq]) return;
    llama_memory_seq_rm(llama_get_memory(ctx_), seq, -1, -1);
    seq_used_[(size_t)seq] = 0;
    free_seqs_.push_back(seq);
}

void Llm::release_node(Tree &t, int node) {
    Node &n = t.n[(size_t)node];
    if (n.seq >= SEQ_BRANCH_FIRST) free_seq(n.seq);
    if (node != 0) n.seq = -1;
}

void Llm::release_all(Tree &t) {
    for (size_t i = 1; i < t.n.size(); i++) release_node(t, (int)i);
}

int Llm::node_budget() const {
    long extra = 0;
    for (const Snapshot &s : snaps_) extra += (long)s.tokens.size() - (long)lcp(s.tokens, cache_);
    return (int)(cfg_.n_ctx - (long)cache_.size() - std::max(0L, extra) - 8);
}

// Decode the token of every node in `idx` (all at the same depth, parents already evaluated) in one batch,
// each in its own sequence. `on_row(node, logits)` runs right after the decode and returns whether the
// node's sequence must be kept (it will get children).
Status Llm::eval_nodes(Tree &t, const std::vector<int> &idx, const std::function<bool(int, const float *)> &on_row,
                       ScoreStats *st) {
    if (idx.empty()) return Status::Ok;
    llama_memory_t mem = llama_get_memory(ctx_);
    double t0 = now_ms();
    std::unordered_map<int, int> remaining;
    for (int i : idx) remaining[t.n[(size_t)i].parent]++;
    for (int i : idx) {
        Node &n = t.n[(size_t)i];
        int p = n.parent;
        if (p == 0) {
            int s = alloc_seq();
            if (s < 0) return Status::Error;
            llama_memory_seq_cp(mem, SEQ_MAIN, s, -1, -1);
            n.seq = s;
        } else {
            Node &par = t.n[(size_t)p];
            if (par.seq < 0) return Status::Error;
            if (--remaining[p] == 0) {   // the last child continues in the parent's own sequence
                n.seq = par.seq;
                par.seq = -1;
            } else {
                int s = alloc_seq();
                if (s < 0) return Status::Error;
                llama_memory_seq_cp(mem, par.seq, s, -1, -1);
                n.seq = s;
            }
        }
    }
    Batch b;
    int depth = t.n[(size_t)idx[0]].depth;
    for (int i : idx) b.add(t.n[(size_t)i].tok, (int)cache_.size() + depth - 1, t.n[(size_t)i].seq, true);
    double t1 = now_ms();
    int rc = decode_call(b.view());
    double t2 = now_ms();
    if (st) { st->ms_copy += t1 - t0; st->ms_decode += t2 - t1; st->decodes++; st->nodes += (int)idx.size(); st->rows += (int)idx.size(); }
    if (rc == 2) return Status::Cancelled;
    if (rc != 0) return Status::Error;
    for (size_t k = 0; k < idx.size(); k++) {
        const float *row = llama_get_logits_ith(ctx_, (int32_t)k);
        if (!row) return Status::Error;
        if (!on_row(idx[k], row)) release_node(t, idx[k]);
    }
    if (st) st->ms_post += now_ms() - t2;
    return Status::Ok;
}

Status Llm::score_group(const std::vector<const std::vector<Token> *> &cands, std::vector<WordScore> &res,
                        ScoreStats *st) {
    Tree t;
    std::map<std::pair<int, Token>, int> child_of;
    std::vector<int> term(cands.size());
    std::vector<std::vector<int>> kids(1);
    int maxd = 0;
    for (size_t c = 0; c < cands.size(); c++) {
        int cur = 0;
        for (size_t j = 0; j < cands[c]->size(); j++) {
            Token tok = (*cands[c])[j];
            auto key = std::make_pair(cur, tok);
            auto it = child_of.find(key);
            if (it == child_of.end()) {
                Node n;
                n.tok = tok;
                n.parent = cur;
                n.depth = (int)j + 1;
                t.n.push_back(n);
                kids.emplace_back();
                int id = (int)t.n.size() - 1;
                kids[(size_t)cur].push_back(id);
                it = child_of.emplace(key, id).first;
                maxd = std::max(maxd, n.depth);
            }
            cur = it->second;
        }
        term[c] = cur;
    }
    for (size_t i = 1; i < t.n.size(); i++) if (t.n[i].depth == 1) t.n[i].cum = root_[(size_t)t.n[i].tok];
    bool sequential = cfg_.strategy == Strategy::Sequential ||
                      (cfg_.strategy == Strategy::Auto && (int)t.n.size() - 1 <= cfg_.auto_nodes);
    if (sequential) {
        Status s = walk_sequential(t, kids, st);
        if (s != Status::Ok) { release_all(t); return s; }
    } else {
        std::vector<std::vector<int>> levels((size_t)maxd + 1);
        for (size_t i = 1; i < t.n.size(); i++) levels[(size_t)t.n[i].depth].push_back((int)i);
        for (int d = 1; d <= maxd; d++) {
            if (cancelled()) { release_all(t); return Status::Cancelled; }
            Status s = eval_nodes(t, levels[(size_t)d], [&](int node, const float *row) {
                float lse, end_lp;
                row_stats(row, lse, end_lp, t.n[(size_t)node].odds);
                Node &n = t.n[(size_t)node];
                n.end_lp = end_lp;
                for (int k : kids[(size_t)node]) t.n[(size_t)k].cum = n.cum + (double)(row[t.n[(size_t)k].tok] - lse);
                return !kids[(size_t)node].empty();
            }, st);
            if (s != Status::Ok) { release_all(t); return s; }
        }

    }
    release_all(t);
    for (size_t c = 0; c < cands.size(); c++) {
        const Node &n = t.n[(size_t)term[c]];
        WordScore w;
        w.n_tokens = (int)cands[c]->size();
        int first = 0;
        {   // the depth-1 node of this candidate
            auto it = child_of.find(std::make_pair(0, (*cands[c])[0]));
            first = it->second;
        }
        w.first_lp = (float)t.n[(size_t)first].cum;
        w.lp = std::isfinite(n.end_lp) ? (float)(n.cum + n.end_lp) : -INFINITY;
        w.end_c = n.odds[0]; w.end_p = n.odds[1]; w.end_s = n.odds[2]; w.end_e = n.odds[3];
        res[c] = w;
    }
    return Status::Ok;
}

// Depth-first walk of the trie in one sequence (SEQ_SCRATCH), one token per decode. A node with several children saves the
// state first (a sequence copy) and restores it before each further child; the last child continues in place.
Status Llm::walk_sequential(Tree &t, const std::vector<std::vector<int>> &kids, ScoreStats *st) {
    llama_memory_t mem = llama_get_memory(ctx_);
    std::vector<int> held;   // branch sequences in use, freed at the end
    Status result = Status::Ok;
    auto copy = [&](int from, int to) {
        double t0 = now_ms();
        llama_memory_seq_rm(mem, to, -1, -1);
        llama_memory_seq_cp(mem, from, to, -1, -1);
        if (st) st->ms_copy += now_ms() - t0;
    };
    Batch b;
    // precondition: SEQ_SCRATCH holds the state before `node`; afterwards it holds the state after the node's subtree
    std::function<Status(int)> visit = [&](int node) -> Status {
        if (cancelled()) return Status::Cancelled;
        Node &n = t.n[(size_t)node];
        b.clear();
        b.add(n.tok, (int)cache_.size() + n.depth - 1, SEQ_SCRATCH, true);
        double t1 = now_ms();
        int rc = decode_call(b.view());
        double t2 = now_ms();
        if (st) { st->ms_decode += t2 - t1; st->decodes++; st->nodes++; st->rows++; }
        if (rc == 2) return Status::Cancelled;
        if (rc != 0) return Status::Error;
        const float *row = llama_get_logits_ith(ctx_, 0);
        if (!row) return Status::Error;
        float lse, end_lp;
        row_stats(row, lse, end_lp, n.odds);
        n.end_lp = end_lp;
        const std::vector<int> &ch = kids[(size_t)node];
        for (int k : ch) t.n[(size_t)k].cum = n.cum + (double)(row[t.n[(size_t)k].tok] - lse);
        if (st) st->ms_post += now_ms() - t2;
        int saved = -1;
        if (ch.size() > 1) {
            saved = alloc_seq();
            if (saved < 0) return Status::Error;
            held.push_back(saved);
            copy(SEQ_SCRATCH, saved);
        }
        for (size_t i = 0; i < ch.size(); i++) {
            if (i > 0) copy(saved, SEQ_SCRATCH);
            Status s = visit(ch[i]);
            if (s != Status::Ok) return s;
        }
        if (saved >= 0) { free_seq(saved); held.erase(std::find(held.begin(), held.end(), saved)); }
        return Status::Ok;
    };
    for (size_t i = 0; i < kids[0].size() && result == Status::Ok; i++) {
        copy(SEQ_MAIN, SEQ_SCRATCH);
        result = visit(kids[0][i]);
    }
    llama_memory_seq_rm(mem, SEQ_SCRATCH, -1, -1);
    for (int s : held) free_seq(s);
    return result;
}

Status Llm::time_state_ops(int reps, double &save_ms, double &restore_ms) {
    if (!ctx_ || !root_valid_ || reps < 1) return Status::Error;
    llama_memory_t mem = llama_get_memory(ctx_);
    double a = 0, r = 0;
    for (int i = 0; i < reps; i++) {
        double t0 = now_ms();
        llama_memory_seq_rm(mem, SEQ_SCRATCH, -1, -1);
        llama_memory_seq_cp(mem, SEQ_MAIN, SEQ_SCRATCH, -1, -1);
        double t1 = now_ms();
        llama_memory_seq_rm(mem, SEQ_MAIN, -1, -1);
        llama_memory_seq_cp(mem, SEQ_SCRATCH, SEQ_MAIN, -1, -1);
        double t2 = now_ms();
        a += t1 - t0; r += t2 - t1;
    }
    llama_memory_seq_rm(mem, SEQ_SCRATCH, -1, -1);
    save_ms = a / reps; restore_ms = r / reps;
    return Status::Ok;
}

Status Llm::score_words(const std::vector<std::string> &words, std::vector<WordScore> &out, ScoreStats *stats) {
    ScoreStats local;
    ScoreStats *st = stats ? stats : &local;
    *st = ScoreStats();
    double t0 = now_ms();
    out.assign(words.size(), WordScore());
    if (!ctx_ || !root_valid_) return Status::Error;
    st->candidates = (int)words.size();
    double t1 = now_ms();
    std::map<std::vector<Token>, std::vector<size_t>> uniq;
    for (size_t i = 0; i < words.size(); i++) {
        std::vector<Token> toks;
        if (!continuation_tokens(words[i], toks)) continue;
        uniq[toks].push_back(i);
    }
    st->ms_tokenize = now_ms() - t1;
    st->unique = (int)uniq.size();
    // Words already scored after exactly these context tokens come from the memo.
    MemoCtx *mc = memo_find(false);
    // Lexicographic order keeps candidates with shared token prefixes in the same group.
    std::vector<const std::vector<Token> *> keys;
    for (auto &kv : uniq) {
        if (mc) {
            auto it = mc->words.find(kv.first);
            if (it != mc->words.end()) {
                for (size_t idx : kv.second) out[idx] = it->second;
                st->memo_hits++;
                continue;
            }
        }
        keys.push_back(&kv.first);
    }
    if (keys.empty()) { cost_model(st->cost_fixed, st->cost_row); st->ms = now_ms() - t0; return Status::Ok; }
    const int budget = node_budget();
    if (budget < 8) return Status::Error;
    const bool flat = cfg_.strategy == Strategy::Flat || cfg_.strategy == Strategy::Cost;   // groups that a flat decode can hold
    size_t at = 0;
    while (at < keys.size()) {
        if (cancelled()) return Status::Cancelled;
        std::vector<const std::vector<Token> *> group;
        int nodes = 0;
        // Flat: every leaf path is a sequence padded to the longest one; the decode holds leaves * longest tokens (n_batch),
        // one output row per trie node (n_outputs_max 64) and that many KV cells (budget).
        int leaves = 0;
        size_t longest = 0;
        while (at < keys.size() && (int)group.size() < cfg_.max_group) {
            const std::vector<Token> &k = *keys[at];
            int add;
            // count nodes this candidate would add: tokens beyond the longest shared prefix with the previous one
            size_t shared = group.empty() ? 0 : lcp(*group.back(), k);
            add = (int)(k.size() - shared);
            if (flat && !group.empty()) {
                // the previous candidate stops being a leaf when this one extends it
                const bool extends = shared == group.back()->size();
                const int lv = leaves + (extends ? 0 : 1);
                const size_t lg = std::max(longest, k.size());
                const long cells = (long)lv * (long)lg;
                if (nodes + add > FLAT_MAX_OUTPUTS || cells > n_batch_ || cells > budget || lv > cfg_.max_group) break;
                leaves = lv; longest = lg;
            } else if (flat) {
                leaves = 1; longest = k.size();
            }
            if (!group.empty() && nodes + add > budget) break;
            nodes += add;
            group.push_back(keys[at]);
            at++;
        }
        std::vector<WordScore> res(group.size());
        bool as_flat = flat;
        if (cfg_.strategy == Strategy::Cost) {
            // predicted ms of the two ways: Batched = one decode per depth over the trie nodes; Flat = one decode over leaves x longest
            double a, b;
            cost_model(a, b);
            size_t depth = 0;
            for (const std::vector<Token> *g : group) depth = std::max(depth, g->size());
            as_flat = a + b * (double)(leaves * (long)longest) < a * (double)depth + b * (double)nodes;
        }
        Status s = as_flat ? score_flat(group, res, st) : score_group(group, res, st);
        if (as_flat) st->flat_groups++;
        if (s != Status::Ok) return s;
        st->groups++;
        for (size_t g = 0; g < group.size(); g++)
            for (size_t idx : uniq[*group[g]]) out[idx] = res[g];
        if (cfg_.memo_contexts > 0) {
            MemoCtx *m = mc ? mc : (mc = memo_find(true));
            if (m && (int)m->words.size() + (int)group.size() <= cfg_.memo_words)
                for (size_t g = 0; g < group.size(); g++) m->words.emplace(*group[g], res[g]);
        }
    }
    cost_model(st->cost_fixed, st->cost_row);
    st->ms = now_ms() - t0;
    return Status::Ok;
}

// The memo of the live context (cache_), compared token by token; create: make one (dropping the least recently used).
Llm::MemoCtx *Llm::memo_find(bool create) {
    if (cfg_.memo_contexts <= 0 || !root_valid_) return nullptr;
    for (MemoCtx &m : memo_)
        if (m.ctx == cache_) { m.stamp = ++memo_stamp_; return &m; }
    if (!create) return nullptr;
    if ((int)memo_.size() >= cfg_.memo_contexts) {
        size_t old = 0;
        for (size_t i = 1; i < memo_.size(); i++) if (memo_[i].stamp < memo_[old].stamp) old = i;
        memo_.erase(memo_.begin() + (long)old);
    }
    memo_.emplace_back();
    memo_.back().ctx = cache_;
    memo_.back().stamp = ++memo_stamp_;
    return &memo_.back();
}

int Llm::memo_size() const {
    int n = 0;
    for (const MemoCtx &m : memo_) n += (int)m.words.size();
    return n;
}

// Strategy::Flat: the group's candidates (sorted, unique token paths) in ONE decode. A candidate whose path is a token prefix of
// the next one rides along in that one's sequence (its rows are the same). Every other path (a leaf) gets its own copy of the
// context and all of its tokens, padded with its last token to the group's longest path, so that every sequence carries the same
// number of tokens and the hybrid memory's equal split keeps the batch in one ubatch. Each trie node is output once, by the first
// leaf that passes through it.
Status Llm::score_flat(const std::vector<const std::vector<Token> *> &cands, std::vector<WordScore> &res, ScoreStats *st) {
    llama_memory_t mem = llama_get_memory(ctx_);
    const size_t n = cands.size();
    std::vector<size_t> leaves;            // candidates that are no token prefix of the next one (rows are found by path)
    for (size_t i = 0; i < n; i++)
        if (!(i + 1 < n && starts_with(*cands[i + 1], *cands[i]))) leaves.push_back(i);
    size_t longest = 0;
    for (size_t li : leaves) longest = std::max(longest, cands[li]->size());
    double t0 = now_ms();
    std::vector<int> seqs;
    auto free_all = [&]() { for (int s : seqs) free_seq(s); };
    for (size_t k = 0; k < leaves.size(); k++) {
        int s = alloc_seq();
        if (s < 0) { free_all(); return Status::Error; }
        llama_memory_seq_cp(mem, SEQ_MAIN, s, -1, -1);
        seqs.push_back(s);
    }
    // batch: leaf by leaf; the row of a trie node (path prefix of length j+1) is output by its first leaf
    std::map<std::vector<Token>, int> row_of;   // path prefix -> batch index
    Batch b;
    const int base = (int)cache_.size();
    int outputs = 0;
    for (size_t k = 0; k < leaves.size(); k++) {
        const std::vector<Token> &p = *cands[leaves[k]];
        std::vector<Token> pre;
        for (size_t j = 0; j < longest; j++) {
            if (j < p.size()) {
                pre.push_back(p[j]);
                const bool out = row_of.find(pre) == row_of.end();
                if (out) { row_of.emplace(pre, (int)b.tok.size()); outputs++; }
                b.add(p[j], base + (int)j, seqs[k], out);
            } else {
                b.add(p.back(), base + (int)j, seqs[k], false);   // padding: after the path, never read
            }
        }
    }
    double t1 = now_ms();
    int rc = decode_call(b.view());
    double t2 = now_ms();
    if (st) { st->ms_copy += t1 - t0; st->ms_decode += t2 - t1; st->decodes++; st->nodes += outputs; st->rows += (int)b.tok.size(); }
    if (rc != 0) { free_all(); return rc == 2 ? Status::Cancelled : Status::Error; }
    // per output row: log-normaliser and P(word ends here)
    struct RowEnd { float lse, el, odds[4]; };
    std::map<int, RowEnd> stats;   // batch index -> (lse, end_lp, word-end odds)
    Status result = Status::Ok;
    for (size_t c = 0; c < n && result == Status::Ok; c++) {
        const std::vector<Token> &p = *cands[c];
        WordScore w;
        w.n_tokens = (int)p.size();
        double cum = root_[(size_t)p[0]];
        w.first_lp = (float)cum;
        std::vector<Token> pre;
        float end_lp = -INFINITY;
        float eo[4] = {-1.0f, -1.0f, -1.0f, -1.0f};
        for (size_t j = 0; j < p.size(); j++) {
            pre.push_back(p[j]);
            auto r = row_of.find(pre);
            if (r == row_of.end()) { result = Status::Error; break; }
            const float *row = llama_get_logits_ith(ctx_, (int32_t)r->second);
            if (!row) { result = Status::Error; break; }
            auto sit = stats.find(r->second);
            if (sit == stats.end()) {
                RowEnd re;
                row_stats(row, re.lse, re.el, re.odds);
                sit = stats.emplace(r->second, re).first;
            }
            if (j + 1 < p.size()) cum += (double)(row[p[j + 1]] - sit->second.lse);
            else { end_lp = sit->second.el; eo[0] = sit->second.odds[0]; eo[1] = sit->second.odds[1]; eo[2] = sit->second.odds[2]; eo[3] = sit->second.odds[3]; }
        }
        w.lp = std::isfinite(end_lp) ? (float)(cum + end_lp) : -INFINITY;
        w.end_c = eo[0]; w.end_p = eo[1]; w.end_s = eo[2]; w.end_e = eo[3];
        res[c] = w;
    }
    free_all();
    if (st) st->ms_post += now_ms() - t2;
    return result;
}

Status Llm::probe_rows(int n, bool one_seq, int reps, double &ms) {
    ms = 0;
    if (!ctx_ || !root_valid_ || n < 1 || n > n_batch_ || reps < 1) return Status::Error;
    if (!one_seq && n > cfg_.max_group) return Status::Error;
    llama_memory_t mem = llama_get_memory(ctx_);
    std::vector<Token> tok = tokenize(" the");
    if (tok.empty()) return Status::Error;
    std::vector<double> t;
    for (int r = 0; r <= reps; r++) {
        std::vector<int> seqs;
        for (int k = 0; k < (one_seq ? 1 : n); k++) {
            int s = alloc_seq();
            if (s < 0) break;
            llama_memory_seq_cp(mem, SEQ_MAIN, s, -1, -1);
            seqs.push_back(s);
        }
        if ((int)seqs.size() != (one_seq ? 1 : n)) { for (int s : seqs) free_seq(s); return Status::Error; }
        Batch b;
        for (int i = 0; i < n; i++)
            b.add(tok[0], (int)cache_.size() + (one_seq ? i : 0), one_seq ? seqs[0] : seqs[(size_t)i], true);
        double t0 = now_ms();
        int rc = decode_call(b.view());
        double t1 = now_ms();
        for (int s : seqs) free_seq(s);
        if (rc != 0) return rc == 2 ? Status::Cancelled : Status::Error;
        if (r > 0) t.push_back(t1 - t0);   // the first is a warm-up
    }
    std::sort(t.begin(), t.end());
    ms = t[t.size() / 2];
    return Status::Ok;
}

// ---------------------------------------------------------------------------------------------
// next_words: level-synchronous beam search over tokens

Status Llm::next_words(int k, const std::string &prefix, std::vector<NextWord> &out, const NextOptions &opt,
                       ScoreStats *stats) {
    ScoreStats local;
    ScoreStats *st = stats ? stats : &local;
    *st = ScoreStats();
    out.clear();
    if (!ctx_ || !root_valid_ || k <= 0) return Status::Error;
    double t0 = now_ms();
    std::string plow = prefix;
    for (char &c : plow) c = lower_ascii(c);
    auto compat = [&](const std::string &text) {
        size_t n = std::min(text.size(), plow.size());
        for (size_t i = 0; i < n; i++) if (lower_ascii(text[i]) != plow[i]) return false;
        return true;
    };
    const double bonus = 1.5;
    auto priority = [&](double cum, const std::string &text) { return cum + bonus * (double)std::min(text.size(), plow.size()); };

    struct Child { double prio; int parent; Token tok; double cum; std::string text; };
    std::vector<Child> level;
    const bool spaced = lead_ == " ";
    for (int tok = 0; tok < n_vocab_; tok++) {
        if (spaced ? !start_space_[(size_t)tok] : !start_plain_[(size_t)tok]) continue;
        std::string text = pieces_[(size_t)tok].substr(spaced ? 1 : 0);
        if (!compat(text)) continue;
        double cum = root_[(size_t)tok];
        level.push_back({priority(cum, text), 0, (Token)tok, cum, std::move(text)});
    }
    auto top = [&](std::vector<Child> &v, size_t n) {
        if (v.size() > n) {
            std::partial_sort(v.begin(), v.begin() + (long)n, v.end(), [](const Child &a, const Child &b) { return a.prio > b.prio; });
            v.resize(n);
        } else std::sort(v.begin(), v.end(), [](const Child &a, const Child &b) { return a.prio > b.prio; });
    };
    top(level, (size_t)opt.beam);

    Tree t;
    std::map<std::string, std::pair<double, int>> found;   // word -> (log-prob along the beam path, tokens)
    int used = 0;
    for (int depth = 1; !level.empty() && depth <= opt.max_depth; depth++) {
        if (cancelled()) { release_all(t); return Status::Cancelled; }
        if (now_ms() - t0 > opt.time_budget_ms || used >= opt.node_budget) break;
        if (used + (int)level.size() > opt.node_budget) level.resize((size_t)(opt.node_budget - used));
        std::vector<int> idx;
        for (const Child &c : level) {
            Node n;
            n.tok = c.tok; n.parent = c.parent; n.depth = depth; n.cum = c.cum; n.text = c.text;
            t.n.push_back(std::move(n));
            idx.push_back((int)t.n.size() - 1);
        }
        used += (int)idx.size();
        std::vector<Child> next;
        Status s = eval_nodes(t, idx, [&](int node, const float *row) {
            float lse, end_lp;
            row_stats(row, lse, end_lp);
            Node &n = t.n[(size_t)node];
            n.end_lp = end_lp;
            if (std::isfinite(end_lp) && n.text.size() >= plow.size() && n.text.size() <= 40 && compat(n.text) &&
                is_valid_utf8(n.text)) {
                double lp = n.cum + end_lp;
                auto it = found.find(n.text);
                if (it == found.end() || it->second.first < lp) found[n.text] = {lp, depth};
            }
            if (depth < opt.max_depth) {
                // best `expand` continuation tokens: they extend the word (do not end it)
                std::vector<std::pair<float, int>> best;
                for (int tok = 0; tok < n_vocab_; tok++) {
                    if (is_end_[(size_t)tok] || pieces_[(size_t)tok].empty()) continue;
                    float v = row[tok];
                    if ((int)best.size() == opt.expand && v <= best.back().first) continue;
                    if (!compat(n.text + pieces_[(size_t)tok])) continue;
                    auto pos = best.begin();
                    while (pos != best.end() && pos->first >= v) ++pos;
                    best.insert(pos, {v, tok});
                    if ((int)best.size() > opt.expand) best.pop_back();
                }
                for (auto &b : best) {
                    double cum = n.cum + (double)(b.first - lse);
                    std::string text = n.text + pieces_[(size_t)b.second];
                    next.push_back({priority(cum, text), node, (Token)b.second, cum, std::move(text)});
                }
            }
            return true;
        }, st);
        if (s != Status::Ok) { release_all(t); return s; }
        top(next, (size_t)opt.beam);
        // Parents without a surviving child give their sequence back now.
        std::vector<char> has_child(t.n.size(), 0);
        for (const Child &c : next) has_child[(size_t)c.parent] = 1;
        for (int i : idx) if (!has_child[(size_t)i]) release_node(t, i);
        level = std::move(next);
    }
    release_all(t);

    // Exact whole-word scores for the best beam words (canonical tokenisation, like score_words).
    std::vector<std::pair<double, std::string>> ranked;
    for (auto &kv : found) {
        bool ok = !kv.first.empty();
        for (size_t i = 0; ok && i < kv.first.size();) { uint32_t cp; ok = next_cp(kv.first, i, cp) && is_word_cp(cp); }
        if (ok) ranked.push_back({kv.second.first, kv.first});
    }
    std::sort(ranked.begin(), ranked.end(), [](auto &a, auto &b) { return a.first > b.first; });
    size_t keep = std::min(ranked.size(), (size_t)std::max(2 * k, 8));
    std::vector<std::string> words;
    for (size_t i = 0; i < keep; i++) words.push_back(ranked[i].second);
    std::vector<WordScore> scores;
    ScoreStats st2;
    Status s = score_words(words, scores, &st2);
    st->ms_tokenize += st2.ms_tokenize; st->ms_copy += st2.ms_copy; st->ms_decode += st2.ms_decode;
    st->ms_post += st2.ms_post; st->decodes += st2.decodes; st->nodes += st2.nodes; st->groups += st2.groups;
    if (s != Status::Ok) return s;
    for (size_t i = 0; i < words.size(); i++) {
        if (!std::isfinite(scores[i].lp)) continue;
        NextWord w;
        w.word = words[i];
        w.lp = scores[i].lp;
        w.first_lp = scores[i].first_lp;
        w.n_tokens = scores[i].n_tokens;
        out.push_back(std::move(w));
    }
    std::sort(out.begin(), out.end(), [](const NextWord &a, const NextWord &b) { return a.lp > b.lp; });
    if ((int)out.size() > k) out.resize((size_t)k);
    st->candidates = (int)words.size();
    st->ms = now_ms() - t0;
    return Status::Ok;
}

// ---------------------------------------------------------------------------------------------
// reference scoring (tests): fresh sequence, one token per decode, double precision

void Llm::row_stats_exact(const float *l, double &lse, double &end_lp) const {
    double mx = -INFINITY;
    for (int i = 0; i < n_vocab_; i++) mx = std::max(mx, (double)l[i]);
    double z = 0, e = 0;
    for (int i = 0; i < n_vocab_; i++) {
        double x = std::exp((double)l[i] - mx);
        z += x;
        if (is_end_[(size_t)i]) e += x;
    }
    lse = mx + std::log(z);
    end_lp = e > 0 ? std::log(e / z) : -INFINITY;
}

Status Llm::reference_from_cache(const std::vector<Token> &word, double &lp, double &first_lp) {
    if (!ctx_ || !root_valid_ || word.empty()) return Status::Error;
    llama_memory_t mem = llama_get_memory(ctx_);
    llama_memory_seq_cp(mem, SEQ_MAIN, SEQ_SCRATCH, -1, -1);
    struct Cleanup { llama_memory_t m; ~Cleanup() { llama_memory_seq_rm(m, SEQ_SCRATCH, -1, -1); } } cleanup{mem};
    Batch b;
    lp = (double)root_[(size_t)word[0]];
    first_lp = lp;
    for (size_t j = 0; j < word.size(); j++) {
        b.clear();
        b.add(word[j], (int)(cache_.size() + j), SEQ_SCRATCH, true);
        if (decode_call(b.view()) != 0) return Status::Error;
        const float *l = llama_get_logits_ith(ctx_, 0);
        double lse, end_lp;
        row_stats_exact(l, lse, end_lp);
        if (j + 1 < word.size()) lp += (double)l[word[j + 1]] - lse;
        else lp += end_lp;
    }
    return Status::Ok;
}

Status Llm::reference_score(const std::vector<Token> &context, const std::vector<Token> &word, double &lp,
                            double &first_lp) {
    if (!ctx_ || word.empty() || context.empty()) return Status::Error;
    reset_cache();   // llama_memory_clear: the only reliable way to start a recurrent sequence from nothing
    llama_memory_t mem = llama_get_memory(ctx_);
    (void)mem;
    auto stats = [&](const float *l, double &lse, double &end_lp) {
        double mx = -INFINITY;
        for (int i = 0; i < n_vocab_; i++) mx = std::max(mx, (double)l[i]);
        double z = 0, e = 0;
        for (int i = 0; i < n_vocab_; i++) {
            double x = std::exp((double)l[i] - mx);
            z += x;
            if (is_end_[(size_t)i]) e += x;
        }
        lse = mx + std::log(z);
        end_lp = e > 0 ? std::log(e / z) : -INFINITY;
    };
    Batch b;
    for (size_t at = 0; at < context.size();) {
        size_t end = std::min(context.size(), at + (size_t)n_batch_);
        b.clear();
        for (size_t i = at; i < end; i++) b.add(context[i], (int)i, SEQ_MAIN, i + 1 == context.size());
        if (decode_call(b.view()) != 0) { reset_cache(); return Status::Error; }
        at = end;
    }
    double lse, end_lp;
    const float *l = llama_get_logits_ith(ctx_, -1);
    stats(l, lse, end_lp);
    lp = (double)l[word[0]] - lse;
    first_lp = lp;
    for (size_t j = 0; j < word.size(); j++) {
        b.clear();
        b.add(word[j], (int)(context.size() + j), SEQ_MAIN, true);
        if (decode_call(b.view()) != 0) { reset_cache(); return Status::Error; }
        l = llama_get_logits_ith(ctx_, 0);
        stats(l, lse, end_lp);
        if (j + 1 < word.size()) lp += (double)l[word[j + 1]] - lse;
        else lp += end_lp;
    }
    reset_cache();
    return Status::Ok;
}

}  // namespace vb
