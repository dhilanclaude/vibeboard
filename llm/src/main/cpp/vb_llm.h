// SPDX-License-Identifier: GPL-3.0-only
// Vibeboard on-device language model core: exact whole-word scoring on top of llama.cpp.
// Plain C++ (no JNI types) so it also builds as a host test binary.
//
// The context handling (snapshots of the whole model state instead of truncating a hybrid
// recurrent/attention memory) follows the approach of Lokey's native layer (MIT licence,
// Copyright (c) 2026 Nicolo' D'Evangelista, app/src/main/c/lokey.c: text_checkpoint, rank_context,
// restore_text); see NOTICE.
#pragma once

#include <atomic>
#include <cmath>
#include <cstdint>
#include <functional>
#include <map>
#include <string>
#include <vector>

struct llama_model;
struct llama_batch;
struct llama_context;
struct llama_vocab;

namespace vb {

typedef int32_t Token;

// How score_words decodes the token trie of the candidates.
//  Batched:    all nodes of one depth in one llama_decode, one sequence copy per node. Fewest decodes.
//  Sequential: depth-first walk in a single sequence, one token per decode, the state saved before a branch and restored
//              after it. Every decode has the same shape as the one-word-at-a-time reference, so the scores do not depend
//              on which other candidates are scored (K-quant models are not batch-size stable).
//  Auto:       Sequential for small tries (at most auto_nodes nodes), else Batched.
//  Flat:       ONE llama_decode per group whatever the depth: every candidate path that is not a token prefix of another gets a
//              sequence of its own and all its tokens, padded to the group's longest path (a hybrid recurrent model splits a batch
//              into equal-length runs per sequence; equal lengths keep it one graph computation). A decode costs a large fixed
//              amount on a phone (~30 ms) and little per extra row, so this trades a few padded rows for depth-1 fewer decodes.
//  Cost:       per group, Flat or Batched, whichever the measured cost of a decode on this device predicts to be faster: a decode
//              takes about fixed + per_row x rows (fitted from every decode this instance made); Flat saves (depth - 1) fixed
//              costs and pays for its padding and repeated prefixes. A phone (fixed cost large) gets Flat, a fast desktop core
//              mostly Batched.
enum class Strategy { Auto = 0, Batched = 1, Sequential = 2, Flat = 3, Cost = 4 };
#define VB_LLM_ROWSTATS 1   // row_stats_fast and row_stats_reference exist (the host tool's stats mode)
#define VB_LLM_FAST 1   // this core has Strategy::Flat, the word memo and probe_rows (the host test's flow mode checks it)

// How the compute threads of the model are organised (see Llm::configure_threads).
struct ThreadConfig {
    bool pool = true;          // one persistent ggml thread pool for the life of the model; false: ggml makes and joins threads in every decode
    int batch_threads = 0;     // threads for decodes of several tokens (0: Config::n_threads)
    int single_threads = 0;    // threads for decodes of one token (0: same); only without a pool, a pool always uses all of its threads
    int poll = 0;              // 0..100: how long the pool threads spin for the next graph before they sleep (0: at once; ThreadSetup.POLL_WAIT, the Kotlin default, matches it; ggml itself defaults to 50)
    uint64_t cpu_mask = 0;     // bit i = cpu i: the worker thread and the threads it creates are confined to these cpus; 0 = no restriction
};

struct Config {
    int n_ctx = 512;             // KV cells in total (context + scoring branches + snapshots)
    int max_ctx_tokens = 256;    // longest context (priming prefix included) that is evaluated
    int n_threads = 4;
    int max_group = 48;          // candidates scored in one trie pass (one sequence per live node)
    // evaluated once after BOS; "" for none. Chosen by the "prime" host test: best mean log-prob, top-1 and MRR of 10 tried
    std::string priming = "Casual text messages:\n\n";
    bool snapshots = true;       // test switch: keep state snapshots for rollback
    int eval_chunk = 0;          // test switch: decode contexts in chunks of this many tokens (0 = n_batch)
    // Sticky text window (chars of the text before the word): the start stays where it was while the text still contains it
    // (appended or edited near the end) and moves forward by about the window_keep only when the window outgrows
    // window_chars, to a word boundary. 0 = off: every call starts from the end of what it is given.
    int window_chars = 600;
    int window_keep = 300;
    Strategy strategy = Strategy::Batched;
    ThreadConfig thread;
    int auto_nodes = 4;          // Strategy::Auto: tries up to this many nodes are walked sequentially (as fast as batched, and exact)
    // Word memo: whole-word scores kept per evaluated context. Key = the exact token sequence of the context (priming prefix
    // included) and the word's own tokens, so a score is only ever reused after the very same tokens: any edit, cursor move or
    // window move that changes one token of the context is a miss. Cleared with the cache, on a strategy or priming change.
    int memo_contexts = 4;       // contexts kept (least recently used dropped); 0 = off
    int memo_words = 256;        // words kept per context
    // Strategy::Cost: a fixed decode cost model (ms) instead of the one fitted from the decodes made; 0 = fit (the default)
    double cost_fixed_ms = 0, cost_row_ms = 0;
};

enum class Status { Ok, Cancelled, Error };


struct ContextStats {
    double ms = 0;               // whole set_context call
    double ms_tokenize = 0;
    int n_tokens = 0;            // tokens in the evaluated context (priming prefix included)
    int n_evaluated = 0;         // tokens that had to be run through the model
    int n_reused = 0;            // tokens whose state came from the live state or a snapshot
    bool restored = false;       // a snapshot had to be copied back
    bool fresh = false;          // nothing reusable: evaluated from the priming prefix
    bool window_jump = false;    // the text window outgrew window_chars: its start moved forward
    bool window_reset = false;   // the previous window start was not found in the text (other field, far edit): started anew
    int n_prefix = 0;            // tokens of the priming prefix (BOS and priming text) inside n_tokens
    int n_words = 0;             // words of the text window that is evaluated (tokens that start a word)
};

struct WordScore {
    float first_lp = -INFINITY;  // log P(first token | context)
    float lp = -INFINITY;        // log P(all tokens, then the word ends | context); -inf if not scorable
    int n_tokens = 0;
    // P(the next token begins with a comma / a period / a space / a space and an emoji) after the word's last token (the row that gives the word its end probability); -1: not known
    float end_c = -1.0f, end_p = -1.0f, end_s = -1.0f, end_e = -1.0f;
};

struct ScoreStats {
    double ms = 0, ms_tokenize = 0, ms_copy = 0, ms_decode = 0, ms_post = 0;
    int candidates = 0, unique = 0, nodes = 0, decodes = 0, groups = 0;
    int memo_hits = 0;           // distinct words answered from the memo (no decode)
    int rows = 0;                // tokens put through llama_decode (Flat: padding included)
    int flat_groups = 0;         // groups decoded flat (Strategy::Flat, or chosen by Strategy::Cost)
    double cost_fixed = 0, cost_row = 0;   // the decode cost model at the end of the call (ms; see Strategy::Cost)
};

struct NextWord {
    std::string word;
    float lp = -INFINITY;        // exact whole-word log-probability (as score_words would give it)
    float first_lp = -INFINITY;
    int n_tokens = 0;
};

// One next token with its log-probability (see Llm::top_tokens).
struct TokenLp {
    Token tok = 0;
    float lp = -INFINITY;
};

struct NextOptions {
    int beam = 12;               // paths kept per level
    int expand = 4;              // best continuation tokens taken from each path
    int max_depth = 6;           // tokens per word
    int node_budget = 64;        // tokens decoded in total
    double time_budget_ms = 400;
};

// Result of splitting the text before the cursor (see Llm::set_context).
struct Split {
    std::string body;            // context text that is evaluated (no trailing spaces)
    std::string lead;            // what precedes a candidate word: " " or ""
    std::string partial;         // the word being typed, not part of the evaluated context
};
Split split_text(const std::string &text);

// Text classification shared by the vocabulary tables and the tests.
bool is_word_cp(uint32_t cp);                                    // letters, digits, apostrophe, ...
bool next_cp(const std::string &s, size_t &i, uint32_t &cp);     // false on malformed/incomplete UTF-8
bool is_valid_utf8(const std::string &s);

class Llm {
public:
    Llm();
    ~Llm();
    Llm(const Llm &) = delete;
    Llm &operator=(const Llm &) = delete;

