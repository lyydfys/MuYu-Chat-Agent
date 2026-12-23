#pragma once

// Incremental CPU proposals for MCA TransitionGRU. MCAPFX02 uses HC means
// and MCAPFX03 uses mixed attention inputs with the same tensor layout.
// The target verifies every proposal before it enters the committed history.

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <limits>
#include <numeric>
#include <random>
#include <string>
#include <unordered_map>
#include <utility>
#include <vector>

namespace mca::llm {

class McaV3Draft {
public:
    static constexpr int kLayers = 5;
    static constexpr int kHidden = 2048;
    static constexpr int kFeatures = kLayers * kHidden;
    static constexpr int kBlock = 5;
    static constexpr int kLookback = 384;
    static constexpr int kShortlistSupport = 64;
    static constexpr int kTargetVocab = 248320;

    struct Candidate {
        int32_t id;
        float p;
    };
    using Distribution = std::vector<Candidate>;
    using Taps = std::array<const float *, kLayers>;

    McaV3Draft() = default;
    McaV3Draft(const McaV3Draft &) = delete;
    McaV3Draft &operator=(const McaV3Draft &) = delete;

    bool loaded() const { return loaded_; }
    int32_t vocab_rows() const { return V_; }
    int32_t width() const { return W_; }
    int32_t embedding() const { return E_; }
    int32_t key_size() const { return K_; }
    int32_t tokens_committed() const { return (int32_t) tokens_.size(); }
    const std::string &source_path() const { return source_path_; }
    uint64_t source_bytes() const { return source_bytes_; }
    bool mixed_features() const { return loaded_ && mixed_features_; }

