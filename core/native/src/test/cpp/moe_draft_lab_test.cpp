#include "../../main/cpp/mca/llm/moe_draft_history.hpp"
#include "../../main/cpp/mca/llm/moe_draft_horizon.hpp"
#include "../../main/cpp/mca/llm/moe_draft_selector.hpp"
#include "../../main/cpp/mca/llm/moe_draft_recall.hpp"

#include <cstdlib>
#include <iostream>
#include <limits>
#include <numeric>

namespace {
using History = mca::llm::DraftHistory;
using Selector = mca::llm::DraftSelector;
using Tokens = std::vector<int32_t>;

void require(bool ok, const char *message) {
    if (ok) return;
    std::cerr << message << '\n';
    std::exit(1);
}

void test_horizon() {
    using Horizon = mca::llm::DraftHorizon;
    Horizon policy;
    float certain[16] = {1.f};
    float uncertain[16];
    for (auto &q : uncertain) q = .0625f;
    require(Horizon::conditional(0) == 0 && Horizon::conditional(.99) > Horizon::conditional(.2),
            "conditional acceptance is monotone");
    policy.start();
    for (int i = 0; i < 3; ++i) policy.drawn(.99);
    require(!policy.stop(3, 7, certain, 16), "preserve confident continuation");
    policy.start();
    for (int i = 0; i < 3; ++i) policy.drawn(.05);
    require(!policy.stop(2, 7, uncertain, 16) && !policy.stop(3, 4, uncertain, 16),
            "preserve graph bounds");
    require(policy.stop(3, 7, uncertain, 16), "stop before requesting the next random draw");
    uncertain[0] = std::numeric_limits<float>::quiet_NaN();
    require(!policy.stop(3, 7, uncertain, 16), "malformed probabilities cannot choose a shorter draft");
    policy.reset();
    require(!policy.stop(3, 7, certain, 16), "clear request history");
}

Tokens suffix(int n) {
    Tokens tokens(n);
    std::iota(tokens.begin(), tokens.end(), 1);
    return tokens;
}

Tokens repeat(int n, int width, int copies, bool rival) {
    const auto sequence = suffix(n);
    Tokens history;
    for (int i = 0; i < copies; ++i) {
        history.insert(history.end(), sequence.begin(), sequence.end());
        for (int k = 0; k < width; ++k) history.push_back(100 + k + (rival && i == 0 ? 40 : 0));
    }
    history.insert(history.end(), sequence.begin(), sequence.end() - 1);
    return history;
}

void test_history() {
    for (int width = 1; width <= 7; ++width) {
        History h;
        Tokens out;
        const int long_match = width + 8;
        const int short_match = width + 4;
        const auto committed = repeat(long_match, width, 1, false);
        const auto frozen = committed;
        require(!h.propose(committed, long_match, width, 200, out), "missing request start");
        h.begin(long_match + width);
        require(!h.propose(committed, long_match, width, 200, out), "copied from prompt");
        h.begin(0);
        require(!h.propose(committed, long_match - 1, width, 200, out), "pending mismatch");
        require(!h.propose(committed, long_match, width, 99, out), "invalid copied token");
        require(!h.propose(repeat(short_match, width, 1, false), short_match, width, 200, out),
                "short ambiguous match");
        require(!h.propose(repeat(long_match, width, 2, true), long_match, width, 200, out),
                "conflicting continuation");
        require(h.propose(committed, long_match, width, 200, out), "long match");
        require(committed == frozen && int(out.size()) == width, "mutated history or wrong width");
        for (int k = 0; k < width; ++k) require(out[k] == 100 + k, "wrong continuation");
        require(h.accept(0) && !h.accept(0), "accept called twice");
        out.clear();
        require(!h.propose(committed, long_match, width, 200, out), "missing rejection cooldown");
        h.begin(0);
        require(h.propose(repeat(short_match, width, 2, false), short_match, width, 200, out),
                "unanimous repeated match");
        require(h.accept(width), "missing full acceptance");
        out.clear();
        Tokens distant = committed;
        distant.insert(distant.begin() + long_match + width, History::window, 199);
        require(!h.propose(distant, long_match, width, 200, out), "out of history window");
        require(!h.propose(committed, long_match, 8, 200, out), "oversize width");
        require(!h.propose(committed, long_match, 0, 200, out), "zero width");
    }
}

void test_selector() {
    constexpr int vocab = 248320;
    constexpr int count = Selector::candidates;
    std::array<int32_t, count> mapping{}, ids{};
    Selector::Scores unary{}, scores{};
    Selector::Vector gate{};
    for (int i = 0; i < count; ++i) {
        mapping[i] = 200003 + i * 101;
        ids[i] = (7 * i) % count;
        unary[i] = float(i / 2);
    }
    for (int j = 0; j < Selector::rank; ++j) gate[j] = float(j % 13 - 5) / 64;
    std::array<float, Selector::row_size + 1> row{};
    row.back() = 99.f;
    require(Selector::pack(row.data(), ids.data(), unary.data(), gate.data(), mapping.data(), mapping.size()),
            "packing failed");
    require(row.back() == 99.f, "row overflow");
    auto weight = [](bool prev, int32_t id, int j) {
        return float((id + j * (prev ? 3 : 7)) % 19 - 9) / 16;
    };
    int reads = 0;
    auto read = [&](bool prev, int32_t id, Selector::Vector &values) {
        require(id >= 0 && id < vocab, "read invalid ID");
        for (int j = 0; j < Selector::rank; ++j) values[j] = weight(prev, id, j);
        ++reads;
    };
    // Compare every predecessor and the global anchor to a dense reference.
    for (int p = -1; p < count; ++p) {
        int prev = p < 0 ? vocab - 1 : mapping[p];
        for (float cap : {0.f, 6.f}) {
            reads = 0;
            require(Selector::score(row.data(), prev, vocab, cap, read, scores), "missing conditional scores");
            require(reads == count + 1, "materialized unselected rows");
            for (int k = 0; k < count; ++k) {
                const int target = mapping[ids[k]];
                require(row[k] == float(target), "inexact global ID");
                double value = unary[k];
                for (int j = 0; j < Selector::rank; ++j) {
                    value += weight(true, prev, j) * gate[j] * weight(false, target, j);
                }
                if (cap) value = cap * std::tanh(value / cap);
                require(std::abs(scores[k] - value) < 1.e-5, "score differs from dense reference");
            }
        }
    }
    for (float invalid : {-1.f, 1.5f, float(vocab), std::numeric_limits<float>::quiet_NaN()}) {
        row[0] = invalid;
        require(!Selector::score(row.data(), 2, vocab, 0.f, read, scores), "bad candidate ID");
    }
    row[0] = 2.f;
    require(!Selector::score(row.data(), vocab, vocab, 0.f, read, scores), "bad anchor");
    row[count] = std::numeric_limits<float>::infinity();
    require(!Selector::score(row.data(), 1, vocab, 0.f, read, scores), "bad unary");
    ids[0] = count;
    require(!Selector::pack(row.data(), ids.data(), unary.data(), gate.data(), mapping.data(), mapping.size()),
            "out-of-range shortlist ID");
}

void test_recall() {
    using Recall = mca::llm::DraftRecall;
    std::array<float, Recall::row_size> row{};
    std::vector<int32_t> map(Recall::shortlist);
    std::iota(map.begin(), map.end(), 200000);
    Recall::Vector pred{};
    Recall::Selection selected;
    for (int i = 0; i < Recall::count; ++i) {
        row[i] = float((i * 7) % Recall::count);
        row[Recall::count + i] = -float(i) * .01f;
    }
    pred[0] = 2;
    row[2 * Recall::count] = .5f;
    auto decode = [](int id, Recall::Vector &v) {
        v.fill(0);
        v[0] = id == 57 ? 4.f : 0.f;
    };
    require(Recall::select(row.data(), map.data(), pred, 0.f, decode, selected), "wide selection");
    require(selected.ids[0] == 200057 && selected.unary[0] < -.6f, "missed a late conditional winner");
    require(selected.ids[1] == 200000, "lost first unary runner-up");
    pred[0] = 0;
    require(Recall::select(row.data(), map.data(), pred, 6.f, decode, selected) &&
            selected.ids[0] == 200000 && selected.scores[0] == 0.f, "predecessor must affect recall");
    std::fill_n(row.data() + Recall::count, Recall::count, 1.f);
    require(Recall::select(row.data(), map.data(), pred, 0.f, decode, selected), "tied scores");
    for (int i = 0; i < Recall::keep; ++i) require(selected.ids[i] == 200000 + i, "tie order");
    row[1] = row[0];
    require(!Recall::select(row.data(), map.data(), pred, 0.f, decode, selected), "duplicate local ID");
    row[1] = .5f;
    require(!Recall::select(row.data(), map.data(), pred, 0.f, decode, selected), "fractional local ID");
    row[1] = 7;
    row.back() = std::numeric_limits<float>::quiet_NaN();
    require(!Recall::select(row.data(), map.data(), pred, 0.f, decode, selected), "nonfinite gate");
}
} // namespace

int main() {
    test_horizon();
    test_history();
    test_selector();
    test_recall();
    return 0;
}