    // Once per process, before load(): loads the dynamic ggml CPU backend variants from `lib_dir` (arm64 builds;
    // ignored by static builds) and returns llama.cpp's CPU feature string. Empty string: no usable backend.
    static std::string init_backends(const std::string &lib_dir);

    bool load(const std::string &path, const Config &cfg, std::string *error);
    void unload();
    bool loaded() const { return ctx_ != nullptr; }
    void set_threads(int n);
    void set_strategy(Strategy s) { if (s != cfg_.strategy) clear_memo(); cfg_.strategy = s; }
    // Word memo (see Config::memo_contexts): drop everything / number of words held / switch on (n contexts) or off (0).
    void clear_memo() { memo_.clear(); }
    int memo_size() const;
    void set_memo(int contexts) { cfg_.memo_contexts = contexts < 0 ? 0 : contexts; if (cfg_.memo_contexts == 0) memo_.clear(); }
    // Benchmark: one llama_decode of n tokens after the live context, either n separate one-token sequences (a trie level) or
    // one sequence of n tokens; ms of that call (the median of reps).
    Status probe_rows(int n, bool one_seq, int reps, double &ms);
    Strategy strategy() const { return cfg_.strategy; }
    // Benchmark: average time of copying the context state to a spare sequence (save) and back (restore), in ms.
    Status time_state_ops(int reps, double &save_ms, double &restore_ms);
    int threads() const { return threads_; }
    // Persistent pool, thread counts per decode kind, spin level and cpu confinement. The threads are created by the calling
    // thread and inherit its priority and cpu mask, so set those first. `note` receives what the system refused.
    Status configure_threads(const ThreadConfig &c, std::string *note);
    const ThreadConfig &thread_config() const { return cfg_.thread; }
    // Measurement only: sleep the pool's threads at once instead of after their spin (the next decode wakes them). False when this build cannot reach ggml's pause.
    bool park_pool();
    // Benchmark: `reps` decodes of one token each, back to back in a spare sequence; the milliseconds of each.
    Status probe_decode(int reps, std::vector<double> &ms);
    int window_chars() const { return cfg_.window_chars; }
    int window_keep() const { return cfg_.window_keep; }