    bool load(const std::string &path, std::string *error = nullptr) {
        auto fail = [&](const std::string &why) {
            if (error) *error = why;
            loaded_ = false;
            return false;
        };
        std::ifstream in(path, std::ios::binary | std::ios::ate);
        if (!in) return fail("cannot open V3 draft file: " + path);
        const std::streamoff total = in.tellg();
        in.seekg(0, std::ios::beg);
        if (total < 32) return fail("V3 draft file is truncated");
        Header h{};
        if (!read_exact(in, &h, sizeof(h))) return fail("cannot read V3 draft header");
        if (std::memcmp(h.magic, "MCAPFX02", 8) != 0 &&
            std::memcmp(h.magic, "MCAPFX03", 8) != 0) {
            return fail("unsupported V3 draft format: expected MCAPFX02 or MCAPFX03");
        }
        mixed_features_ = std::memcmp(h.magic, "MCAPFX03", 8) == 0;
        if (h.features != kFeatures || h.vocab != kTargetVocab) {
            return fail("V3 draft feature or target vocab contract mismatch");
        }
        if (h.rows < 32 || h.rows > 65536 || h.dim < 32 || h.dim > 768 ||
            h.embedding < 8 || h.embedding > 512 || h.key_size < 8 || h.key_size > 256) {
            return fail("V3 draft dimensions are outside supported bounds");
        }
        V_ = h.rows;
        W_ = h.dim;
        E_ = h.embedding;
        K_ = h.key_size;
        const uint64_t expected = expected_bytes(V_, W_, E_, K_);
        if ((uint64_t) total != expected) {
            return fail("V3 draft file size " + std::to_string((uint64_t) total) +
                        " does not match layout " + std::to_string(expected));
        }
        std::vector<int32_t> ids((size_t) V_);
        if (!read_exact(in, ids.data(), ids.size() * sizeof(int32_t))) {
            return fail("cannot read V3 draft vocabulary");
        }
        for (int32_t i = 0; i < V_; ++i) {
            if (ids[i] < 0 || ids[i] >= kTargetVocab || (i && ids[(size_t) i - 1] >= ids[i])) {
                return fail("V3 draft vocabulary is not strictly increasing inside the target vocab");
            }
        }
        auto read_tensor = [&](std::vector<float> &dst, uint64_t count) -> bool {
            dst.resize((size_t) count);
            if (!read_exact(in, dst.data(), count * sizeof(float))) return false;
            for (float v : dst) {
                if (!std::isfinite(v) || std::fabs(v) > 1.0e4f) return false;
            }
            return true;
        };
        const uint64_t w = (uint64_t) W_, e = (uint64_t) E_, k = (uint64_t) K_, v = (uint64_t) V_;
        if (!read_tensor(embed_, (v + 1) * e) ||
            !read_tensor(encode_w_, w * kFeatures) || !read_tensor(encode_b_, w) ||
            !read_tensor(norm_w_, w) || !read_tensor(norm_b_, w) ||
            !read_tensor(cell_ih_, 3 * w * e) || !read_tensor(cell_hh_, 3 * w * w) ||
            !read_tensor(cell_bih_, 3 * w) || !read_tensor(cell_bhh_, 3 * w) ||
            !read_tensor(post_w_, w) || !read_tensor(post_b_, w) ||
            !read_tensor(output_w_, v * w) || !read_tensor(output_b_, v) ||
            !read_tensor(key_w_, k * (w + e)) || !read_tensor(query_w_, k * w) ||
            !read_tensor(null_w_, w) || !read_tensor(null_b_, 1) ||
            !read_tensor(match_, 9) || !read_tensor(distance_, 10) ||
            !read_tensor(horizon_, kBlock) ||
            !read_tensor(address_w_, k * w) || !read_tensor(word_address_w_, k * e) ||
            !read_tensor(readout_w_, w * w) || !read_tensor(reuse_w_, w) ||
            !read_tensor(reuse_b_, 1) || !read_tensor(strength_, kBlock) ||
            !read_tensor(sharpness_, 1) || !read_tensor(align_w_, w * w) ||
            !read_tensor(align_b_, w)) {
            return fail("V3 draft tensor is truncated or contains nonfinite weights");
        }
        if (in.peek() != std::char_traits<char>::eof()) return fail("V3 draft has trailing bytes");
        source_path_ = path;
        source_bytes_ = (uint64_t) total;
        vocab_ids_ = std::move(ids);
        slot_of_token_.clear();
        slot_of_token_.reserve(vocab_ids_.size() * 2);
        for (int32_t i = 0; i < V_; ++i) slot_of_token_[vocab_ids_[(size_t) i]] = i;
        scratch_x_.resize(kFeatures);
        scratch_y_.resize((size_t) std::max(W_, V_));
        scratch_h_.resize((size_t) W_);
        scratch_gi_.resize((size_t) 3 * W_);
        scratch_gh_.resize((size_t) 3 * W_);
        scratch_raw_.resize((size_t) W_);
        scratch_fused_.resize((size_t) W_);
        scratch_qctx_.resize((size_t) K_);
        scratch_qcopy_.resize((size_t) K_);
        scratch_emb_.resize((size_t) K_);
        scratch_hidden_.resize((size_t) W_);
        scratch_align_.resize((size_t) W_);
        scratch_context_.resize((size_t) W_);
        scratch_est_.resize((size_t) K_);
        loaded_ = true;
        begin_request();
        if (error) error->clear();
        return true;
    }

    void begin_request() {
        tokens_.clear();
        locals_.clear();
        anchor_state_.clear();
        past_.clear();
        readouts_.clear();
        key_full_.clear();
        slot_key_.clear();
        prefill_ready_ = false;
        rng_ready_ = false;
        last_seed_ = 0;
        std::fill(prefill_feat_.begin(), prefill_feat_.end(), 0.0f);
        if ((int) prefill_feat_.size() != kFeatures) prefill_feat_.assign(kFeatures, 0.0f);
    }

