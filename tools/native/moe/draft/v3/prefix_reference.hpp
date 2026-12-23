#pragma once
// CPU reference for MCA PrefixGRU. State is scoped to one generated answer.
#include "renewal_reference_wide.hpp"
#include <deque>
#include <utility>

namespace independent {

#ifndef MCA_PREFIX_POWER
#define MCA_PREFIX_POWER 1.0f
#endif
#ifndef MCA_PREFIX_POWERS
#define MCA_PREFIX_POWERS { MCA_PREFIX_POWER, MCA_PREFIX_POWER, MCA_PREFIX_POWER, MCA_PREFIX_POWER, MCA_PREFIX_POWER }
#endif

class Prefix {
public:
    static constexpr int lookback = 384, overlap = 8, width = 5;
    static constexpr int vocab = Renewal::vocab, features = Renewal::features;
    using Distribution = std::vector<std::pair<int32_t, float>>;

    inline static constexpr float calibration[] = MCA_PREFIX_POWERS;
    static_assert(sizeof(calibration) / sizeof(float) == width, "five powers required");

    bool mixed_features() const { return mixed; }

    explicit Prefix(const char *file, bool allow_mixed = false) {
        for (float value : calibration) {
            need(std::isfinite(value) && value > 0.f, "invalid calibration power");
        }
        std::ifstream stream(file, std::ios::binary);
        char tag[8];
        int32_t header[6];
        need(bool(stream.read(tag, 8)), "missing version");
        mixed = allow_mixed && std::memcmp(tag, "MCAPFX03", 8) == 0;
        induction = mixed || std::memcmp(tag, "MCAPFX02", 8) == 0;
        need(induction || std::memcmp(tag, "MCAPFX01", 8) == 0, "wrong prefix draft version");
        need(bool(stream.read(reinterpret_cast<char *>(header), sizeof(header))),
             "truncated header");
        rows = header[0];
        dim = header[1];
        emb = header[2];
        key_size = header[3];
        need(rows >= 32 && rows <= 65536 && dim >= 32 && dim <= 768 &&
             emb >= 8 && emb <= 512 && key_size >= 8 && key_size <= 256 &&
             header[4] == vocab && header[5] == features, "invalid prefix draft shape");
        local.assign(vocab, -1);
        global.resize(rows);
        need(bool(stream.read(reinterpret_cast<char *>(global.data()), rows * 4)), "truncated IDs");
        for (int i = 0; i < rows; ++i) {
            int token = global[i];
            need(token >= 0 && token < vocab && (!i || token > global[i - 1]), "invalid prefix ID");
            local[token] = i;
        }
        auto read = [&](size_t n) {
            Array a(n);
            need(bool(stream.read(reinterpret_cast<char *>(a.data()), n * 4)), "truncated tensor");
            for (float v : a) need(std::isfinite(v) && std::abs(v) < 1.e4f, "invalid weight");
            return a;
        };
        words = read((rows + 1) * emb);
        ctx = read(dim * features);
        bias = read(dim);
        norm_w = read(dim);
        norm_b = read(dim);
        iw = read(3 * dim * emb);
        hw = read(3 * dim * dim);
        ib = read(3 * dim);
        hb = read(3 * dim);
        post_w = read(dim);
        post_b = read(dim);
        head = read(rows * dim);
        head_bias = read(rows);
        key = read(key_size * (dim + emb));
        query = read(key_size * dim);
        gate = read(dim);
        gate_b = read(1);
        match = read(overlap + 1);
        distance = read(10);
        horizon = read(width);
        if (induction) {
            address = read(dim * key_size);
            word_address = read(emb * key_size);
            readout = read(dim * dim);
            reuse = read(dim);
            reuse_bias = read(1);
            strength = read(width);
            sharpness = read(1);
            align = read(dim * dim);
            align_bias = read(dim);
        }
        need(stream.peek() == EOF && !stream.bad(), "trailing weights");
    }

    void reset() {
        memory.clear();
        state.clear();
        tentative.clear();
    }

    void append(Array x, int token) {
        need(x.size() == features, "invalid prefix feature count");
        const Array input = word(token);
        for (int layer = 0; layer < 5; ++layer) {
            float *tap = x.data() + layer * 2048;
            double norm = 0;
            for (int i = 0; i < 2048; ++i) norm += double(tap[i]) * tap[i];
            need(std::isfinite(norm) && norm > 1.e-12, "bad tap");
            const float scale = float(std::sqrt(2048. / norm));
            for (int i = 0; i < 2048; ++i) tap[i] *= scale;
        }
        state = normalize(dense(x, ctx, bias), norm_w, norm_b);
        for (auto &v : state) v = std::tanh(v);
        Array encoded = state;
        encoded.insert(encoded.end(), input.begin(), input.end());
        Entry entry{token, dense(encoded, key, Array(key_size)), {}, {}};
        if (induction) {
            entry.address = make_address(state, input);
            entry.value = dense(state, readout, Array(dim));
        }
        memory.push_back(std::move(entry));
        if (memory.size() > lookback + overlap) memory.pop_front();
        tentative.clear();
    }