    // Cancellation: safe from any thread. The worker clears it when it starts the next request.
    void request_cancel() { cancel_.store(true, std::memory_order_relaxed); }
    void clear_cancel() { cancel_.store(false, std::memory_order_relaxed); }
    bool cancelled() const { return cancel_.load(std::memory_order_relaxed); }

    // Text before the cursor. The word being typed (trailing letters/digits/apostrophes) is split off
    // and NOT evaluated: candidates are always scored as whole words after the same context, so the
    // evaluated context stays identical while a word is typed and is reused as it grows.
    Status set_context(const std::string &text_before_cursor, ContextStats *stats);

    // The k most probable next tokens after the current context, best first, with their log-probabilities (log-softmax of the logits).
    // word_starts_only: only tokens that begin a word the way the context asks for (a leading space when the text ended in a space,
    // else a plain word start): the first tokens of the continuations a keyboard can suggest. Needs set_context first.
    Status top_tokens(int k, bool word_starts_only, std::vector<TokenLp> &out) const;
    // P(the next token begins with a space and an emoji) after the context; -1 without one.
    double emoji_start() const;
    // First token of lead+word for each word (lead: " " or "" as Split::lead says), -1 where the word cannot be tokenised.
    // Independent of the context (used to index a lexicon by first token).
    std::vector<Token> first_tokens(const std::vector<std::string> &words, const std::string &lead) const;