    // Copy the last prompt row from five independent layer tap buffers. The
    // caller guarantees each buffer is [rows, 2048] in layer order 20/24/28/32/36.
    void capture_prefill(const Taps &taps, int row, std::string *error = nullptr) {
        if (!loaded_) {
            if (error) *error = "V3 draft not loaded";
            return;
        }
        for (int l = 0; l < kLayers; ++l) {
            if (!taps[l] || row < 0) {
                prefill_ready_ = false;
                if (error) *error = "V3 prefill taps unavailable";
                return;
            }
            std::memcpy(prefill_feat_.data() + (size_t) l * kHidden,
                        taps[l] + (size_t) row * kHidden,
                        kHidden * sizeof(float));
        }
        for (float v : prefill_feat_) {
            if (!std::isfinite(v)) {
                prefill_ready_ = false;
                if (error) *error = "V3 prefill taps are nonfinite";
                return;
            }
        }
        prefill_ready_ = true;
    }

    // Propose from tokens[0..i] where tokens[i] is the current pending token.
    // Every returned distribution is normalized over its ordered support; the
    // sampled token is always present with positive mass in the same row.
    bool propose(int32_t pending, int width, uint32_t draft_seed,
                 std::vector<int32_t> &out_tokens,
                 std::vector<Distribution> &out_q,
                 std::string *error = nullptr) {
        out_tokens.clear();
        out_q.clear();
        auto fail = [&](const std::string &why) {
            if (error) *error = why;
            return false;
        };
        if (!loaded_) return fail("V3 draft not loaded");
        if (width < 1 || width > kBlock) return fail("V3 draft width outside [1,5]");
        if (tokens_.empty()) {
            if (!prefill_ready_) return fail("V3 prefill anchor feature not captured");
            append_position(pending, prefill_feat_.data());
            if (tokens_.empty()) return fail("V3 failed to initialize the first anchor");
        } else if (tokens_.back() != pending) {
            return fail("V3 pending token does not match committed history");
        }
        if (!rng_ready_ || last_seed_ != draft_seed) {
            rng_.seed(draft_seed ^ 0x85ebca6bu);
            last_seed_ = draft_seed;
            rng_ready_ = true;
        }
        const int origin = (int) tokens_.size() - 1;
        std::vector<int32_t> tentative;
        tentative.reserve(kBlock);
        scratch_hidden_ = anchor_state_;
        scratch_est_.assign((size_t) K_, 0.0f);
        for (int step = 0; step < width; ++step) {
            const int32_t word_token = step == 0 ? pending : tentative[(size_t) step - 1];
            const int32_t local_word = local_index_for_embedding(word_token);
            const int emb_idx = local_word < V_ ? local_word : V_;
            const float *word_emb = embed_.data() + (size_t) emb_idx * E_;
            // Raw GRU cell step, then post projection.
            linear_into(cell_ih_.data(), word_emb, cell_bih_.data(), scratch_gi_.data(), 3 * W_, E_);
            linear_into(cell_hh_.data(), scratch_hidden_.data(), cell_bhh_.data(),
                        scratch_gh_.data(), 3 * W_, W_);
            std::vector<float> hidden_prev = scratch_hidden_;
            gru_update(scratch_gi_.data(), scratch_gh_.data(), hidden_prev.data(), scratch_hidden_.data());
            layernorm_into(scratch_hidden_.data(), post_w_.data(), post_b_.data(), scratch_raw_.data(), W_);
            // Contextual transition read: query = anchor/predicted address + word address.
            linear_into(word_address_w_.data(), word_emb, nullptr, scratch_emb_.data(), K_, E_);
            if (step == 0) {
                for (int d = 0; d < K_; ++d) scratch_qctx_[d] = past_[d] + scratch_emb_[d];
            } else {
                for (int d = 0; d < K_; ++d) scratch_qctx_[d] = scratch_est_[d] + scratch_emb_[d];
            }
            const int k0 = std::max(0, origin - kLookback);
            const int nslots = origin - k0;
            std::vector<float> cos((size_t) std::max(1, nslots), 0.0f);
            if (nslots > 0) {
                const float inv_q = inverse_l2(scratch_qctx_.data(), K_);
                std::vector<double> scores((size_t) nslots);
                double sum_exp = 1.0;  // null slot logit is 0
                const float gain = std::exp(clampf(sharpness_[0], 0.0f, 4.0f));
                for (int k = k0; k < origin; ++k) {
                    const int idx = k - k0;
                    double dot = 0.0;
                    const float *q = scratch_qctx_.data();
                    const float *sk = slot_key_[k % kSlots].data();
                    for (int d = 0; d < K_; ++d) dot += (double) q[d] * sk[d];
                    const float c = (float) (dot * inv_q);
                    cos[(size_t) idx] = c;
                    const double e = std::exp((double) (gain * (c - 0.50f)));
                    scores[(size_t) idx] = e;
                    sum_exp += e;
                }
                std::fill(scratch_context_.begin(), scratch_context_.end(), 0.0f);
                for (int k = k0; k < origin; ++k) {
                    const int idx = k - k0;
                    const float weight = (float) (scores[(size_t) idx] / sum_exp);
                    if (weight == 0.0f) continue;
                    const float *v = readouts_[(k + 1) % kSlots].data();
                    for (int d = 0; d < W_; ++d) scratch_context_[d] += weight * v[d];
                }
                double reuse = reuse_b_[0];
                for (int d = 0; d < W_; ++d) reuse += (double) reuse_w_[d] * scratch_raw_[d];
                const float gate = (float) (1.0 / (1.0 + std::exp(-reuse)));
                for (int d = 0; d < W_; ++d) scratch_fused_[d] = scratch_raw_[d] + gate * scratch_context_[d];
            } else if (nslots == 0) {
                std::memcpy(scratch_fused_.data(), scratch_raw_.data(), (size_t) W_ * sizeof(float));
            }
            // Full copy attention over the visible window of committed/pending keys.
            linear_into(query_w_.data(), scratch_fused_.data(), nullptr, scratch_qcopy_.data(), K_, W_);
            const int r0 = std::max(0, origin - (kLookback - 1));
            const int nr = origin - r0 + 1;
            std::vector<double> copy_logits((size_t) nr);
            double cmax = -std::numeric_limits<double>::infinity();
            const float inv_sqrt_k = 1.0f / std::sqrt((float) K_);
            for (int r = r0; r <= origin; ++r) {
                const int idx = r - r0;
                double dot = 0.0;
                const float *kf = key_full_[r % kSlots].data();
                for (int d = 0; d < K_; ++d) dot += (double) scratch_qcopy_[d] * kf[d];
                const int delta = origin - r;
                int dist = 0;
                {
                    double x = std::log2((double) delta + 1.0);
                    dist = std::min(9, (int) std::floor(x + 1e-9));
                }
                int m = match_score(origin + step, r, tentative);
                double v = dot * inv_sqrt_k + (double) match_[(size_t) m] + (double) distance_[(size_t) std::min(9, dist)];
                if (r >= 1 && r - 1 >= k0 && (r - 1) < origin) {
                    v += (double) strength_[step] * (double) cos[(size_t) (r - 1 - k0)];
                }
                copy_logits[(size_t) idx] = v;
                if (v > cmax) cmax = v;
            }
            // Generation distribution.
            linear_into(output_w_.data(), scratch_fused_.data(), output_b_.data(),
                        scratch_y_.data(), V_, W_);
            const float inv_temp = 1.0f / (0.6f);
            float gmax = -std::numeric_limits<float>::infinity();
            for (int j = 0; j < V_; ++j) {
                scratch_y_[(size_t) j] *= inv_temp;
                if (scratch_y_[(size_t) j] > gmax) gmax = scratch_y_[(size_t) j];
            }
            double gsum = 0.0;
            for (int j = 0; j < V_; ++j) {
                scratch_y_[(size_t) j] = std::exp(scratch_y_[(size_t) j] - gmax);
                gsum += scratch_y_[(size_t) j];
            }
            if (!(gsum > 0.0) || !std::isfinite(gsum)) return fail("V3 generation softmax failed");
            const double inv_g = 1.0 / gsum;
            // Null logit and copy softmax.
            double null_logit = null_b_[0];
            for (int d = 0; d < W_; ++d) null_logit += (double) null_w_[d] * scratch_fused_[d];
            null_logit += horizon_[(size_t) step];
            double csum = std::exp(null_logit - cmax);
            std::vector<double> cp((size_t) nr);
            for (int idx = 0; idx < nr; ++idx) {
                double e = std::exp(copy_logits[(size_t) idx] - cmax);
                cp[(size_t) idx] = e;
                csum += e;
            }
            if (!(csum > 0.0) || !std::isfinite(csum)) return fail("V3 copy softmax failed");
            const double p_null = std::exp(null_logit - cmax) / csum;
            // Merge probabilities into dense shortlist + sparse OOV slots.
            std::vector<float> q_short((size_t) V_);
            for (int j = 0; j < V_; ++j) q_short[(size_t) j] = (float) (p_null * scratch_y_[(size_t) j] * inv_g);
            std::unordered_map<int32_t, float> q_oov;
            for (int r = r0; r <= origin; ++r) {
                const float pc = (float) (cp[(size_t) (r - r0)] / csum);
                if (pc <= 0.0f) continue;
                const int32_t loc = locals_[r];
                if (loc < V_) {
                    q_short[(size_t) loc] += pc;
                } else {
                    q_oov[tokens_[r]] += pc;
                }
            }
            std::vector<std::pair<float, int32_t>> ranked;
            ranked.reserve((size_t) V_ + q_oov.size());
            for (int j = 0; j < V_; ++j) {
                const float p = q_short[(size_t) j];
                if (p > 0.0f) ranked.emplace_back(p, vocab_ids_[(size_t) j]);
            }
            for (const auto &kv : q_oov) {
                if (kv.second > 0.0f) ranked.emplace_back(kv.second, kv.first);
            }
            if (ranked.empty()) return fail("V3 produced an empty proposal support");
            const int keep = std::min<int>(kShortlistSupport, (int) ranked.size());
            auto better = [](const std::pair<float, int32_t> &a, const std::pair<float, int32_t> &b) {
                if (a.first != b.first) return a.first > b.first;
                return a.second < b.second;
            };
            std::partial_sort(ranked.begin(), ranked.begin() + keep, ranked.end(), better);
            ranked.resize((size_t) keep);
            double mass = 0.0;
            for (const auto &e : ranked) mass += e.first;
            if (!(mass > 0.0) || !std::isfinite(mass)) return fail("V3 proposal mass collapsed");
            Distribution dist;
            dist.reserve((size_t) keep);
            for (const auto &e : ranked) {
                dist.push_back(Candidate{e.second, (float) ((double) e.first / mass)});
            }
            std::sort(dist.begin(), dist.end(), [](const Candidate &a, const Candidate &b) { return a.id < b.id; });
            // Keep the serialized probability sum stable after the float cast.
            {
                double s = 0.0;
                for (const auto &e : dist) s += e.p;
                if (!(s > 0.0) || !std::isfinite(s)) return fail("V3 proposal normalization failed");
                double max_p = -1.0;
                size_t max_i = 0;
                for (size_t i = 0; i < dist.size(); ++i) {
                    const double p = (double) dist[i].p / s;
                    if (p > max_p) {
                        max_p = p;
                        max_i = i;
                    }
                }
                float acc = 0.0f;
                for (size_t i = 0; i < dist.size(); ++i) {
                    const float p = (float) ((double) dist[i].p / s);
                    dist[i].p = p;
                    acc += p;
                }
                dist[max_i].p = std::max(1.0e-7f, dist[max_i].p + (1.0f - acc));
            }
            // Draw one proposal token from that exact truncated, renormalized q.
            std::uniform_real_distribution<double> unit(0.0, 1.0);
            double u = unit(rng_);
            int chosen = -1;
            for (size_t i = 0; i < dist.size(); ++i) {
                u -= (double) dist[i].p;
                if (u < 0.0) {
                    chosen = (int) i;
                    break;
                }
            }
            if (chosen < 0) {
                size_t best = 0;
                for (size_t i = 1; i < dist.size(); ++i) if (dist[i].p > dist[best].p) best = i;
                chosen = (int) best;
            }
            const int32_t sampled = dist[(size_t) chosen].id;
            out_tokens.push_back(sampled);
            out_q.push_back(std::move(dist));
            tentative.push_back(sampled);
            // Estimated address for the next tentative step: address(align(raw)).
            linear_into(align_w_.data(), scratch_raw_.data(), align_b_.data(), scratch_align_.data(), W_, W_);
            linear_into(address_w_.data(), scratch_align_.data(), nullptr, scratch_est_.data(), K_, W_);
        }
        return true;
    }

