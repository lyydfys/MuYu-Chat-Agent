#pragma once
// Incremental host reference for the independent MCA V3 prefix drafter.
//
// Format family: MCAPFX01 = PrefixGRU, MCAPFX02 = TransitionGRU (seed806,
// MCAPFX02 + TransitionGRU).  File layout is the byte-exact layout produced by
// export_prefix.py: <8s6i> header, strictly ascending vocab_ids, then FP32
// tensors in ORDER + TRANSITION order.  No training code or external data is
// needed here and no global mutable state exists.
//
// Index contract (matches training/prepare() and the Qwen4 teacher capture):
//   x[i] is the target layer-input feature of the row that produced t[i]
//   (prefill last row -> x[0]; verify batch row r -> x[i+1+r]).
//   A committed pair is (x[i], t[i]); rolling from it predicts t[i+1]..t[i+5]:
//     step 0 consumes word(t[i]) from tanh(encode(x[i]))      -> q for t[i+1]
//     step s consumes the chosen/teacher token t[i+s]         -> q for t[i+s+1]
//   Only committed slots r <= i are visible to copy attention (Python
//   `eligible[origin]`, *not* `eligible[used]`); match bonuses use the suffix
//   ending at the tentative position i+s.  OOV tokens have no learnable output
//   weights: q reserves slots only for copy mass.  This reference returns that
//   distribution in global-ID space: first every shortlist ID in ascending
//   order (matching vocab_ids), then every distinct OOV token in the visible
//   window in first-appearance order, aggregated by global ID.
//
// Proposal-time q is the complete, ordered, normalized distribution used for
// sampling/verification.  It is not truncated.  A caller that wants top-K must
// truncate this same q and renormalize before both sampling and verification.
//
// Lifetime / concurrency:
//   * PrefixModel is immutable after load and may be shared read-only.
//     A loaded PrefixModel must outlive every Context/Rollout that uses it.
//   * Context and Rollout are single-owner and not thread safe.  A Rollout
//     borrows its Context: do not copy/move/destroy/mutate the Context while
//     the Rollout is alive (mutation is detected and rejected).
//   * Rollout::distribution() is idempotent between advances; feed()/sample()
//     advance exactly one proposal position.  Up to 5 positions per rollout.
//   * No exceptions are swallowed: malformed files, invalid tokens/features,
//     invalid rollbacks and non-finite probabilities throw mca::v3::Error.
//
// Invariant / rollback example (one decode round):
//   mca::v3::PrefixModel model("draft-v3.mca");
//   mca::v3::Context ctx(model);
//   auto mark = ctx.checkpoint();                 // before optimistic appends
//   auto roll = ctx.rollout(x_i, pending, {5});   // commits (x_i, pending)
//   while (!roll.done()) {
//       const auto& q = roll.distribution();      // ordered ids + normalized q
//       int32_t y = roll.sample(rng);             // or roll.feed(teacher_token)
//   }
//   // verifier accepted k drafts: commit (x_{i+1+r}, t_{i+1+r}) for r < k,
//   // then the next round uses (x_{i+1+k}, tokens[k]) with ctx.rollout(...).
//   // On a rejected speculative batch: ctx.rollback(mark) and continue from
//   // the same committed state with the corrected anchor pair.
#include <algorithm>
#include <cmath>
#include <cstddef>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <limits>
#include <random>
#include <stdexcept>
#include <string>
#include <utility>
#include <vector>
#if defined(__AVX2__)
#include <immintrin.h>
#endif