    // Exact log P(word, then the word ends | context) for each word.
    Status score_words(const std::vector<std::string> &words, std::vector<WordScore> &out, ScoreStats *stats);

    // The model's own best whole-word continuations for `prefix` (case-insensitive prefix, may be empty).
    Status next_words(int k, const std::string &prefix, std::vector<NextWord> &out, const NextOptions &opt,
                      ScoreStats *stats);

    // Numerical self-check for the benchmark: evaluates `text` as a context in one decode and in chunks of 13 tokens
    // and returns the largest log-prob difference over tokens with probability above 1e-3 (clears the cache).
    // Quantised models can depend on how tokens are batched; this tells how much on this device.
    Status consistency_check(const std::string &text, double &max_diff, int chunk = 13);

    // Drop all cached state (keeps the model loaded).
    void reset_cache();
    // Change the priming prefix (clears the cache).
    bool set_priming(const std::string &priming);

    // ---- inspection and test hooks ----
    const std::string &lead() const { return lead_; }
    const std::string &partial() const { return partial_; }
    const std::vector<Token> &context_tokens() const { return cache_; }
    const std::vector<float> &root_logprobs() const { return root_; }   // log-softmax of the next token
    int vocab_size() const { return n_vocab_; }
    const std::string &piece(Token t) const { return pieces_[t]; }
    bool token_ends_word(Token t) const { return is_end_[t] != 0; }
    int snapshot_count() const;
    // Tokens of lead+word as a continuation of the current context; empty on failure.
    std::vector<Token> word_tokens(const std::string &word) const;
    // Evaluate exactly this token list as the context (lead given), bypassing text handling.
    Status debug_set_tokens(const std::vector<Token> &tokens, const std::string &lead, ContextStats *stats);
    // Reference implementation (clears all cached state of this instance, so use a separate instance in tests):
    // fresh memory, whole context in one decode, then the word token by token, double-precision maths.
    Status reference_score(const std::vector<Token> &context, const std::vector<Token> &word, double &lp,
                           double &first_lp);
    // Same arithmetic as reference_score but starting from a copy of the live context state: isolates the
    // batching/branching logic from numerical differences between ways of evaluating the context.
    Status reference_from_cache(const std::vector<Token> &word, double &lp, double &first_lp);
    // Tokenise a string exactly as the context body is (no BOS, no special parsing).
    std::vector<Token> tokenize(const std::string &s) const;
    const std::string &last_log() const;
    // The scalar double-precision loop that row_stats (vectorized) replaced, and row_stats itself, public so that the host tool compares the two.
    void row_stats_reference(const float *logits, float &lse, float &end_lp, float *odds) const;
    void row_stats_fast(const float *logits, float &lse, float &end_lp, float *odds) const { row_stats(logits, lse, end_lp, odds); }

private:
    struct Snapshot {
        int seq = -1;
        std::vector<Token> tokens;
        std::vector<float> root;
        uint64_t stamp = 0;
        bool pinned = false;
    };
    struct Node {
        Token tok = 0;
        int parent = -1;
        int depth = 0;
        int seq = -1;
        double cum = 0;
        float end_lp = -INFINITY;
        float odds[4] = {-1.0f, -1.0f, -1.0f, -1.0f};   // word-end odds of the row (comma, period, space, emoji)
        std::string text;        // next_words: word text so far (after the lead)
    };
    struct Tree {
        std::vector<Node> n;
        Tree() { n.emplace_back(); n[0].seq = 0; }
    };
    struct Batch;

