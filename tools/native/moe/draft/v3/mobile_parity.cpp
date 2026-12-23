// Host verification / timing CLI for mca::v3::PrefixModel and Context.
//
//   mobile_parity info MODEL
//   mobile_parity validate MODEL              (exit 0 valid, 1 rejected)
//   mobile_parity parity MODEL FIXTURE RESULT
//   mobile_parity selftest MODEL FIXTURE [OUT_JSON]
//   mobile_parity bench MODEL [--rounds N] [--warmup N] [--width W] [--json OUT]
//
// Fixture "MCAMOBF1": int32 tasks; per task: int32 n_tokens, int32 width,
// int32 n_origins, int32 tokens[n], int32 origins[n_origins],
// float32 features[n][10240].  Origins are ascending and satisfy
// 0 <= origin <= n-1-width, so every one of the `width` predictions exists in
// the full-forward Python reference (no end-of-sequence clamping).
//
// Result "MCAMOBR1": int32 tasks; per task: int32 width, int32 n_origins;
// then for every origin (ascending), for every step: int32 length, then
// length * {int32 global_id, float32 q}.  Candidate order is the API order:
// shortlist rows first (vocab_ids order), then OOV copy entries.
#include "mobile_reference.hpp"

#include <chrono>
#include <cstdio>
#include <functional>
#include <iomanip>
#include <iostream>
#include <numeric>
#include <sstream>

namespace {

using namespace mca::v3;

struct FixtureTask {
    int32_t n = 0;
    int32_t width = 0;
    std::vector<int32_t> tokens;
    std::vector<int32_t> origins;
    std::vector<float> features;
};

struct Bytes {
    std::vector<uint8_t> data;
    size_t cursor = 0;