namespace mca {
namespace v3 {

static_assert(sizeof(float) == 4 && sizeof(int32_t) == 4,
              "MCAPFX weights require 32-bit IEEE-754 float and int32");

inline constexpr int32_t kVocab = 248320;
inline constexpr int32_t kFeatures = 10240;
inline constexpr int32_t kTaps = 5;
inline constexpr int32_t kTapWidth = 2048;
inline constexpr int32_t kBlock = 5;
inline constexpr int32_t kLookback = 384;
inline constexpr int32_t kOverlap = 8;
inline constexpr int32_t kWindow = kLookback + kOverlap; // 392 cached positions
// Extra history retained beyond the 392 positions needed by an exact
// lookback.  It lets rollback() undo optimistic appends without having
// overwritten positions that the restored lookback window needs.
inline constexpr int32_t kRollback = 16;
inline constexpr int32_t kRetain = kWindow + kRollback; // 408 ring capacity
inline constexpr float kDefaultTemperature = 0.6f;

struct Error : std::runtime_error {
    using std::runtime_error::runtime_error;
};

[[noreturn]] inline void fail(const std::string& message) { throw Error(message); }
inline void require(bool ok, const char* message) {
    if (!ok) fail(message);
}

struct Candidate {
    int32_t id = 0;
    float q = 0.0f;
};
using Distribution = std::vector<Candidate>;

struct ModelInfo {
    int version = 0;         // 1 = MCAPFX01 PrefixGRU, 2 = MCAPFX02 TransitionGRU
    bool transition = false; // MCAPFX02 weight tail present
    int32_t rows = 0;        // shortlist size (8192 for seed806 / candidate V3)
    int32_t dim = 0;         // GRU hidden / state width
    int32_t embedding = 0;
    int32_t key_size = 0;
    int32_t vocab = 0;       // global token vocabulary (248320)
    int32_t features = 0;    // 5 * 2048 target taps
    size_t bytes = 0;        // exact accepted file length
    uint64_t fingerprint = 0; // FNV-1a 64 of the accepted bytes (not a security hash)
};

struct RolloutOptions {
    int width = kBlock; // 1..5 proposals
    float temperature = kDefaultTemperature; // q = softmax(logits / temperature)
    const int32_t* stop_tokens = nullptr; // EOG/stop IDs; hit ends the rollout
    int stop_count = 0;
};

inline void validate_options(const RolloutOptions& options) {
    require(options.width >= 1 && options.width <= kBlock,
            "rollout width must be in [1,5]");
    require(std::isfinite(options.temperature) && options.temperature > 0.0f,
            "rollout temperature must be finite and positive");
    require(options.stop_count >= 0, "negative stop token count");
    if (options.stop_count > 0) {
        require(options.stop_tokens != nullptr, "null stop token list");
        for (int i = 0; i < options.stop_count; ++i) {
            const int32_t token = options.stop_tokens[i];
            require(token >= 0 && token < kVocab, "stop token outside vocabulary");
        }
    }
}

// ---------------------------------------------------------------------------
// Portable kernels.  The operation order mirrors prefix_reference.hpp so the
// AVX2 build is bit-identical to the existing batch reference.
// ---------------------------------------------------------------------------
inline uint64_t fnv1a64(const void* data, size_t size) {
    const auto* bytes = static_cast<const uint8_t*>(data);
    uint64_t hash = 1469598103934665603ull;
    for (size_t i = 0; i < size; ++i) {
        hash ^= bytes[i];
        hash *= 1099511628211ull;
    }
    return hash;
}

inline float dot(const float* a, const float* b, int n) {
    float sum = 0.0f;
    int j = 0;
#if defined(__AVX2__)
    __m256 s0 = _mm256_setzero_ps(), s1 = s0;
    for (; j + 16 <= n; j += 16) {
        s0 = _mm256_fmadd_ps(_mm256_loadu_ps(a + j), _mm256_loadu_ps(b + j), s0);
        s1 = _mm256_fmadd_ps(_mm256_loadu_ps(a + j + 8), _mm256_loadu_ps(b + j + 8), s1);
    }
    float tmp[8];
    _mm256_storeu_ps(tmp, _mm256_add_ps(s0, s1));
    for (float v : tmp) sum += v;
#endif
    for (; j < n; ++j) sum += a[j] * b[j];
    return sum;
}

// y[o] = (bias ? bias[o] : 0) + dot(x, W[o], in)
inline void matvec(const float* x, int in, const float* weight, const float* bias,
                   int out, float* y) {
    for (int o = 0; o < out; ++o) {
        y[o] = (bias ? bias[o] : 0.0f) + dot(x, weight + size_t(o) * size_t(in), in);
    }
}

inline void layer_norm(const float* x, int n, const float* weight, const float* bias,
                       float* out) {
    double mean = 0.0, variance = 0.0;
    for (int i = 0; i < n; ++i) mean += x[i];
    mean /= n;
    for (int i = 0; i < n; ++i) {
        const double d = x[i] - mean;
        variance += d * d;
    }
    const float scale = float(1.0 / std::sqrt(variance / n + 1.0e-5));
    for (int i = 0; i < n; ++i) {
        out[i] = (x[i] - float(mean)) * scale * weight[i] + bias[i];
    }
}

inline float sigmoid(float x) { return 1.0f / (1.0f + std::exp(-x)); }

inline void softmax_inplace(float* values, int n) {
    require(n > 0, "empty softmax");
    float peak = values[0];
    for (int i = 0; i < n; ++i) {
        require(std::isfinite(values[i]), "non-finite logit");
        if (values[i] > peak) peak = values[i];
    }
    double mass = 0.0;
    for (int i = 0; i < n; ++i) {
        values[i] = std::exp(values[i] - peak);
        mass += values[i];
    }
    require(std::isfinite(mass) && mass > 0.0, "invalid probability mass");
    for (int i = 0; i < n; ++i) values[i] = float(values[i] / mass);
}

inline void gru_step(float* state, const float* input_gates, const float* hidden_gates,
                     int dim) {
    for (int j = 0; j < dim; ++j) {
        const float reset = sigmoid(input_gates[j] + hidden_gates[j]);
        const float update = sigmoid(input_gates[dim + j] + hidden_gates[dim + j]);
        const float proposal =
            std::tanh(input_gates[2 * dim + j] + reset * hidden_gates[2 * dim + j]);
        state[j] = proposal + update * (state[j] - proposal);
    }
}

// Draw one token from an ordered q, skipping zero-mass entries.  `u` is the
// uniform coordinate in [0,1), normally from std::generate_canonical.
inline int32_t draw_candidate(const Distribution& q, double u) {
    require(std::isfinite(u) && u >= 0.0 && u < 1.0,
            "sampling coordinate outside [0,1)");
    double sum = 0.0;
    int32_t last = -1;
    for (const Candidate& entry : q) {
        if (!(entry.q > 0.0f)) continue;
        last = entry.id;
        sum += entry.q;
        if (u < sum) return last;
    }
    require(last >= 0 && sum > 0.0, "cannot sample from an empty distribution");
    return last; // float rounding: clamp the last positive entry
}

inline const char* format_name(int version) {
    return version == 2 ? "MCAPFX02" : (version == 1 ? "MCAPFX01" : "unknown");
}

class Context;
class Rollout;

// ---------------------------------------------------------------------------
// Immutable weights.
// ---------------------------------------------------------------------------
class PrefixModel {
public:
    PrefixModel() = default;
    explicit PrefixModel(const std::string& path) { load_file(path); }

