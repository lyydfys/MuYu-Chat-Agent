#include "../../main/cpp/mca/llm/moe_draft_reranker.hpp"
#include <string>

using Rank = mca::llm::DraftReranker;

int main() {
    Rank scorer;
    std::string value(Rank::encoded_bytes, '0');
    value.replace(0, 4, "R01/");
    // Same fixture as test_reranker.py, including the signed Q12 bias.
    value.replace(4 + 12*4, 4, "1000");
    value.replace(4 + 256*4, 4, "fc00");
    value.replace(4 + 272*4, 4, "1400");
    if (!scorer.load(value.data(), value.size())) return 1;
    std::vector<int32_t> history{1, 2, 3, 4, 7, 3, 4, 7};
    const std::vector<int32_t> draft{3, 4};
    Rank::Scores scores, ids, out;
    for (int i = 0; i < Rank::candidates; ++i) {
        ids[i] = float(i);
        scores[i] = float(5+i);
    }
    if (!scorer.apply(history, 2, draft, ids.data(), scores.data(), 16, out)) return 2;
    if (std::abs(out[7] - (12. + 1.5 * std::tanh(1.25 * std::tanh(.75) / 1.5))) > 1.e-5 ||
        std::abs(out[8] - (13. + 1.5 * std::tanh(1.25 * std::tanh(-.25) / 1.5))) > 1.e-5) return 3;
    history.insert(history.begin(), 2060, 9999);
    if (!scorer.apply(history, 2, draft, ids.data(), scores.data(), 16, out)) return 4;
    if (scorer.apply(history, 2, {3, 4, 7}, ids.data(), scores.data(), 16, out)) return 5;
    if (scorer.apply(history, 2, draft, ids.data(), scores.data(), 15, out)) return 6;
    ids[0] = 248320.f;
    if (scorer.apply(history, 2, draft, ids.data(), scores.data(), 16, out)) return 7;
    if (scorer.load(value.data(), value.size() - 1) || scorer.ready()) return 8;
    value.back() = 'x';
    if (scorer.load(value.data(), value.size()) || scorer.ready()) return 9;
    value.back() = '0';
    ids[0] = 0;
    value.replace(0, 4, "R02/");
    if (!scorer.load(value.data(), value.size()) || scorer.positions() != 5) return 10;
    if (!scorer.apply(history, 2, {3, 4, 7, 3}, ids.data(), scores.data(), 16, out)) return 11;
    if (scorer.apply(history, 2, {3, 4, 7, 3, 4}, ids.data(), scores.data(), 16, out)) return 12;
    value.replace(0, 4, "R03/");
    if (scorer.load(value.data(), value.size()) || scorer.positions()) return 13;
    value.replace(0, 4, "R01/");
    if (!scorer.load(value.data(), value.size()) || scorer.positions() != 3) return 14;
    return 0;
}