    explicit Bytes(const std::string& path) {
        std::ifstream stream(path, std::ios::binary | std::ios::ate);
        if (!stream) fail("cannot open file: " + path);
        const std::streamoff end = stream.tellg();
        if (end < 0 || uint64_t(end) > (uint64_t(1) << 31)) fail("invalid file size: " + path);
        stream.seekg(0, std::ios::beg);
        data.resize(static_cast<size_t>(end));
        if (!data.empty() &&
            !stream.read(reinterpret_cast<char*>(data.data()), static_cast<std::streamsize>(data.size()))) {
            fail("cannot read file: " + path);
        }
    }
    void take(void* out, size_t count, const std::string& what) {
        if (count > data.size() - cursor) fail("truncated " + what);
        std::memcpy(out, data.data() + cursor, count);
        cursor += count;
    }
    int32_t i32(const std::string& what) {
        int32_t value = 0;
        take(&value, 4, what);
        return value;
    }
    void finish(const std::string& what) {
        if (cursor != data.size()) fail("trailing bytes in " + what);
    }
};

std::vector<FixtureTask> read_fixture(const std::string& path) {
    Bytes bytes(path);
    char magic[8];
    bytes.take(magic, 8, "fixture magic");
    if (std::memcmp(magic, "MCAMOBF1", 8) != 0) fail("bad fixture magic (expected MCAMOBF1)");
    const int32_t tasks = bytes.i32("task count");
    if (tasks < 1 || tasks > 64) fail("invalid fixture task count");
    std::vector<FixtureTask> result;
    result.reserve(size_t(tasks));
    for (int t = 0; t < tasks; ++t) {
        FixtureTask task;
        task.n = bytes.i32("task n_tokens");
        task.width = bytes.i32("task width");
        const int32_t n_origins = bytes.i32("task origin count");
        if (task.n < 2 || task.n > 512) fail("fixture n_tokens outside [2,512]");
        if (task.width < 1 || task.width > kBlock) fail("fixture width outside [1,5]");
        if (n_origins < 1 || n_origins > task.n - 1) fail("fixture origin count outside [1,n-1]");
        task.tokens.resize(size_t(task.n));
        bytes.take(task.tokens.data(), size_t(task.n) * 4, "fixture tokens");
        for (int32_t token : task.tokens) {
            if (token < 0 || token >= kVocab) fail("fixture token outside vocabulary");
        }
        task.origins.resize(size_t(n_origins));
        bytes.take(task.origins.data(), size_t(n_origins) * 4, "fixture origins");
        for (int32_t i = 0; i < n_origins; ++i) {
            const int32_t origin = task.origins[size_t(i)];
            if (origin < 0 || origin > task.n - 1 - task.width) {
                fail("fixture origin outside [0,n-1-width]");
            }
            if (i > 0 && origin <= task.origins[size_t(i - 1)]) {
                fail("fixture origins must be strictly ascending");
            }
        }
        task.features.resize(size_t(task.n) * size_t(kFeatures));
        bytes.take(task.features.data(), task.features.size() * 4, "fixture features");
        for (float value : task.features) {
            if (!std::isfinite(value)) fail("fixture contains a non-finite feature");
        }
        result.push_back(std::move(task));
    }
    bytes.finish("fixture");
    return result;
}

void write_i32(std::ofstream& out, int32_t value) {
    out.write(reinterpret_cast<const char*>(&value), 4);
    if (!out.good()) fail("result write failed");
}

void write_f32(std::ofstream& out, float value) {
    out.write(reinterpret_cast<const char*>(&value), 4);
    if (!out.good()) fail("result write failed");
}

std::string info_json(const PrefixModel& model) {
    const ModelInfo& info = model.info();
    std::ostringstream out;
    out << std::setprecision(10) << "{\"format\":\"" << format_name(info.version)
        << "\",\"version\":" << info.version
        << ",\"transition\":" << (info.transition ? "true" : "false")
        << ",\"rows\":" << info.rows << ",\"width\":" << info.dim
        << ",\"embedding\":" << info.embedding << ",\"key_size\":" << info.key_size
        << ",\"vocab\":" << info.vocab << ",\"features\":" << info.features
        << ",\"bytes\":" << info.bytes << ",\"fnv1a64\":\"0x" << std::hex << std::setw(16)
        << std::setfill('0') << info.fingerprint << "\"}";
    return out.str();
}

void run_parity(const std::string& model_path, const std::string& fixture_path,
                const std::string& result_path) {
    PrefixModel model;
    model.load_file(model_path);
    const auto tasks = read_fixture(fixture_path);
    {
        std::ifstream exists(result_path, std::ios::binary);
        if (exists.good()) fail("result file already exists: " + result_path);
    }
    std::ofstream out(result_path, std::ios::binary);
    if (!out) fail("cannot create result file: " + result_path);
    out.write("MCAMOBR1", 8);
    write_i32(out, int32_t(tasks.size()));
    int64_t distributions = 0;
    for (const FixtureTask& task : tasks) {
        write_i32(out, task.width);
        write_i32(out, int32_t(task.origins.size()));
        Context context(model);
        size_t next = 0;
        for (int32_t origin : task.origins) {
            while (next < size_t(origin)) {
                context.commit(task.features.data() + next * size_t(kFeatures), task.tokens[next]);
                ++next;
            }
            if (next != size_t(origin)) fail("origin out of order");
            RolloutOptions options;
            options.width = task.width;
            options.temperature = 0.6f;
            Rollout rollout =
                context.rollout(task.features.data() + size_t(origin) * size_t(kFeatures),
                                task.tokens[size_t(origin)], options);
            ++next;
            for (int step = 0; step < task.width; ++step) {
                const Distribution& q = rollout.distribution();
                write_i32(out, int32_t(q.size()));
                for (const Candidate& entry : q) {
                    write_i32(out, entry.id);
                    write_f32(out, entry.q);
                }
                ++distributions;
                if (step + 1 < task.width) {
                    rollout.feed(task.tokens[size_t(origin) + size_t(step) + 1]);
                }
            }
        }
    }
    out.close();
    if (!out.good()) fail("result close failed");
    std::cout << info_json(model) << "\n";
    std::cout << "{\"distributions\":" << distributions << ",\"tasks\":" << tasks.size()
              << ",\"result\":\"" << result_path << "\"}" << std::endl;
}

// --- selftest --------------------------------------------------------------
struct ZeroRng {
    using result_type = uint32_t;
    static constexpr result_type min() { return 0; }
    static constexpr result_type max() { return 0xffffffffu; }
    result_type operator()() { return 0; }
};

bool same_distribution(const Distribution& a, const Distribution& b) {
    if (a.size() != b.size()) return false;
    for (size_t i = 0; i < a.size(); ++i) {
        if (a[i].id != b[i].id || a[i].q != b[i].q) return false;
    }
    return true;
}

int run_selftest(const PrefixModel& model, const std::vector<FixtureTask>& tasks,
                 const std::string& out_path) {
    const FixtureTask* chosen = nullptr;
    for (const FixtureTask& task : tasks) {
        if (task.n >= 440 && task.width == 5 && task.origins.size() >= 2) {
            chosen = &task;
            break;
        }
    }
    if (chosen == nullptr) {
        fail("selftest requires a width-5 fixture task with >=440 tokens and >=2 origins");
    }
    const FixtureTask& task = *chosen;
    const auto feature = [&](size_t index) {
        return task.features.data() + index * size_t(kFeatures);
    };
    int checks = 0;
    bool rollback_identical = false;
    const auto ok = [&](bool condition, const char* name) {
        if (!condition) fail(std::string("selftest failed: ") + name);
        ++checks;
    };
    const auto rejects = [&](const std::function<void()>& action, const char* name) {
        try {
            action();
        } catch (const Error&) {
            ++checks;
            return;
        }
        fail(std::string("selftest expected rejection: ") + name);
    };
    const auto validate_q = [&](const Distribution& q, const char* name) {
        const int rows = model.rows();
        ok(int(q.size()) >= rows, name);
        double mass = 0.0;
        for (int i = 0; i < rows; ++i) {
            ok(q[size_t(i)].id == model.global_id(i), name);
            ok(std::isfinite(q[size_t(i)].q) && q[size_t(i)].q >= 0.0f, name);
            mass += q[size_t(i)].q;
        }
        for (size_t i = size_t(rows); i < q.size(); ++i) {
            ok(model.row_of(q[i].id) < 0, name);
            ok(std::isfinite(q[i].q) && q[i].q >= 0.0f, name);
            for (size_t j = size_t(rows); j < i; ++j) ok(q[j].id != q[i].id, name);
            mass += q[i].q;
        }
        ok(std::abs(mass - 1.0) <= 1.0e-4, name);
    };

    const size_t base = 420; // > kWindow: exercises eviction and lookback boundary
    ok(task.n >= int32_t(base + 8), "fixture long enough");
    Context ctx(model);
    for (size_t k = 0; k < base; ++k) ctx.commit(feature(k), task.tokens[k]);
    ok(ctx.committed() == base, "commit count");
    ok(ctx.retained() == size_t(kRetain), "retained ring");
    ok(ctx.window_start() == base - size_t(kRetain), "window start");
    ok(ctx.checkpoint() == base, "checkpoint equals committed");

    const size_t anchor_index = base - 1;
    const int32_t anchor = task.tokens[anchor_index];
    RolloutOptions five;
    five.width = 5;
    five.temperature = 0.6f;

    // Proposal must not mutate committed state; distribution() is idempotent.
    Rollout roll = ctx.proposal(five);
    ok(roll.produced() == 0 && !roll.done() && !roll.stopped() && roll.width() == 5,
       "rollout initial state");
    ok(roll.anchor() == anchor, "rollout anchor");
    ok(ctx.committed() == base, "proposal leaves committed state unchanged");
    std::vector<Distribution> first;
    for (int step = 0; step < 5; ++step) {
        const Distribution& a = roll.distribution();
        const Distribution& b = roll.distribution();
        ok(same_distribution(a, b), "distribution idempotent");
        validate_q(a, "proposal q ordering/mass");
        first.push_back(a);
        ok(roll.produced() == step, "produced count");
        roll.feed(task.tokens[base + size_t(step)]);
        ok(roll.produced() == step + 1, "feed advances one position");
    }
    ok(roll.done() && !roll.stopped() && roll.produced() == 5, "width-5 completion");
    ok(roll.chosen().size() == 5 && roll.chosen()[0] == task.tokens[base], "chosen tokens");
    rejects([&] { roll.distribution(); }, "distribution after completion");
    rejects([&] { roll.feed(task.tokens[base]); }, "feed after completion");

    // Rollback restores the exact same distributions (bit-identical).
    const size_t mark = ctx.checkpoint();
    ctx.commit(feature(base), task.tokens[base]);
    ctx.commit(feature(base + 1), task.tokens[base + 1]);
    ok(ctx.committed() == base + 2, "optimistic commits");
    ok(ctx.checkpoint() == base + 2, "checkpoint after commits");
    ctx.rollback(mark);
    ok(ctx.committed() == base, "rollback restores committed count");
    ok(ctx.retained() >= size_t(kWindow), "rollback keeps enough lookback history");
    ok(ctx.window_start() + ctx.retained() == base, "rollback window arithmetic");
    rollback_identical = true;
    {
        Rollout again = ctx.proposal(five);
        for (int step = 0; step < 5; ++step) {
            const Distribution& q = again.distribution();
            rollback_identical = rollback_identical && same_distribution(q, first[size_t(step)]);
            again.feed(task.tokens[base + size_t(step)]);
        }
        ok(again.done() && again.produced() == 5, "rollback rerun complete");
    }
    ok(rollback_identical, "rollback rerun distributions bit-identical");

    // Rejected rollbacks never change state.
    const size_t start = ctx.window_start();
    rejects([&] { ctx.rollback(ctx.committed() + 1); }, "future rollback");
    rejects([&] { ctx.rollback(start - 1); }, "rollback before retained window");
    rejects([&] { ctx.rollback(start); }, "rollback to empty window");
    rejects([&] { ctx.rollback(start + 1); }, "rollback loses cached lookback history");
    ok(ctx.committed() == base && ctx.retained() >= size_t(kWindow), "bad rollback leaves state");

    // Failed commits are atomic and validate features/tokens strictly.
    const size_t committed_before = ctx.committed();
    std::vector<float> bad(feature(base), feature(base) + kFeatures);
    bad[0] = std::numeric_limits<float>::quiet_NaN();
    rejects([&] { ctx.commit(bad.data(), task.tokens[base]); }, "NaN feature");
    bad[0] = std::numeric_limits<float>::infinity();
    rejects([&] { ctx.commit(bad.data(), task.tokens[base]); }, "infinite feature");
    std::fill(bad.begin(), bad.end(), 0.0f);
    rejects([&] { ctx.commit(bad.data(), task.tokens[base]); }, "zero feature");
    rejects([&] { ctx.commit(feature(base), -1); }, "negative commit token");
    rejects([&] { ctx.commit(feature(base), kVocab); }, "out-of-range commit token");
    rejects([&] { ctx.commit(nullptr, task.tokens[base]); }, "null feature");
    ok(ctx.committed() == committed_before, "failed commits leave state unchanged");

    // Options are validated before the anchor is committed.
    auto bad_options = [&](RolloutOptions options, const char* name) {
        rejects([&] { (void)ctx.rollout(feature(base), task.tokens[base], options); }, name);
        ok(ctx.committed() == committed_before, "invalid options commit nothing");
    };
    RolloutOptions options;
    options.width = 0;
    bad_options(options, "width 0");
    options = RolloutOptions{};
    options.width = 6;
    bad_options(options, "width 6");
    options = RolloutOptions{};
    options.temperature = 0.0f;
    bad_options(options, "zero temperature");
    options = RolloutOptions{};
    options.temperature = -0.6f;
    bad_options(options, "negative temperature");
    options = RolloutOptions{};
    options.temperature = std::numeric_limits<float>::quiet_NaN();
    bad_options(options, "NaN temperature");
    options = RolloutOptions{};
    options.temperature = std::numeric_limits<float>::infinity();
    bad_options(options, "infinite temperature");
    options = RolloutOptions{};
    options.stop_count = 1;
    bad_options(options, "null stop list");
    options = RolloutOptions{};
    options.stop_count = -1;
    bad_options(options, "negative stop count");
    int32_t bad_stop = -1;
    options = RolloutOptions{};
    options.stop_tokens = &bad_stop;
    options.stop_count = 1;
    bad_options(options, "negative stop token");
    bad_stop = kVocab;
    bad_options(options, "out-of-range stop token");

    // feed() contract.
    {
        Rollout r = ctx.proposal(five);
        rejects([&] { r.feed(task.tokens[base]); }, "feed before distribution");
        ok(r.produced() == 0 && !r.done(), "failed feed does not advance");
        (void)r.distribution();
        rejects([&] { r.feed(-1); }, "negative feed token");
        rejects([&] { r.feed(kVocab); }, "out-of-range feed token");
        ok(r.produced() == 0 && !r.done(), "invalid feed does not advance");
        r.feed(task.tokens[base]);
        ok(r.produced() == 1 && !r.done(), "valid feed advances");
    }

    // Stop on the anchor: rollout is immediately done, no proposals.
    {
        int32_t stop = anchor;
        RolloutOptions stop_options;
        stop_options.stop_tokens = &stop;
        stop_options.stop_count = 1;
        Rollout r = ctx.proposal(stop_options);
        ok(r.done() && r.stopped() && r.produced() == 0, "anchor stop starts done");
        rejects([&] { r.distribution(); }, "distribution with stop anchor");
    }
    // Stop on a fed proposal token.
    {
        Rollout base_roll = ctx.proposal(five);
        const Distribution& q = base_roll.distribution();
        int32_t stop = anchor;
        for (const Candidate& entry : q) {
            if (entry.q > 0.0f && entry.id != anchor) {
                stop = entry.id;
                break;
            }
        }
        ok(stop != anchor, "find non-anchor positive candidate");
        RolloutOptions stop_options;
        stop_options.stop_tokens = &stop;
        stop_options.stop_count = 1;
        Rollout r = ctx.proposal(stop_options);
        const Distribution& before = r.distribution();
        bool present = false;
        for (const Candidate& entry : before) present = present || entry.id == stop;
        ok(present, "stop candidate is in q");
        r.feed(stop);
        ok(r.stopped() && r.done() && r.produced() == 1 && r.chosen().size() == 1 &&
               r.chosen()[0] == stop,
           "fed stop token ends rollout");
        rejects([&] { r.distribution(); }, "distribution after fed stop");
    }
    // sample(): draws only positive-q tokens and advances; a stop set ends it.
    {
        Rollout r = ctx.proposal(five);
        std::mt19937_64 rng(0x123456789abcdefull);
        for (int step = 0; step < 5; ++step) {
            const Distribution& q = r.distribution();
            const int32_t y = r.sample(rng);
            bool positive = false;
            for (const Candidate& entry : q) {
                if (entry.id == y && entry.q > 0.0f) positive = true;
            }
            ok(positive, "sample draws positive-q candidate");
            ok(r.produced() == step + 1, "sample advances one position");
        }
        ok(r.done() && !r.stopped() && r.produced() == 5, "sample width-5 completion");
    }
    {
        Rollout reference = ctx.proposal(five);
        const Distribution& q = reference.distribution();
        std::vector<int32_t> stop_ids;
        for (const Candidate& entry : q) {
            if (entry.q > 0.0f && entry.id != anchor) stop_ids.push_back(entry.id);
        }
        ok(!stop_ids.empty(), "positive non-anchor candidates exist");
        RolloutOptions stop_options;
        stop_options.stop_tokens = stop_ids.data();
        stop_options.stop_count = int(stop_ids.size());
        Rollout r = ctx.proposal(stop_options);
        std::mt19937_64 rng(0x5eed5eed5eed5eedull);
        while (!r.done()) {
            const Distribution& current = r.distribution();
            const int32_t y = r.sample(rng);
            ok(y != anchor, "sample avoided anchor while stop set active");
            bool listed = false;
            for (const Candidate& entry : current) {
                if (entry.id == y && entry.q > 0.0f && entry.id != anchor) listed = true;
            }
            ok(listed, "sampled stop is a listed positive candidate");
        }
        ok(r.stopped() && !r.chosen().empty() && r.chosen().back() != anchor,
           "sampled stop ends rollout");
    }
    // draw_candidate boundaries.
    {
        Rollout r = ctx.proposal(five);
        const Distribution& q = r.distribution();
        int32_t first = -1, last = -1;
        for (const Candidate& entry : q) {
            if (entry.q > 0.0f) {
                if (first < 0) first = entry.id;
                last = entry.id;
            }
        }
        ok(first >= 0 && last >= 0, "positive candidates exist");
        ok(draw_candidate(q, 0.0) == first, "draw at u=0");
        ok(draw_candidate(q, 1.0 - 1.0e-12) == last, "draw at u=1-epsilon");
        rejects([&] { (void)draw_candidate(q, -0.1); }, "draw negative u");
        rejects([&] { (void)draw_candidate(q, 1.0); }, "draw u=1");
        rejects([&] { (void)draw_candidate(Distribution{}, 0.5); }, "draw empty distribution");
    }
    // Width 1..5 each produce exactly `width` proposals from the same anchor.
    for (int width = 1; width <= 5; ++width) {
        RolloutOptions options;
        options.width = width;
        Rollout r = ctx.proposal(options);
        std::mt19937_64 rng(0xabcdefull + uint64_t(width));
        while (!r.done()) (void)r.sample(rng);
        ok(r.produced() == width && r.chosen().size() == size_t(width), "width subset");
    }

    // Context mutation while a rollout is alive is detected.
    {
        const size_t live_mark = ctx.checkpoint();
        Rollout r = ctx.proposal(five);
        ctx.commit(feature(base + 2), task.tokens[base + 2]);
        rejects([&] { (void)r.distribution(); }, "mutation during live rollout");
        ctx.rollback(live_mark);
        ok(ctx.committed() == base, "restore after live mutation test");
    }

    // A small context can roll back all the way to empty; a deep context cannot
    // roll back past the history it still needs for an exact lookback.
    {
        Context small(model);
        for (size_t k = 0; k < 10; ++k) small.commit(feature(k), task.tokens[k]);
        ok(small.committed() == 10 && small.retained() == 10 && small.window_start() == 0,
           "small context fully retained");
        const size_t small_mark = small.checkpoint();
        for (size_t k = 10; k < 15; ++k) small.commit(feature(k), task.tokens[k]);
        ok(small.committed() == 15, "small context optimistic commits");
        small.rollback(small_mark);
        ok(small.committed() == 10 && small.retained() == 10 && small.window_start() == 0,
           "small rollback restores one-entry history");
        Rollout r = small.proposal(five);
        std::mt19937_64 rng(7);
        while (!r.done()) (void)r.sample(rng);
        ok(r.produced() == 5, "rollout after small rollback");
        small.rollback(0);
        ok(small.committed() == 0 && small.retained() == 0, "rollback to empty fresh context");
        rejects([&] { (void)small.proposal(five); }, "proposal on empty context");
    }

    bool mass_checked = true;
    for (const Distribution& q : first) {
        double mass = 0.0;
        for (const Candidate& entry : q) mass += entry.q;
        mass_checked = mass_checked && std::abs(mass - 1.0) <= 1.0e-4;
    }
    ok(mass_checked, "all proposal masses normalized");

    std::ostringstream report;
    report << std::setprecision(10) << "{\"ok\":true,\"checks\":" << checks
           << ",\"model\":\"" << format_name(model.version()) << "\",\"task_tokens\":" << task.n
           << ",\"anchor_index\":" << anchor_index << ",\"retained\":" << kRetain
           << ",\"window_start\":" << (base - size_t(kRetain))
           << ",\"rollback_identical\":" << (rollback_identical ? "true" : "false")
           << ",\"mass_checked\":" << (mass_checked ? "true" : "false") << "}";
    if (!out_path.empty()) {
        std::ofstream out(out_path, std::ios::binary | std::ios::trunc);
        if (!out) fail("cannot create selftest output: " + out_path);
        out << report.str() << "\n";
        out.close();
        if (!out.good()) fail("selftest output write failed");
    }
    std::cout << report.str() << std::endl;
    return 0;
}

// --- bench -----------------------------------------------------------------
struct Stats {
    double mean = 0.0, median = 0.0, p95 = 0.0, minimum = 0.0, maximum = 0.0;
};

Stats stats_of(std::vector<double> values) {
    Stats s;
    if (values.empty()) return s;
    std::sort(values.begin(), values.end());
    double sum = 0.0;
    for (double v : values) sum += v;
    s.mean = sum / double(values.size());
    s.minimum = values.front();
    s.maximum = values.back();
    s.median = values[values.size() / 2];
    if (values.size() % 2 == 0) {
        s.median = 0.5 * (values[values.size() / 2 - 1] + values[values.size() / 2]);
    }
    const size_t rank = size_t(std::ceil(0.95 * double(values.size())));
    s.p95 = values[std::min(values.size() - 1, rank == 0 ? 0 : rank - 1)];
    return s;
}

void stats_json(std::ostream& out, const Stats& s) {
    out << std::setprecision(9) << "{\"mean_ms\":" << s.mean << ",\"median_ms\":" << s.median
        << ",\"p95_ms\":" << s.p95 << ",\"min_ms\":" << s.minimum
        << ",\"max_ms\":" << s.maximum << "}";
}

int run_bench(const std::string& model_path, int rounds, int warmup, int width,
              int prefill, const std::string& json_path) {
    if (rounds < 1 || rounds > 100000) fail("bench rounds outside [1,100000]");
    if (warmup < 0 || warmup > 10000) fail("bench warmup outside [0,10000]");
    if (width < 1 || width > kBlock) fail("bench width outside [1,5]");
    if (prefill < kWindow || prefill > 100000) fail("bench prefill outside [392,100000]");
    PrefixModel model;
    model.load_file(model_path);
    std::mt19937_64 rng(0x9e3779b97f4a7c15ull);
    std::normal_distribution<float> normal(0.0f, 1.0f);
    std::vector<int32_t> pool;
    for (int i = 0; i < 128; ++i) {
        pool.push_back(model.global_id(int32_t(rng() % uint64_t(model.rows()))));
    }
    for (int32_t token = kVocab - 1; token >= 0 && pool.size() < 160; --token) {
        if (model.row_of(token) < 0) pool.push_back(token);
    }
    if (pool.empty()) fail("empty bench token pool");
    const auto next_token = [&]() { return pool[size_t(rng() % pool.size())]; };
    std::vector<float> feature(size_t(kFeatures), 0.0f);
    const auto fill_feature = [&]() {
        for (float& value : feature) value = normal(rng);
    };

    Context context(model);
    for (int i = 0; i < prefill; ++i) {
        fill_feature();
        context.commit(feature.data(), next_token());
    }
    RolloutOptions options;
    options.width = width;
    options.temperature = 0.6f;
    const auto run_rollout = [&](Rollout& roll) {
        for (int step = 0; step < width; ++step) {
            (void)roll.distribution();
            if (step + 1 < width) roll.feed(next_token());
        }
    };
    // Warmup: same steady-state path (commit anchor, propose width, feed).
    for (int i = 0; i < warmup; ++i) {
        fill_feature();
        Rollout roll = context.rollout(feature.data(), next_token(), options);
        run_rollout(roll);
    }
    std::vector<double> commit_ms, propose_ms, round_ms;
    commit_ms.reserve(size_t(rounds));
    propose_ms.reserve(size_t(rounds));
    round_ms.reserve(size_t(rounds));
    const auto clock_now = []() { return std::chrono::steady_clock::now(); };
    for (int i = 0; i < rounds; ++i) {
        fill_feature();
        const int32_t token = next_token();
        const auto t0 = clock_now();
        context.commit(feature.data(), token);
        const auto t1 = clock_now();
        Rollout roll = context.proposal(options);
        run_rollout(roll);
        const auto t2 = clock_now();
        const auto micros = [](auto a, auto b) {
            return std::chrono::duration<double, std::milli>(b - a).count();
        };
        commit_ms.push_back(micros(t0, t1));
        propose_ms.push_back(micros(t1, t2));
        round_ms.push_back(micros(t0, t2));
    }
    const Stats commit = stats_of(commit_ms);
    const Stats propose = stats_of(propose_ms);
    const Stats round = stats_of(round_ms);
    std::ostringstream out;
    out << "{\"model\":" << info_json(model) << ",\"simd\":\""
#if defined(__AVX2__)
        << "avx2"
#else
        << "scalar"
#endif
        << "\",\"width\":" << width << ",\"rounds\":" << rounds << ",\"warmup\":" << warmup
        << ",\"prefill\":" << prefill << ",\"retained\":" << context.retained()
        << ",\"committed\":" << context.committed() << ",\"commit_ms\":";
    stats_json(out, commit);
    out << ",\"propose_ms\":";
    stats_json(out, propose);
    out << ",\"round_ms\":";
    stats_json(out, round);
    out << std::setprecision(9) << ",\"per_position_ms\":" << propose.median / double(width)
        << ",\"allocation\":\"single thread; features/tokens pre-generated outside timing; "
           "round = commit(anchor) + Rollout(width distributions/feeds); "
           "steady-state context already holds 392 cached positions; host x64 only, not an ARM measurement\"}";
    const std::string report = out.str();
    if (!json_path.empty()) {
        std::ofstream file(json_path, std::ios::binary | std::ios::trunc);
        if (!file) fail("cannot create bench output: " + json_path);
        file << report << "\n";
        file.close();
        if (!file.good()) fail("bench output write failed");
    }
    std::cout << report << std::endl;
    return 0;
}

void usage() {
    std::cerr << "usage:\n"
                 "  mobile_parity info MODEL\n"
                 "  mobile_parity validate MODEL\n"
                 "  mobile_parity parity MODEL FIXTURE RESULT\n"
                 "  mobile_parity selftest MODEL FIXTURE [OUT_JSON]\n"
                 "  mobile_parity bench MODEL [--rounds N] [--warmup N] [--width W] [--json OUT]\n";
}

} // namespace