    void load_file(const std::string& path);
    void load_bytes(const void* data, size_t size);

    const ModelInfo& info() const { return info_; }
    int version() const { return info_.version; }
    bool transition() const { return info_.transition; }
    int rows() const { return info_.rows; }
    int dim() const { return info_.dim; }
    int embedding() const { return info_.embedding; }
    int key_size() const { return info_.key_size; }
    uint64_t fingerprint() const { return info_.fingerprint; }

    // Shortlist lookup.  row_of returns -1 for OOV (global ID not in the table).
    int32_t row_of(int32_t token) const {
        require(token >= 0 && token < kVocab, "token outside vocabulary");
        return local_[size_t(token)];
    }
    int32_t global_id(int row) const {
        require(row >= 0 && row < info_.rows, "shortlist row out of range");
        return global_[size_t(row)];
    }
    // The embedding row used for a global token: its shortlist row, or the
    // reserved OOV row `rows` (Python embed(local.clamp_max(vocab))).
    const float* word(int32_t token) const {
        require(token >= 0 && token < kVocab, "token outside vocabulary");
        const int32_t row = local_[size_t(token)];
        const size_t index = size_t(row < 0 ? info_.rows : row);
        return words_.data() + index * size_t(info_.embedding);
    }
    int32_t oov_row() const { return info_.rows; } // words_ has rows + 1 rows

private:
    friend class Context;
    friend class Rollout;