    // Commit the accepted prefix and the freshly sampled pending token. Taps
    // must point at the verification batch's first row (stride 2048).
    bool commit_verified(int accepted, const std::vector<int32_t> &sampled,
                         const Taps &taps, std::string *error = nullptr) {
        auto fail = [&](const std::string &why) {
            if (error) *error = why;
            return false;
        };
        if (!loaded_) return fail("V3 draft not loaded");
        if (accepted < 0 || accepted > sampled.size()) return fail("invalid accepted count");
        if (tokens_.empty()) return fail("V3 commit before initial anchor");
        if (sampled.size() != (size_t) accepted + 1) return fail("V3 verification sample count mismatch");
        for (int k = 0; k < accepted; ++k) {
            std::vector<float> raw((size_t) kFeatures);
            if (!collect_taps(taps, k, raw)) return fail("V3 verification taps unavailable");
            append_position(sampled[(size_t) k], raw.data());
            if (tokens_.size() != locals_.size() || anchor_state_.size() != (size_t) W_) {
                return fail("V3 append invariant failed");
            }
        }
        {
            std::vector<float> raw((size_t) kFeatures);
            if (!collect_taps(taps, accepted, raw)) return fail("V3 verification anchor taps unavailable");
            append_position(sampled[(size_t) accepted], raw.data());
        }
        return true;
    }