    Distribution step(int anchor, float temperature) {
        need(!memory.empty() && tentative.size() < width && temperature > 0 &&
             std::isfinite(temperature), "bad rollout");
        if (tentative.empty()) need(memory.back().token == anchor, "origin token mismatch");
        else need(anchor >= 0 && anchor < vocab, "invalid proposed token");
        const int step = int(tentative.size());
        tentative.push_back(anchor);
        gru(state, dense(word(anchor), iw, ib), dense(state, hw, hb));
        Array hidden = normalize(state, post_w, post_b);
        const int n = int(memory.size());
        const int first = std::max(0, n - lookback);
        Array prior(n);
        if (induction) retrieve(hidden, prior, first, anchor, step);
        Array q = dense(hidden, query, Array(key_size));
        Array logits = dense(hidden, head, head_bias);
        for (float &v : logits) v /= temperature;
        probabilities(logits);

        Array scores;
        for (int r = first; r < n; ++r) {
            int matched = 0;
            for (; matched < overlap && r > matched; ++matched) {
                const int i = step - matched;
                const int token = i >= 0 ? tentative[i] : memory[n - 1 + i].token;
                if (token != memory[r - 1 - matched].token) break;
            }
            const int bucket = int(std::log2(double(n - r)));
            scores.push_back(dot(q.data(), memory[r].key.data(), key_size) / std::sqrt(float(key_size)) +
                             match[matched] + distance[bucket] + prior[r]);
        }
        scores.push_back(dot(hidden.data(), gate.data(), dim) + gate_b[0] + horizon[step]);
        probabilities(scores);
        Distribution result;
        result.reserve(rows + n);
        for (int i = 0; i < rows; ++i) result.emplace_back(global[i], logits[i] * scores.back());
        for (int r = first; r < n; ++r) {
            const int token = memory[r].token;
            const float weight = scores[r - first];
            if (local[token] >= 0) {
                result[local[token]].second += weight;
                continue;
            }
            auto found = std::find_if(result.begin() + rows, result.end(),
                                      [token](const auto &entry) { return entry.first == token; });
            if (found == result.end()) result.emplace_back(token, weight);
            else found->second += weight;
        }
        if (calibration[step] != 1.0f) {
            double total = 0.0;
            for (auto & entry : result) {
                need(std::isfinite(entry.second) && entry.second >= 0.0f, "invalid prefix probability");
                entry.second = std::pow(entry.second, calibration[step]);
                total += entry.second;
            }
            need(std::isfinite(total) && total > 0.0, "invalid calibrated prefix mass");
            for (auto & entry : result) entry.second = float(entry.second / total);
        }
        return result;
    }

private:
    static void probabilities(Array &logits) {
        const float peak = *std::max_element(logits.begin(), logits.end());
        double mass = 0.;
        for (auto &v : logits) {
            v = std::exp(v - peak);
            mass += v;
        }
        need(std::isfinite(mass) && mass > 0, "invalid prefix mass");
        for (auto &v : logits) v = float(v / mass);
    }
    Array word(int token) const {
        need(token >= 0 && token < vocab, "prefix ID outside vocabulary");
        auto p = words.begin() + (local[token] < 0 ? rows : local[token]) * emb;
        return Array(p, p + emb);
    }

    Array make_address(const Array &source, const Array &input) const {
        auto result = dense(source, address, Array(key_size));
        auto token = dense(input, word_address, Array(key_size));
        double norm = 0;
        for (int i = 0; i < key_size; ++i) {
            result[i] += token[i];
            norm += double(result[i]) * result[i];
        }
        const float scale = float(1. / std::max(1.e-12, std::sqrt(norm)));
        for (auto &v : result) v *= scale;
        return result;
    }

    void retrieve(Array &hidden, Array &prior, int first, int anchor, int step) {
        const auto origin = step ? make_address(estimate, word(anchor)) : memory.back().address;
        // Predict the next address from the unmodified decoder representation.
        estimate = dense(hidden, align, align_bias);
        const float factor = std::exp(std::clamp(sharpness[0], 0.f, 4.f));
        const int begin = std::max(1, first);
        Array scores{0.f};
        for (int r = begin; r < int(memory.size()); ++r) {
            const float cosine = dot(origin.data(), memory[r - 1].address.data(), key_size);
            scores.push_back(factor * (cosine - .5f));
            prior[r] = strength[step] * cosine;
        }
        probabilities(scores);
        const float gate = 1.f / (1.f + std::exp(-dot(hidden.data(), reuse.data(), dim) - reuse_bias[0]));
        Array context(dim);
        for (int r = begin; r < int(memory.size()); ++r) {
            for (int d = 0; d < dim; ++d) context[d] += scores[1 + r - begin] * memory[r].value[d];
        }
        for (int d = 0; d < dim; ++d) hidden[d] += gate * context[d];
    }

    bool induction = false;
    bool mixed = false;
    Array address, word_address, readout, reuse, reuse_bias, strength;
    Array sharpness, align, align_bias, estimate;
    struct Entry { int32_t token; Array key, address, value; };
    std::deque<Entry> memory;
    std::vector<int32_t> global, local, tentative;
    int rows, dim, emb, key_size;
    Array words, ctx, bias, norm_w, norm_b, iw, hw, ib, hb, post_w, post_b;
    Array head, head_bias, key, query, gate, gate_b, match, distance, horizon, state;
};
} // namespace independent