    ModelInfo info_;
    std::vector<int32_t> global_; // rows
    std::vector<int32_t> local_;  // kVocab -> row, -1 for OOV
    std::vector<float> words_;    // (rows + 1) * embedding; last row = OOV
    std::vector<float> encode_w_, encode_b_;
    std::vector<float> norm_w_, norm_b_;
    std::vector<float> cell_ih_, cell_hh_, cell_bih_, cell_bhh_;
    std::vector<float> post_w_, post_b_;
    std::vector<float> output_w_, output_b_;
    std::vector<float> key_w_, query_w_;
    std::vector<float> null_w_, null_b_;
    std::vector<float> match_, distance_, horizon_;
    // MCAPFX02 / TransitionGRU only.
    std::vector<float> address_w_, word_address_w_, readout_w_;
    std::vector<float> reuse_w_, reuse_b_, strength_, sharpness_;
    std::vector<float> align_w_, align_b_;
};

inline void PrefixModel::load_file(const std::string& path) {
    std::ifstream stream(path, std::ios::binary | std::ios::ate);
    if (!stream) fail("cannot open prefix draft file: " + path);
    const std::streamoff end = stream.tellg();
    if (end < 0 || uint64_t(end) > (uint64_t(1) << 30)) {
        fail("invalid prefix draft file size: " + path);
    }
    stream.seekg(0, std::ios::beg);
    std::vector<uint8_t> raw(static_cast<size_t>(end));
    if (!raw.empty() &&
        !stream.read(reinterpret_cast<char*>(raw.data()), static_cast<std::streamsize>(raw.size()))) {
        fail("cannot read prefix draft file: " + path);
    }
    load_bytes(raw.data(), raw.size());
}

inline void PrefixModel::load_bytes(const void* data, size_t size) {
    if (size < 32) fail("truncated prefix draft header");
    if (data == nullptr) fail("null prefix draft data");
    const auto* raw = static_cast<const uint8_t*>(data);
    int version = 0;
    if (std::memcmp(raw, "MCAPFX02", 8) == 0) version = 2;
    else if (std::memcmp(raw, "MCAPFX01", 8) == 0) version = 1;
    else fail("unsupported prefix draft version (expected MCAPFX01 or MCAPFX02)");
    int32_t header[6];
    std::memcpy(header, raw + 8, sizeof(header));
    const int32_t rows = header[0], dim = header[1], emb = header[2];
    const int32_t key_size = header[3], vocab = header[4], features = header[5];
    if (rows < 32 || rows > 65536) fail("invalid prefix draft shape: rows");
    if (dim < 32 || dim > 768) fail("invalid prefix draft shape: width");
    if (emb < 8 || emb > 512) fail("invalid prefix draft shape: embedding");
    if (key_size < 8 || key_size > 256) fail("invalid prefix draft shape: key_size");
    if (vocab != kVocab) fail("invalid prefix draft shape: vocabulary");
    if (features != kFeatures) fail("invalid prefix draft shape: feature count");

    uint64_t expected = 32 + uint64_t(rows) * 4;
    const auto add = [&expected](uint64_t count) { expected += count * 4; };
    add(uint64_t(rows + 1) * emb);
    add(uint64_t(dim) * features);
    add(uint64_t(dim)); // encode.bias
    add(uint64_t(dim)); // norm.weight
    add(uint64_t(dim)); // norm.bias
    add(uint64_t(3) * dim * emb);
    add(uint64_t(3) * dim * dim);
    add(uint64_t(3) * dim);
    add(uint64_t(3) * dim);
    add(uint64_t(dim)); // post.weight
    add(uint64_t(dim)); // post.bias
    add(uint64_t(rows) * dim);
    add(uint64_t(rows));
    add(uint64_t(key_size) * (dim + emb));
    add(uint64_t(key_size) * dim);
    add(uint64_t(dim)); // null.weight
    add(1);             // null.bias
    add(kOverlap + 1);  // match
    add(10);            // distance
    add(kBlock);        // horizon
    if (version == 2) {
        add(uint64_t(dim) * key_size);  // address.weight
        add(uint64_t(emb) * key_size);  // word_address.weight
        add(uint64_t(dim) * dim);       // readout.weight
        add(uint64_t(dim));             // reuse.weight
        add(1);                         // reuse.bias
        add(kBlock);                    // strength
        add(1);                         // sharpness
        add(uint64_t(dim) * dim);       // align.weight
        add(uint64_t(dim));             // align.bias
    }
    if (size < expected) fail("truncated prefix draft file");
    if (size > expected) fail("trailing bytes after prefix draft weights");

    // Parse into a scratch model so a failed load leaves *this untouched.
    PrefixModel next;
    next.global_.resize(size_t(rows));
    std::memcpy(next.global_.data(), raw + 32, size_t(rows) * 4);
    next.local_.assign(size_t(kVocab), -1);
    for (int i = 0; i < rows; ++i) {
        const int32_t token = next.global_[size_t(i)];
        if (token < 0 || token >= kVocab || (i > 0 && token <= next.global_[size_t(i - 1)])) {
            fail("invalid prefix vocabulary IDs: expected strictly ascending IDs in [0,248320)");
        }
        next.local_[size_t(token)] = i;
    }
    size_t cursor = 32 + size_t(rows) * 4;
    const auto read = [&](size_t count, const char* name) {
        if (cursor + count * 4 > size) fail(std::string("truncated weight: ") + name);
        std::vector<float> out(count);
        if (count) std::memcpy(out.data(), raw + cursor, count * 4);
        cursor += count * 4;
        for (size_t i = 0; i < count; ++i) {
            const float value = out[i];
            if (!std::isfinite(value)) {
                fail(std::string("non-finite weight in ") + name);
            }
            if (!(std::fabs(value) < 1.0e4f)) {
                fail(std::string("out-of-range weight in ") + name);
            }
        }
        return out;
    };
    next.words_ = read(size_t(rows + 1) * emb, "embed.weight");
    next.encode_w_ = read(size_t(dim) * features, "encode.weight");
    next.encode_b_ = read(size_t(dim), "encode.bias");
    next.norm_w_ = read(size_t(dim), "norm.weight");
    next.norm_b_ = read(size_t(dim), "norm.bias");
    next.cell_ih_ = read(size_t(3) * dim * emb, "cell.weight_ih");
    next.cell_hh_ = read(size_t(3) * dim * dim, "cell.weight_hh");
    next.cell_bih_ = read(size_t(3) * dim, "cell.bias_ih");
    next.cell_bhh_ = read(size_t(3) * dim, "cell.bias_hh");
    next.post_w_ = read(size_t(dim), "post.weight");
    next.post_b_ = read(size_t(dim), "post.bias");
    next.output_w_ = read(size_t(rows) * dim, "output.weight");
    next.output_b_ = read(size_t(rows), "output.bias");
    next.key_w_ = read(size_t(key_size) * (dim + emb), "key.weight");
    next.query_w_ = read(size_t(key_size) * dim, "query.weight");
    next.null_w_ = read(size_t(dim), "null.weight");
    next.null_b_ = read(1, "null.bias");
    next.match_ = read(kOverlap + 1, "match");
    next.distance_ = read(10, "distance");
    next.horizon_ = read(kBlock, "horizon");
    if (version == 2) {
        next.address_w_ = read(size_t(dim) * key_size, "address.weight");
        next.word_address_w_ = read(size_t(emb) * key_size, "word_address.weight");
        next.readout_w_ = read(size_t(dim) * dim, "readout.weight");
        next.reuse_w_ = read(size_t(dim), "reuse.weight");
        next.reuse_b_ = read(1, "reuse.bias");
        next.strength_ = read(kBlock, "strength");
        next.sharpness_ = read(1, "sharpness");
        next.align_w_ = read(size_t(dim) * dim, "align.weight");
        next.align_b_ = read(size_t(dim), "align.bias");
    }
    require(cursor == size, "prefix draft layout mismatch");
    next.info_ = ModelInfo{version, version == 2, rows, dim, emb, key_size, vocab,
                           features, size, fnv1a64(raw, size)};
    *this = std::move(next);
}

// ---------------------------------------------------------------------------
// Persistent, rollback-able committed prefix state.
//
// The ring keeps the last kRetain=408 committed positions: the 384 visible
// copy slots, the 8 overlap positions needed by the length-8 suffix match,
// and 16 positions of rollback headroom.  Between rollouts the encoding
// state, word embedding choice, key cache, transition address and readout
// value for every retained position are already computed; committing a new
// position costs one encode + small projections, and a 5-position rollout
// never re-encodes the prefix.
// ---------------------------------------------------------------------------
class Context {
public:
    explicit Context(const PrefixModel& model) : model_(&model) {
        require(model.rows() >= 32 && model.dim() >= 32,
                "context requires a successfully loaded PrefixModel");
        const int dim = model.dim(), key = model.key_size();
        tokens_.resize(size_t(kRetain));
        states_.resize(size_t(kRetain) * dim);
        keys_.resize(size_t(kRetain) * key);
        if (model.transition()) {
            addresses_.resize(size_t(kRetain) * key);
            values_.resize(size_t(kRetain) * dim);
        }
        scratch_tap_.resize(size_t(kFeatures));
        scratch_pre_.resize(size_t(dim));
        scratch_state_.resize(size_t(dim));
        scratch_encoded_.resize(size_t(dim + model.embedding()));
        scratch_key_.resize(size_t(key));
        scratch_address_.resize(size_t(key));
        scratch_token_address_.resize(size_t(key));
        scratch_value_.resize(size_t(dim));
    }