    uint32_t last_seed() const { return last_seed_; }

private:
    struct Header {
        char magic[8];
        int32_t rows;
        int32_t dim;
        int32_t embedding;
        int32_t key_size;
        int32_t vocab;
        int32_t features;
    };
    static_assert(sizeof(Header) == 32, "MCAPFX02/03 header must be 32 bytes");

    static bool read_exact(std::ifstream &in, void *dst, size_t bytes) {
        if (bytes == 0) return true;
        in.read(reinterpret_cast<char *>(dst), (std::streamsize) bytes);
        return in.good() && (size_t) in.gcount() == bytes;
    }

    static uint64_t expected_bytes(int64_t V, int64_t W, int64_t E, int64_t K) {
        const uint64_t v = (uint64_t) V, w = (uint64_t) W, e = (uint64_t) E, k = (uint64_t) K;
        uint64_t floats = 0;
        floats += (v + 1) * e;
        floats += w * kFeatures + w;
        floats += w + w;
        floats += 3 * w * e + 3 * w * w + 3 * w + 3 * w;
        floats += w + w;
        floats += v * w + v;
        floats += k * (w + e) + k * w + w + 1 + 9 + 10 + kBlock;
        floats += k * w + k * e + w * w + w + 1 + kBlock + 1;
        floats += w * w + w;
        return 32 + v * 4 + floats * sizeof(float);
    }

