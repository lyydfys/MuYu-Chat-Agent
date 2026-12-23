#pragma once

#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <vector>

namespace mca::llm {

// Versioned residual network carried by the draft GGUF. The target sampler
// never sees these weights. Only use the history preceding the draw of x_i.
class DraftReranker {
public:
    static constexpr int candidates = 16;
    static constexpr int features = 16;
    static constexpr int hidden = 16;
    static constexpr int context = 1024;
    static constexpr int parameters = (features + 1) * hidden + hidden;
    static constexpr int encoded_bytes = 4 + parameters * 4;
    static constexpr const char *key = "mca.draft.reranker";
    using Scores = std::array<float, candidates>;
    using Inputs = std::array<std::array<float, features>, candidates>;

    bool load(const char *encoded, int bytes) {
        ready_ = false;
        if (!encoded || bytes != encoded_bytes) return false;
        if (!std::memcmp(encoded, "R01/", 4)) positions_ = 3;
        else if (!std::memcmp(encoded, "R02/", 4)) positions_ = 5;
        else return false;
        for (int j = 0; j < parameters; ++j) {
            int value = 0;
            for (int i = 0; i < 4; ++i) {
                const char c = encoded[4 + 4 * j + i];
                if (c >= '0' && c <= '9') value = value * 16 + c - '0';
                else if (c >= 'a' && c <= 'f') value = value * 16 + c - 'a' + 10;
                else return false;
            }
            weights_[j] = float(value >= 32768 ? value - 65536 : value) / 4096.f;
        }
        ready_ = true;
        return true;
    }

    bool ready() const { return ready_; }
    unsigned positions() const { return ready_ ? positions_ : 0; }

    static Inputs inputs(const int32_t *prefix, int length, const float *ids,
                         const float *scores, int step) {
        Inputs x{};
        const float top = *std::max_element(scores, scores + candidates);
        float sum = 0;
        for (int j = 0; j < candidates; ++j) sum += std::exp((scores[j] - top) / .6f);
        for (int j = 0; j < candidates; ++j) {
            const auto id = static_cast<int32_t>(ids[j]);
            int nearest = context + 1, frequency = 0, near = 0, best = 0, votes = 0;
            for (int i = length - 1; i >= 0; --i) {
                if (prefix[i] != id) continue;
                ++frequency;
                if (length - i <= 64) ++near;
                nearest = std::min(nearest, length - i);
                int match = 0;
                while (match < i && match < 16 && prefix[i - 1 - match] == prefix[length - 1 - match]) ++match;
                if (match > best) {
                    best = match;
                    votes = 1;
                } else if (match == best && best > 0) {
                    ++votes;
                }
            }
            int rank = 0;
            for (int k = 0; k < candidates; ++k) rank += scores[k] > scores[j];
            const float gap = std::max(-8.f, scores[j] - top);
            x[j] = {
                gap / 4.f, (std::clamp(scores[j], 5.f, 35.f) - 15.f) / 10.f,
                rank / 15.f, 1.f / sum, step * .5f, float(near > 0),
                float(nearest == 1), float(nearest <= 8), float(frequency > 0),
                std::min(near, 8) / 8.f, std::min(frequency, 32) / 32.f,
                float(best >= 1), float(best >= 3), float(best >= 6),
                best / 16.f, std::min(votes, 4) / 4.f
            };
        }
        return x;
    }

    bool apply(const std::vector<int32_t> &history, int32_t last, const std::vector<int32_t> &draft,
               const float *ids, const float *scores, int k, Scores &out) const {
        if (!ready_ || k != candidates || draft.size() >= positions_) return false;
        for (int i = 0; i < k; ++i) {
            if (!std::isfinite(ids[i]) || ids[i] < 0 || ids[i] >= 248320 ||
                ids[i] != std::floor(ids[i]) || !std::isfinite(scores[i])) return false;
        }
        const int step = static_cast<int>(draft.size());
        const int n = static_cast<int>(std::min<size_t>(history.size(), context - 1 - step));
        std::array<int32_t, context> prefix;
        std::copy(history.end() - n, history.end(), prefix.begin());
        prefix[n] = last;
        std::copy(draft.begin(), draft.end(), prefix.begin() + n + 1);
        const Inputs x = inputs(prefix.data(), n + 1 + step, ids, scores, step);
        for (int j = 0; j < candidates; ++j) {
            float delta = 0;
            for (int h = 0; h < hidden; ++h) {
                float s = weights_[hidden * features + h];
                for (int i = 0; i < features; ++i) s += x[j][i] * weights_[h * features + i];
                delta += weights_[hidden * (features + 1) + h] * std::tanh(s);
            }
            out[j] = scores[j] + 1.5f * std::tanh(delta / 1.5f);
        }
        return true;
    }

private:
    bool ready_ = false;
    unsigned positions_ = 0;
    std::array<float, parameters> weights_{};
};

} // namespace mca::llm