    Context(const Context&) = delete;
    Context& operator=(const Context&) = delete;

    const PrefixModel& model() const { return *model_; }
    void reset() {
        start_ = 0;
        head_ = 0;
        count_ = 0;
        total_ = 0;
        ++revision_;
    }
    size_t committed() const { return total_; } // absolute positions committed
    size_t retained() const { return count_; }  // positions currently cached
    size_t window_start() const { return start_; }
    size_t checkpoint() const { return total_; }

    // Undo committed positions after `mark` (a previous checkpoint() value).
    // A checkpoint is exact when all positions its lookback needs are still
    // retained: checkpoints up to kRollback=16 optimistic commits behind a
    // full window are supported.  Older checkpoints that would silently lose
    // lookback/matching history are rejected instead of producing a different q.
    void rollback(size_t mark) {
        require(mark <= total_, "rollback checkpoint is in the future");
        if (mark == total_) return;
        require(mark >= start_, "rollback crosses the retained prefix window");
        if (mark == start_ && mark > 0) fail("rollback would leave no retained anchor");
        const size_t needed = std::min(mark, size_t(kWindow));
        if (mark - start_ < needed) {
            fail("rollback would lose cached lookback history (checkpoint too old)");
        }
        count_ = mark - start_;
        total_ = mark;
        ++revision_;
    }

    // Append the next committed pair (x[i], t[i]).  Strong guarantee: on any
    // validation failure the context, checkpoint and revision are unchanged.
    void commit(const float* feature, int32_t token) {
        const PrefixModel& m = *model_;
        const int dim = m.dim(), emb = m.embedding(), key_size = m.key_size();
        require(token >= 0 && token < kVocab, "prefix token outside vocabulary");
        require(feature != nullptr, "null anchor feature");
        for (int i = 0; i < kFeatures; ++i) {
            require(std::isfinite(feature[i]), "non-finite anchor feature");
            scratch_tap_[size_t(i)] = feature[i];
        }
        for (int layer = 0; layer < kTaps; ++layer) {
            float* tap = scratch_tap_.data() + size_t(layer) * kTapWidth;
            double norm = 0.0;
            for (int i = 0; i < kTapWidth; ++i) norm += double(tap[i]) * tap[i];
            require(std::isfinite(norm) && norm > 1.0e-12, "invalid anchor feature norm");
            const float scale = float(std::sqrt(2048.0 / norm));
            for (int i = 0; i < kTapWidth; ++i) tap[i] *= scale;
        }
        matvec(scratch_tap_.data(), kFeatures, m.encode_w_.data(), m.encode_b_.data(), dim,
               scratch_pre_.data());
        layer_norm(scratch_pre_.data(), dim, m.norm_w_.data(), m.norm_b_.data(),
                   scratch_state_.data());
        for (int i = 0; i < dim; ++i) scratch_state_[size_t(i)] = std::tanh(scratch_state_[size_t(i)]);
        const float* input = m.word(token);
        std::copy(scratch_state_.begin(), scratch_state_.end(), scratch_encoded_.begin());
        std::copy(input, input + emb, scratch_encoded_.begin() + dim);
        matvec(scratch_encoded_.data(), dim + emb, m.key_w_.data(), nullptr, key_size,
               scratch_key_.data());
        if (m.transition()) {
            address_of(scratch_state_.data(), input, scratch_address_.data());
            matvec(scratch_state_.data(), dim, m.readout_w_.data(), nullptr, dim,
                   scratch_value_.data());
        }

        if (count_ == size_t(kRetain)) {
            head_ = (head_ + 1) % size_t(kRetain);
            ++start_;
            --count_;
        }
        const size_t index = slot(count_);
        tokens_[index] = token;
        std::copy(scratch_state_.begin(), scratch_state_.end(),
                  states_.begin() + size_t(index) * dim);
        std::copy(scratch_key_.begin(), scratch_key_.end(),
                  keys_.begin() + size_t(index) * key_size);
        if (m.transition()) {
            std::copy(scratch_address_.begin(), scratch_address_.end(),
                      addresses_.begin() + size_t(index) * key_size);
            std::copy(scratch_value_.begin(), scratch_value_.end(),
                      values_.begin() + size_t(index) * dim);
        }
        ++count_;
        total_ = start_ + count_;
        ++revision_;
    }