    static float clampf(float x, float lo, float hi) {
        return x < lo ? lo : (x > hi ? hi : x);
    }

    static float inverse_l2(const float *x, int n) {
        double s = 0.0;
        for (int i = 0; i < n; ++i) s += (double) x[i] * x[i];
        return s > 0.0 ? (float) (1.0 / std::sqrt(s)) : 0.0f;
    }

    // Matrix-vector product with four independent accumulators for vectorization.
    static void linear_into(const float *w, const float *x, const float *b, float *y, int out, int in) {
        for (int o = 0; o < out; ++o) {
            const float *row = w + (size_t) o * in;
            float a0 = 0.0f, a1 = 0.0f, a2 = 0.0f, a3 = 0.0f;
            int i = 0;
            for (; i + 4 <= in; i += 4) {
                a0 += row[i] * x[i];
                a1 += row[i + 1] * x[i + 1];
                a2 += row[i + 2] * x[i + 2];
                a3 += row[i + 3] * x[i + 3];
            }
            float acc = (a0 + a1) + (a2 + a3);
            for (; i < in; ++i) acc += row[i] * x[i];
            y[o] = acc + (b ? b[o] : 0.0f);
        }
    }

    void gru_update(const float *gi, const float *gh, const float *h_prev, float *h_out) const {
        const int W = W_;
        for (int i = 0; i < W; ++i) {
            const float z = 1.0f / (1.0f + std::exp(-(gi[W + i] + gh[W + i])));
            const float r = 1.0f / (1.0f + std::exp(-(gi[i] + gh[i])));
            const float n = std::tanh(gi[2 * W + i] + r * gh[2 * W + i]);
            h_out[i] = (1.0f - z) * n + z * h_prev[i];
        }
    }