    void build_vocab();
    bool build_prefix();
    Status sync_tokens(const std::vector<Token> &want, ContextStats *st);
    Status decode_chunks(const std::vector<Token> &toks, size_t from, int seq, std::vector<float> *root_out);
    void drop_snapshots_not_matching(const std::vector<Token> &want);
    void take_snapshot();
    void free_snapshot(Snapshot &s);
    int alloc_seq();
    void free_seq(int seq);
    void release_node(Tree &t, int node);
    void release_all(Tree &t);
    Status eval_nodes(Tree &t, const std::vector<int> &idx, const std::function<bool(int, const float *)> &on_row,
                      ScoreStats *st);
    Status score_group(const std::vector<const std::vector<Token> *> &toks, std::vector<WordScore> &res,
                       ScoreStats *st);
    Status walk_sequential(Tree &t, const std::vector<std::vector<int>> &kids, ScoreStats *st);
    Status score_flat(const std::vector<const std::vector<Token> *> &cands, std::vector<WordScore> &res, ScoreStats *st);
    struct MemoCtx {
        std::vector<Token> ctx;
        std::map<std::vector<Token>, WordScore> words;
        uint64_t stamp = 0;
    };
    MemoCtx *memo_find(bool create);
    int node_budget() const;
    bool continuation_tokens(const std::string &word, std::vector<Token> &out) const;
    void row_stats(const float *logits, float &lse, float &end_lp, float *odds = nullptr) const;
    void row_stats_exact(const float *logits, double &lse, double &end_lp) const;
    // for row_stats: 0/1 masks (the token ends a word; its piece begins with a space), the short lists of the comma, period and emoji-start tokens, and a scratch row
    std::vector<float> end_maskf_, space_maskf_;
    std::vector<int> idx_comma_, idx_period_, idx_emoji_;
    mutable std::vector<float> xbuf_;

    Config cfg_;
    llama_model *model_ = nullptr;
    llama_context *ctx_ = nullptr;
    const llama_vocab *vocab_ = nullptr;
    int n_vocab_ = 0;
    int threads_ = 4;
    int n_batch_ = 64;
    std::atomic<bool> cancel_{false};

    std::vector<std::string> pieces_;
    std::vector<uint8_t> is_end_;       // token ends the current word (starts with space/punctuation/newline, or EOG)
    std::vector<Token> emoji_starts_;   // the pieces that begin with a space and an emoji
    std::vector<uint8_t> cls_;          // piece begins with a comma (1), a period (2), a space (4; with an emoji after it 12): the word-end odds
    std::vector<uint8_t> start_plain_;  // piece begins with a word character (candidate without leading space)
    std::vector<uint8_t> start_space_;  // piece is a space followed by a word character
    std::vector<Token> prefix_;         // BOS + priming tokens
    std::vector<Token> cache_;          // tokens whose state is in sequence 0
    std::vector<float> root_;           // log-softmax of the logits after cache_
    bool root_valid_ = false;
    std::string lead_, partial_;
    uint64_t anchor_ = 0;            // hash of the first chars of the current text window (no text is kept)
    bool has_anchor_ = false;
    std::string apply_window(std::string body, ContextStats *st);
    void drop_pool();
    void free_retired();
    int decode_call(llama_batch b);
    // decode cost model: exponentially weighted least squares of ms = fixed + per_row * rows over the decodes made
    double cs0_ = 0, cs1_ = 0, cs2_ = 0, ct0_ = 0, ct1_ = 0;
    void cost_model(double &fixed, double &per_row) const;
    std::vector<void *> retired_;    // dropped thread pools the backend may still point to
    void *pool_ = nullptr;           // ggml_threadpool_t
    bool affinity_saved_ = false;
    std::vector<char> affinity_orig_;
    std::vector<Snapshot> snaps_;
    uint64_t stamp_ = 0;
    std::vector<int> free_seqs_;
    std::vector<char> seq_used_;
    std::vector<float> scratch_;
    std::vector<MemoCtx> memo_;
    uint64_t memo_stamp_ = 0;
public:
    // the decode cost model as fitted so far (defaults until enough decodes of different sizes were seen); tests may feed it
    void cost_estimate(double &fixed, double &per_row) const { cost_model(fixed, per_row); }
    void cost_observe(int rows, double ms);
};

}  // namespace vb