    // Commit (x[i], t[i]) and return a rollout that predicts t[i+1..i+width].
    Rollout rollout(const float* feature, int32_t token, const RolloutOptions& options = {});

    // Roll again from the current last committed anchor without appending.
    Rollout proposal(const RolloutOptions& options = {});

private:
    friend class Rollout;
    size_t slot(size_t relative) const { return (head_ + relative) % size_t(kRetain); }
    void address_of(const float* state, const float* input, float* out) {
        const PrefixModel& m = *model_;
        const int dim = m.dim(), emb = m.embedding(), key_size = m.key_size();
        matvec(state, dim, m.address_w_.data(), nullptr, key_size, out);
        matvec(input, emb, m.word_address_w_.data(), nullptr, key_size,
               scratch_token_address_.data());
        double norm = 0.0;
        for (int i = 0; i < key_size; ++i) {
            out[i] += scratch_token_address_[size_t(i)];
            norm += double(out[i]) * out[i];
        }
        require(std::isfinite(norm), "non-finite transition address");
        const float scale = float(1.0 / std::max(1.0e-12, std::sqrt(norm)));
        for (int i = 0; i < key_size; ++i) out[i] *= scale;
    }

    const PrefixModel* model_;
    size_t total_ = 0; // absolute committed count
    size_t start_ = 0; // absolute index of oldest retained position
    size_t head_ = 0;  // ring slot of oldest retained position
    size_t count_ = 0; // retained positions
    uint64_t revision_ = 0;
    std::vector<int32_t> tokens_;
    std::vector<float> states_, keys_, addresses_, values_;
    std::vector<float> scratch_tap_, scratch_pre_, scratch_state_, scratch_encoded_;
    std::vector<float> scratch_key_, scratch_address_, scratch_token_address_, scratch_value_;
};

// ---------------------------------------------------------------------------
// One rollout over at most five future positions from a committed anchor.
// ---------------------------------------------------------------------------
class Rollout {
public:
    Rollout(Rollout&&) noexcept = default;
    Rollout& operator=(Rollout&&) noexcept = default;
    Rollout(const Rollout&) = delete;
    Rollout& operator=(const Rollout&) = delete;

    int width() const { return width_; }
    int produced() const { return int(chosen_.size()); } // proposals advanced so far
    bool done() const { return done_; }
    bool stopped() const { return stopped_; }
    int32_t anchor() const { return tentative_.empty() ? -1 : tentative_[0]; }
    const std::vector<int32_t>& chosen() const { return chosen_; }

    // Ordered, normalized q for the current proposal position.  The first call
    // computes and caches the GRU step; repeated calls return the same q.
    const Distribution& distribution() {
        require(!done_, "rollout is finished");
        require(context_ != nullptr && context_->revision_ == context_revision_,
                "context modified while a rollout is alive");
        if (has_distribution_) return distribution_;
        compute();
        has_distribution_ = true;
        return distribution_;
    }

    // Advance with an explicit token (teacher forcing or a token drawn by the
    // caller from distribution()).  Any valid vocabulary ID is accepted, even
    // when q(token)==0, matching full-forward teacher-forced parity fixtures.
    // A token in stop_tokens ends the rollout after being recorded.
    void feed(int32_t token) {
        require(!done_, "rollout is finished");
        require(has_distribution_, "feed requires the current distribution first");
        require(token >= 0 && token < kVocab, "rollout token outside vocabulary");
        tentative_.push_back(token);
        chosen_.push_back(token);
        has_distribution_ = false;
        if (std::binary_search(stop_.begin(), stop_.end(), token)) {
            stopped_ = true;
            done_ = true;
            return;
        }
        if (int(chosen_.size()) >= width_) done_ = true;
    }