    bool collect_taps(const Taps &taps, int row, std::vector<float> &raw) const {
        if ((int) raw.size() != kFeatures) raw.resize((size_t) kFeatures);
        for (int l = 0; l < kLayers; ++l) {
            if (!taps[l] || row < 0) return false;
            const float *src = taps[l] + (size_t) row * kHidden;
            for (int d = 0; d < kHidden; ++d) {
                if (!std::isfinite(src[d])) return false;
            }
            std::memcpy(raw.data() + (size_t) l * kHidden, src, kHidden * sizeof(float));
        }
        return true;
    }

    int32_t local_index_for_embedding(int32_t token) const {
        auto it = slot_of_token_.find(token);
        if (it != slot_of_token_.end()) return it->second;
        return V_;
    }

    void encode_state(const float *raw) {
        // Per-layer normalization keeps each target layer's scale as one vote.
        for (int l = 0; l < kLayers; ++l) {
            const float *src = raw + (size_t) l * kHidden;
            double s = 0.0;
            for (int d = 0; d < kHidden; ++d) s += (double) src[d] * src[d];
            const float scale = s > 0.0 ? (float) (std::sqrt((double) kHidden) / std::sqrt(s)) : 0.0f;
            float *dst = scratch_x_.data() + (size_t) l * kHidden;
            for (int d = 0; d < kHidden; ++d) dst[d] = src[d] * scale;
        }
        linear_into(encode_w_.data(), scratch_x_.data(), encode_b_.data(), scratch_y_.data(), W_, kFeatures);
        layernorm_into(scratch_y_.data(), norm_w_.data(), norm_b_.data(), scratch_y_.data(), W_);
        for (int i = 0; i < W_; ++i) scratch_y_[(size_t) i] = std::tanh(scratch_y_[(size_t) i]);
    }

    void layernorm_into(const float *x, const float *w, const float *b, float *y, int n) const {
        double mean = 0.0;
        for (int i = 0; i < n; ++i) mean += x[i];
        mean /= n;
        double var = 0.0;
        for (int i = 0; i < n; ++i) {
            const double d = (double) x[i] - mean;
            var += d * d;
        }
        var /= n;
        const float inv = (float) (1.0 / std::sqrt(var + 1.0e-5));
        for (int i = 0; i < n; ++i) {
            y[i] = (float) (((double) x[i] - mean) * inv) * w[i] + b[i];
        }
    }

