#include "dense_penalties.hpp"
#include <cassert>
#include <cstdio>
#include <cstring>
#include <algorithm>
#include <chrono>
#include <random>
#include <unordered_map>
#include <vector>

struct Row { int id; float logit, p; };
using Counts = std::unordered_map<int, int>;

static void visit(std::vector<Row> &rows, int vocab, const Counts &counts, bool fast) {
    auto apply = [&](size_t i, int n) {
        auto &v = rows[i].logit;
        if (v <= 0) v *= 1.05f;
        else v /= 1.05f;
        v -= n * 0.125f + 0.25f;
    };
    if (fast && mcaq::apply_dense_penalties(rows.data(), rows.size(), vocab, counts, apply)) return;
    for (size_t i = 0; i < rows.size(); ++i) {
        auto it = counts.find(rows[i].id);
        if (it != counts.end()) apply(i, it->second);
    }
}

int main() {
    std::mt19937 rng(41);
    int cases = 0;
    for (int n : {0, 1, 30, 255, 1000, 248320}) {
        for (int kind = 0; kind < 8; ++kind) {
            std::vector<Row> a;
            Counts counts;
            for (int i = 0; i < n; ++i) {
                a.push_back({i, (int(rng() % 1000) - 500) * 0.1f, 0.25f});
                if (i % 17 == 0 || kind == 7) counts[i] = (i%8) + 1;
            }
            counts[-1] = 2;
            counts[n] = 3;
            if (n) {
                if (kind == 1) std::shuffle(a.begin(), a.end(), rng);
                if (kind == 2) a.back().id = -1;
                if (kind == 3) a[n/2].id = 0;
                if (kind == 4) a.back().id = n;
                if (kind == 5) a.resize(n/2);
                if (kind == 6) a[0].logit = -0.f;
            }
            auto b = a;
            visit(a,n,counts,false);
            visit(b,n,counts,true);
            assert(a.empty() || std::memcmp(a.data(), b.data(), a.size() * sizeof(Row)) == 0);
            ++cases;
        }
    }
    std::printf("exact comparisons %d\n", cases);
    std::vector<Row> a(248320);
    Counts counts;
    for (int i=0;i<248320;++i) a[i] = {i, 2.0f, 0.0f};
    for (int i=0;i<64;++i) counts[int(rng()%248320)]++;
    for (int r=0;r<6;++r) {
        bool fast = r%2;
        auto begin=std::chrono::steady_clock::now();
        for (int i=0;i<40;++i) visit(a,248320,counts,fast);
        auto us=std::chrono::duration_cast<std::chrono::microseconds>(std::chrono::steady_clock::now()-begin);
        std::printf("dense=%d us/row %.1f checksum %.5f\n",int(fast),us.count()/40.,a[counts.begin()->first].logit);
    }
}