int main(int argc, char** argv) {
    if (argc < 2) {
        usage();
        return 2;
    }
    const std::string command = argv[1];
    try {
        if (command == "info" || command == "validate") {
            if (argc != 3) {
                usage();
                return 2;
            }
            PrefixModel model;
            model.load_file(argv[2]);
            std::cout << info_json(model) << std::endl;
            return 0;
        }
        if (command == "parity") {
            if (argc != 5) {
                usage();
                return 2;
            }
            run_parity(argv[2], argv[3], argv[4]);
            return 0;
        }
        if (command == "selftest") {
            if (argc != 4 && argc != 5) {
                usage();
                return 2;
            }
            PrefixModel model;
            model.load_file(argv[2]);
            const auto tasks = read_fixture(argv[3]);
            return run_selftest(model, tasks, argc == 5 ? argv[4] : "");
        }
        if (command == "bench") {
            if (argc < 3) {
                usage();
                return 2;
            }
            int rounds = 200, warmup = 20, width = kBlock, prefill = 450;
            std::string json_path;
            for (int i = 3; i < argc; ++i) {
                const std::string flag = argv[i];
                if (i + 1 >= argc) fail("missing value for " + flag);
                if (flag == "--rounds") rounds = std::stoi(argv[++i]);
                else if (flag == "--warmup") warmup = std::stoi(argv[++i]);
                else if (flag == "--width") width = std::stoi(argv[++i]);
                else if (flag == "--prefill") prefill = std::stoi(argv[++i]);
                else if (flag == "--json") json_path = argv[++i];
                else fail("unknown bench option: " + flag);
            }
            return run_bench(argv[2], rounds, warmup, width, prefill, json_path);
        }
        usage();
        return 2;
    } catch (const std::exception& error) {
        std::cerr << "error: " << error.what() << std::endl;
        return 1;
    }
}