    void append_position(int32_t token, const float *raw) {
        const int pos = (int) tokens_.size();
        encode_state(raw);
        tokens_.push_back(token);
        anchor_state_.assign(scratch_y_.begin(), scratch_y_.begin() + W_);
        const int32_t loc = local_index_for_embedding(token);
        locals_.push_back(loc);
        const int emb_idx = loc < V_ ? loc : V_;
        const float *word = embed_.data() + (size_t) emb_idx * E_;
        const size_t index = (size_t) pos % kSlots;
        if (index == readouts_.size()) {
            readouts_.emplace_back((size_t) W_);
            key_full_.emplace_back((size_t) K_);
            slot_key_.emplace_back((size_t) K_);
        }
        auto &kf = key_full_[index];
        auto &sk = slot_key_[index];
        past_.resize((size_t) K_);
        linear_into(address_w_.data(), anchor_state_.data(), nullptr, past_.data(), K_, W_);
        linear_into(word_address_w_.data(), word, nullptr, scratch_emb_.data(), K_, E_);
        linear_into(readout_w_.data(), anchor_state_.data(), nullptr, readouts_[index].data(), W_, W_);
        // key = self.key(cat(states, words)) with key.weight [K, W+E].
        for (int o = 0; o < K_; ++o) {
            const float *row = key_w_.data() + (size_t) o * (W_ + E_);
            float acc = 0.0f;
            for (int i = 0; i < W_; ++i) acc += row[i] * anchor_state_[(size_t) i];
            for (int i = 0; i < E_; ++i) acc += row[W_ + i] * word[i];
            kf[(size_t) o] = acc;
        }
        for (int d = 0; d < K_; ++d) sk[(size_t) d] = past_[(size_t) d] + scratch_emb_[(size_t) d];
        const float inv = inverse_l2(sk.data(), K_);
        for (int d = 0; d < K_; ++d) sk[(size_t) d] *= inv;
    }

    // Common suffix length ending at end_pos and at other_end (which is r-1),
    // capped at eight matching tokens. When step>0, end_pos includes tentative
    // proposal tokens already known before the draw.
    int match_score(int end_pos, int r, const std::vector<int32_t> &tentative) const {
        if (r <= 0) return 0;
        const int other_end = r - 1;
        const int n = (int) tokens_.size();
        int m = 0;
        while (m < 8) {
            const int a = end_pos - m;
            const int b = other_end - m;
            if (a < 0 || b < 0) break;
            const int32_t ta = a < n ? tokens_[(size_t) a] : tentative[(size_t) (a - n)];
            const int32_t tb = b < n ? tokens_[(size_t) b] : tentative[(size_t) (b - n)];
            if (ta != tb) break;
            ++m;
        }
        return m;
    }

    bool loaded_{false};
    bool mixed_features_{false};
    std::string source_path_;
    uint64_t source_bytes_{0};
    int32_t V_{0}, W_{0}, E_{0}, K_{0};
    std::vector<int32_t> vocab_ids_;
    std::unordered_map<int32_t, int32_t> slot_of_token_;

    std::vector<float> embed_, encode_w_, encode_b_, norm_w_, norm_b_;
    std::vector<float> cell_ih_, cell_hh_, cell_bih_, cell_bhh_;
    std::vector<float> post_w_, post_b_, output_w_, output_b_, key_w_, query_w_;
    std::vector<float> null_w_, null_b_, match_, distance_, horizon_;
    std::vector<float> address_w_, word_address_w_, readout_w_, reuse_w_, reuse_b_;
    std::vector<float> strength_, sharpness_, align_w_, align_b_;

    std::vector<float> scratch_x_, scratch_y_, scratch_h_, scratch_gi_, scratch_gh_;
    std::vector<float> scratch_raw_, scratch_fused_, scratch_qctx_, scratch_qcopy_;
    std::vector<float> scratch_emb_, scratch_hidden_, scratch_align_, scratch_context_, scratch_est_;

    std::vector<int32_t> tokens_;
    std::vector<int32_t> locals_;
    // Transition r reads the key at r-1. Retain that extra predecessor.
    static constexpr int kSlots = kLookback + 1;
    std::vector<float> anchor_state_, past_;
    std::vector<std::vector<float>> readouts_, key_full_, slot_key_;
    std::vector<float> prefill_feat_;
    bool prefill_ready_{false};
    std::mt19937 rng_{42};
    bool rng_ready_{false};
    uint32_t last_seed_{0};
};

} // namespace mca::llm