    // Draw from the current ordered q and advance.  `rng` is any
    // UniformRandomBitGenerator (e.g. std::mt19937_64).
    template <class Rng>
    int32_t sample(Rng& rng) {
        require(!done_, "rollout is finished");
        const Distribution& q = distribution();
        const double u = std::generate_canonical<double, 53>(rng);
        const int32_t token = draw_candidate(q, u);
        feed(token);
        return token;
    }

private:
    friend class Context;
    Rollout(const Context& context, int width, float temperature,
            const int32_t* stop_tokens, int stop_count);

    void compute();
    void address_of(const float* state, const float* input, float* out);

    const PrefixModel* model_ = nullptr;
    const Context* context_ = nullptr;
    uint64_t context_revision_ = 0;
    int width_ = 0;
    float temperature_ = kDefaultTemperature;
    std::vector<int32_t> stop_;      // sorted, unique
    std::vector<int32_t> tentative_; // [anchor, fed tokens...]
    std::vector<int32_t> chosen_;    // proposals advanced so far
    std::vector<float> state_, estimate_;
    std::vector<float> gates_ih_, gates_hh_, post_, q_vec_, logits_, prior_;
    std::vector<float> context_acc_, origin_, token_address_;
    Distribution distribution_;
    bool has_distribution_ = false;
    bool done_ = false;
    bool stopped_ = false;
};

inline Rollout::Rollout(const Context& context, int width, float temperature,
                        const int32_t* stop_tokens, int stop_count)
    : model_(context.model_),
      context_(&context),
      context_revision_(context.revision_),
      width_(width),
      temperature_(temperature) {
    require(context.count_ > 0, "rollout requires a committed anchor");
    const PrefixModel& m = *model_;
    const int dim = m.dim(), key_size = m.key_size(), rows = m.rows();
    const size_t last = context.slot(context.count_ - 1);
    state_.assign(context.states_.begin() + last * dim,
                  context.states_.begin() + (last + 1) * dim);
    estimate_.assign(size_t(dim), 0.0f);
    gates_ih_.resize(size_t(3) * dim);
    gates_hh_.resize(size_t(3) * dim);
    post_.resize(size_t(dim));
    q_vec_.resize(size_t(key_size));
    logits_.resize(size_t(rows));
    prior_.resize(size_t(kRetain));
    context_acc_.resize(size_t(dim));
    origin_.resize(size_t(key_size));
    token_address_.resize(size_t(key_size));
    if (stop_tokens != nullptr && stop_count > 0) {
        stop_.assign(stop_tokens, stop_tokens + stop_count);
        std::sort(stop_.begin(), stop_.end());
        stop_.erase(std::unique(stop_.begin(), stop_.end()), stop_.end());
    }
    tentative_.push_back(context.tokens_[last]);
    if (!stop_.empty() && std::binary_search(stop_.begin(), stop_.end(), tentative_[0])) {
        stopped_ = true;
        done_ = true;
    }
}

inline void Rollout::address_of(const float* state, const float* input, float* out) {
    const PrefixModel& m = *model_;
    const int dim = m.dim(), emb = m.embedding(), key_size = m.key_size();
    matvec(state, dim, m.address_w_.data(), nullptr, key_size, out);
    matvec(input, emb, m.word_address_w_.data(), nullptr, key_size, token_address_.data());
    double norm = 0.0;
    for (int i = 0; i < key_size; ++i) {
        out[i] += token_address_[size_t(i)];
        norm += double(out[i]) * out[i];
    }
    require(std::isfinite(norm), "non-finite transition address");
    const float scale = float(1.0 / std::max(1.0e-12, std::sqrt(norm)));
    for (int i = 0; i < key_size; ++i) out[i] *= scale;
}

inline void Rollout::compute() {
    const PrefixModel& m = *model_;
    const Context& c = *context_;
    const int dim = m.dim(), emb = m.embedding(), key_size = m.key_size(), rows = m.rows();
    const int step = produced(); // 0..width-1
    require(step < width_ && tentative_.size() == size_t(step + 1), "invalid rollout state");
    const int32_t token = tentative_.back();
    const float* word = m.word(token);

    // GRU: state_i + word(t[i+s]) -> state for the tentative position; post-LN.
    matvec(word, emb, m.cell_ih_.data(), m.cell_bih_.data(), 3 * dim, gates_ih_.data());
    matvec(state_.data(), dim, m.cell_hh_.data(), m.cell_bhh_.data(), 3 * dim, gates_hh_.data());
    gru_step(state_.data(), gates_ih_.data(), gates_hh_.data(), dim);
    layer_norm(state_.data(), dim, m.post_w_.data(), m.post_b_.data(), post_.data());

    const int n = int(c.count_);
    const int first = std::max(0, n - kLookback);
    std::fill(prior_.begin(), prior_.begin() + n, 0.0f);

    if (m.transition()) {
        // TransitionGRU.contextualize(): origin query for the copy prior/context
        // uses the *unmodified* post-GRU decoded state for the next estimate.
        if (step == 0) {
            const size_t last = c.slot(size_t(n - 1));
            std::copy(c.addresses_.begin() + last * key_size,
                      c.addresses_.begin() + (last + 1) * key_size, origin_.begin());
        } else {
            address_of(estimate_.data(), word, origin_.data());
        }
        matvec(post_.data(), dim, m.align_w_.data(), m.align_b_.data(), dim, estimate_.data());
        const float factor = std::exp(std::clamp(m.sharpness_[0], 0.0f, 4.0f));
        const int begin = std::max(1, first);
        std::vector<float> scores(size_t(n - begin + 1));
        scores[0] = 0.0f; // slot 0 is the abstention/null option of the copy prior
        for (int r = begin; r < n; ++r) {
            const size_t previous = c.slot(size_t(r - 1));
            const float cosine =
                dot(origin_.data(), c.addresses_.data() + previous * key_size, key_size);
            scores[size_t(1 + r - begin)] = factor * (cosine - 0.5f);
            prior_[size_t(r)] = m.strength_[size_t(step)] * cosine;
        }
        softmax_inplace(scores.data(), int(scores.size()));
        const float gate =
            1.0f / (1.0f + std::exp(-dot(post_.data(), m.reuse_w_.data(), dim) - m.reuse_b_[0]));
        std::fill(context_acc_.begin(), context_acc_.end(), 0.0f);
        for (int r = begin; r < n; ++r) {
            const size_t slot = c.slot(size_t(r));
            const float weight = scores[size_t(1 + r - begin)];
            const float* value = c.values_.data() + slot * dim;
            for (int d = 0; d < dim; ++d) context_acc_[size_t(d)] += weight * value[d];
        }
        for (int d = 0; d < dim; ++d) post_[size_t(d)] += gate * context_acc_[size_t(d)];
    }

    matvec(post_.data(), dim, m.query_w_.data(), nullptr, key_size, q_vec_.data());
    matvec(post_.data(), dim, m.output_w_.data(), m.output_b_.data(), rows, logits_.data());
    for (int i = 0; i < rows; ++i) logits_[size_t(i)] /= temperature_;
    softmax_inplace(logits_.data(), rows);

    // Copy/abstention attention over committed slots r in [first, n).
    const int slots = n - first;
    std::vector<float> scores(size_t(slots + 1));
    for (int r = first; r < n; ++r) {
        int matched = 0;
        for (; matched < kOverlap && r > matched; ++matched) {
            const int i = step - matched;
            const int32_t left =
                i >= 0 ? tentative_[size_t(i)] : c.tokens_[c.slot(size_t(n - 1 + i))];
            if (left != c.tokens_[c.slot(size_t(r - 1 - matched))]) break;
        }
        const int bucket = int(std::log2(double(n - r)));
        const size_t slot = c.slot(size_t(r));
        float score =
            dot(q_vec_.data(), c.keys_.data() + slot * key_size, key_size) /
            std::sqrt(float(key_size));
        score += m.match_[size_t(matched)];
        score += m.distance_[size_t(bucket)];
        score += prior_[size_t(r)];
        scores[size_t(r - first)] = score;
    }
    const float null_score =
        dot(post_.data(), m.null_w_.data(), dim) + m.null_b_[0] + m.horizon_[size_t(step)];
    scores[size_t(slots)] = null_score;
    softmax_inplace(scores.data(), slots + 1);

    // merge(): generation mass goes only to shortlist rows; copy mass from each
    // visible token is aggregated by global ID (shortlist index or OOV slot).
    distribution_.clear();
    distribution_.reserve(size_t(rows + slots));
    const float null_weight = scores[size_t(slots)];
    for (int i = 0; i < rows; ++i) {
        distribution_.push_back(Candidate{m.global_[size_t(i)], logits_[size_t(i)] * null_weight});
    }
    for (int r = first; r < n; ++r) {
        const size_t slot = c.slot(size_t(r));
        const int32_t tok = c.tokens_[slot];
        const float weight = scores[size_t(r - first)];
        const int32_t row = m.local_[size_t(tok)];
        if (row >= 0) {
            distribution_[size_t(row)].q += weight;
            continue;
        }
        auto found = std::find_if(distribution_.begin() + rows, distribution_.end(),
                                  [tok](const Candidate& entry) { return entry.id == tok; });
        if (found == distribution_.end()) distribution_.push_back(Candidate{tok, weight});
        else found->q += weight;
    }
    double total = 0.0;
    for (const Candidate& entry : distribution_) {
        require(std::isfinite(entry.q) && entry.q >= 0.0f, "invalid proposal probability");
        total += entry.q;
    }
    require(std::isfinite(total) && std::abs(total - 1.0) <= 1.0e-4,
            "proposal mass is not normalized");
}

inline Rollout Context::rollout(const float* feature, int32_t token,
                                const RolloutOptions& options) {
    validate_options(options);
    commit(feature, token);
    return Rollout(*this, options.width, options.temperature, options.stop_tokens,
                   options.stop_count);
}

inline Rollout Context::proposal(const RolloutOptions& options) {
    validate_options(options);
    require(count_ > 0, "proposal requires a committed anchor");
    return Rollout(*this, options.width, options.temperature, options.stop_tokens,
                   options.stop_count);
}

} // namespace v3
} // namespace mca
