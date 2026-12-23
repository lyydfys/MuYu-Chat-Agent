// Exercise the actual mobile proposal code, including the 64-candidate merge,
// request reset, rejected positions and two full turns of the history buffer.
#include "mca_v3_draft.hpp"
#include "prefix_reference.hpp"
#include <iostream>
#include <iomanip>
#include <map>

namespace {
using Draft = mca::llm::McaV3Draft;
using independent::need;
using independent::Array;

double compare(const Draft::Distribution &actual, independent::Prefix::Distribution full, int sampled) {
    std::sort(full.begin(), full.end(), [](const auto &a, const auto &b) {
        return a.second != b.second ? a.second > b.second : a.first < b.first;
    });
    if (full.size() > Draft::kShortlistSupport) full.resize(Draft::kShortlistSupport);
    double mass = 0;
    std::map<int, double> delta;
    for (auto &pair : full) mass += pair.second;
    need(std::isfinite(mass) && mass > 0., "reference mass");
    for (auto &pair : full) delta[pair.first] = pair.second / mass;
    double sum = 0.0;
    bool found = false;
    int previous = -1;
    for (const auto &candidate : actual) {
        need(candidate.id > previous && candidate.id < Draft::kTargetVocab &&
            std::isfinite(candidate.p) && candidate.p > 0.f, "invalid candidate");
        previous = candidate.id;
        sum += candidate.p;
        found |= candidate.id == sampled;
        delta[candidate.id] -= candidate.p;
    }
    need(found && std::abs(sum - 1.0) < 1.e-5 && actual.size() <= Draft::kShortlistSupport,
         "sampled token or proposal mass");
    double difference = 0;
    for (auto item : delta) difference += std::abs(item.second);
    need(difference < 0.00015, "reference mismatch");
    return difference;
}

struct Features {
    std::array<Array, Draft::kLayers> data;
    Draft::Taps taps;
    explicit Features(std::mt19937 &rng) {
        for (int i = 0; i < Draft::kLayers; ++i) {
            data[i].resize((Draft::kBlock + 1) * Draft::kHidden);
            for (float &v : data[i]) v = (int(rng() % 10001) - 5000) * 0.0002f;
            taps[i] = data[i].data();
        }
    }
    Array row(int pos) const {
        Array x;
        for (const auto &layer : data) {
            auto begin = layer.begin() + pos * Draft::kHidden;
            x.insert(x.end(), begin, begin + Draft::kHidden);
        }
        return x;
    }
};

void run(const char *path, bool mixed, int steps, const char *out) {
    need(steps > 0 && steps <= 2048 && !std::ifstream(out).good(), "bad step count or existing output");
    Draft model;
    std::string error;
    if (!model.load(path, &error)) throw std::runtime_error(error);
    independent::Prefix reference(path, true);
    need(model.mixed_features() == mixed && reference.mixed_features() == mixed, "feature contract");
    if (mixed) {
        bool rejected = false;
        try { independent::Prefix legacy(path); }
        catch (const std::exception &) { rejected = true; }
        need(rejected, "legacy reader accepted mixed features");
    }
    std::ofstream file(out, std::ios::binary);
    need(file.good(), "write output");
    double max_l1 = 0.0;
    int distributions = 0;
    std::vector<int32_t> tokens;
    std::vector<Draft::Distribution> q;
    for (int trial = 0; trial < 2; ++trial) {
        model.begin_request();
        reference.reset();
        std::mt19937 rng(53);
        Features first(rng);
        int pending = 13;
        int count = 1;
        need(!model.propose(pending, 5, 42, tokens, q), "stale prefill");
        model.capture_prefill(first.taps, 2);
        reference.append(first.row(2), pending);
        for (int i = 0; i < steps; ++i) {
            const int width = 1 + (i % 5);
            need(model.propose(pending, width, 42, tokens, q), "propose failed");
            need(model.tokens_committed() == count && int(q.size()) == width && int(tokens.size()) == width,
                 "prefix or proposal count");
            for (int k = 0; k < width; ++k) {
                auto distribution = reference.step(k == 0 ? pending : tokens[k - 1], 0.6f);
                max_l1 = std::max(max_l1, compare(q[k], std::move(distribution), tokens[k]));
                file.write(reinterpret_cast<const char *>(&tokens[k]), 4);
                int length = int(q[k].size());
                file.write(reinterpret_cast<const char *>(&length), 4);
                for (const auto &c : q[k]) {
                    file.write(reinterpret_cast<const char *>(&c.id), 4);
                    file.write(reinterpret_cast<const char *>(&c.p), 4);
                }
                ++distributions;
            }
            const int accepted = (i / 5) % (width + 1);
            Features next(rng);
            pending = (i % 4) ? 248301 : int(rng() % 64);
            tokens.resize(accepted);
            tokens.push_back(pending);
            need(model.commit_verified(accepted, tokens, next.taps), "commit");
            for (int j = 0; j <= accepted; ++j) reference.append(next.row(j), tokens[j]);
            count += accepted + 1;
            need(model.tokens_committed() == count, "history length");
            need(!model.propose((pending + 1) % Draft::kTargetVocab, 1, 42, tokens, q), "misaligned anchor");
        }
        std::cout << "trial=" << trial << " committed=" << count << "\n";
    }
    file.close();
    need(file.good(), "result write failed");
    std::cout << "mixed=" << mixed << " distributions=" << distributions
              << " max_l1=" << std::setprecision(10) << max_l1 << "\n";
}
}

int main(int argc, char **argv) {
    if (argc != 5) return 2;
    try {
        run(argv[1], std::stoi(argv[2]) != 0, std::stoi(argv[3]), argv[4]);
        return 0;
    } catch (const std::exception &e) {
        std::cerr << e.what() << "\n";
        return 1;
    }
}
