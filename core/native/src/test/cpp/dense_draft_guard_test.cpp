#include "../../main/cpp/mca/llm/dense_draft_guard.hpp"

#include <cmath>
#include <cstdio>
#include <cstdlib>

using Guard = mca::llm::DenseDraftGuard;
using State = Guard::State;

static void require(bool ok, const char *message) {
    if (!ok) {
        std::fprintf(stderr, "FAIL: %s\n", message);
        std::exit(1);
    }
}

static void feed_draft(Guard &guard, int width, unsigned accepted, unsigned count, uint64_t elapsed_us) {
    for (unsigned i = 0; i < count; ++i) {
        guard.observe(width, accepted, elapsed_us);
    }
}

static void feed_plain(Guard &guard, unsigned count, uint64_t elapsed_us) {
    for (unsigned i = 0; i < count; ++i) {
        guard.observe(0, 0, elapsed_us);
    }
}

static void check_disabled_and_metadata() {
    Guard g;
    g.reset(7, false);
    require(!g.enabled() && g.state() == State::disabled && g.choose(7) == 7 && g.choose(0) == 0,
            "disabled guard never alters width");
    for (int invalid : {-1, 0, 1}) {
        g.reset(invalid, true);
        require(!g.enabled() && g.state() == State::disabled, "ceiling < 2 disables guard");
    }
    require(Guard::is_fixed_metadata("fixed", 5), "exact fixed metadata opts out");
    require(!Guard::is_fixed_metadata("fixed2", 6) && !Guard::is_fixed_metadata("fix", 3) &&
            !Guard::is_fixed_metadata("fixed", 4) && !Guard::is_fixed_metadata("fixed", 6) &&
            !Guard::is_fixed_metadata(nullptr, 5) && !Guard::is_fixed_metadata("", 0),
            "non-exact metadata never opts out");
    Guard::Transition tr{};
    require(!g.take_transition(tr), "no transition before state change");
}

static void check_high_acceptance_never_pauses() {
    Guard g;
    g.reset(7, true);
    require(g.mid_width() == 3, "ceiling 7 enables mid tier width 3");
    feed_draft(g, 7, 5, 100, 300000); // accept_len = 6.0, 50 ms/tok
    require(g.state() == State::drafting && g.choose(7) == 7 && g.choose(3) == 3 &&
            g.choose(0) == 0 && g.pauses() == 0 && g.paused_steps() == 0,
            "high acceptance stays in drafting");
    Guard::Transition tr{};
    require(!g.take_transition(tr), "no spurious transition on high acceptance");
}

static void check_prose_mid_rejected_pause_backoff_and_recovery() {
    Guard g;
    g.reset(7, true);
    Guard::Transition tr{};

    // 1 warmup + 6 low-acceptance rounds (accept_len = 2.0, 155 ms/tok).
    feed_draft(g, 7, 1, Guard::kWarmupDraft + Guard::kWindowDraft - 1, 310000);
    require(g.state() == State::drafting, "does not transition before full draft window");
    feed_draft(g, 7, 1, 1, 310000);
    require(g.state() == State::probing_plain && g.choose(7) == 0 && g.choose(0) == 0,
            "low acceptance triggers plain probe");
    require(g.take_transition(tr) && !g.take_transition(tr),
            "take_transition returns once and clears");
    require(tr.pause_tokens == Guard::kWindowPlain && std::abs(tr.accept_len - 2.0) < 1e-6,
            "transition carries measured accept_len");

    // 2 warmup + 12 plain steps @ 98 ms/tok -> probes mid tier (width 3) once.
    feed_plain(g, Guard::kWarmupPlain + Guard::kWindowPlain, 98000);
    require(g.state() == State::probing_mid && g.choose(7) == 3 && g.choose(2) == 2 &&
            std::abs(g.plain_cost_us() - 98000.0) < 1.0,
            "faster plain decode probes mid tier width 3");

    // Mid tier also slower than plain (accept_len=1.5, 165 ms/round = 110 ms/tok) -> paused for 64 tokens.
    feed_draft(g, 3, 1, Guard::kWarmupMid + Guard::kWindowMid, 220000);
    require(g.state() == State::paused && g.pauses() == 1 && g.choose(7) == 0,
            "slow mid tier falls through to paused");
    require(g.take_transition(tr) && tr.pause_tokens == 64, "initial pause is 64 tokens");

    // Complete 64 plain tokens (EMA refresh with slight drift to 100 ms/tok).
    feed_plain(g, 64, 100000);
    require(g.state() == State::probing_draft && g.choose(7) == 7 && g.resumes() == 1 &&
            g.plain_cost_us() > 98000.0 && g.plain_cost_us() < 100500.0,
            "pause ends in probing_draft with refreshed plain EMA");

    // Still prose -> skips mid tier and doubles pause to 128 tokens.
    feed_draft(g, 7, 1, Guard::kWarmupProbeDraft + Guard::kWindowProbeDraft, 310000);
    require(g.state() == State::paused && g.pauses() == 2 &&
            g.take_transition(tr) && tr.pause_tokens == 128,
            "sustained low acceptance doubles pause to 128");

    feed_plain(g, 128, 100000);
    require(g.state() == State::probing_draft, "second pause re-probes draft");

    // Still prose -> pause caps at 192 tokens.
    feed_draft(g, 7, 1, Guard::kWarmupProbeDraft + Guard::kWindowProbeDraft, 310000);
    require(g.state() == State::paused && g.pauses() == 3 &&
            g.take_transition(tr) && tr.pause_tokens == 192,
            "third pause caps at 192 tokens");

    feed_plain(g, 192, 100000);
    require(g.state() == State::probing_draft, "capped pause re-probes draft");

    // Still prose -> stays capped at 192 tokens.
    feed_draft(g, 7, 1, Guard::kWarmupProbeDraft + Guard::kWindowProbeDraft, 310000);
    require(g.state() == State::paused && g.pauses() == 4 &&
            g.take_transition(tr) && tr.pause_tokens == 192,
            "pause remains capped at 192");

    // Workload shifts to code during re-probe -> recovers to drafting and resets pause_tokens to 64.
    feed_plain(g, 192, 100000);
    require(g.state() == State::probing_draft, "re-probe before recovery");
    feed_draft(g, 7, 5, Guard::kWarmupProbeDraft + Guard::kWindowProbeDraft, 300000); // 50 ms/tok
    require(g.state() == State::drafting && g.choose(7) == 7,
            "code shift resumes drafting");
    require(g.take_transition(tr), "recovery emits transition");

    // Code -> prose fast pause (> 1.15x known plain cost) probes mid once then pauses for reset 64 tokens.
    feed_draft(g, 7, 1, Guard::kWindowDraft, 310000); // 155 ms/tok > 100 * 1.15
    require(g.state() == State::probing_mid, "re-enabled mid tier probed once after recovery");
    feed_draft(g, 3, 1, Guard::kWarmupMid + Guard::kWindowMid, 220000);
    require(g.state() == State::paused && g.take_transition(tr) && tr.pause_tokens == 64,
            "known plain baseline pauses prose with reset 64-token duration");
}

static void check_mid_tier_wins_and_steps_up_to_ceiling() {
    Guard g;
    g.reset(7, true);
    feed_draft(g, 7, 1, Guard::kWarmupDraft + Guard::kWindowDraft, 310000); // 155 ms/tok
    require(g.state() == State::probing_plain, "initial low acceptance probes plain");
    feed_plain(g, Guard::kWarmupPlain + Guard::kWindowPlain, 95000); // 95 ms/tok
    require(g.state() == State::probing_mid && g.choose(7) == 3, "probes mid tier width 3");

    // Width 3 accepts 2 -> accept_len = 3.0 in 180 ms = 60 ms/tok (< 95 * 0.95 and < 155 * 0.95).
    feed_draft(g, 3, 2, Guard::kWarmupMid + Guard::kWindowMid, 180000);
    require(g.state() == State::mid_drafting && g.choose(7) == 3 && g.pauses() == 0,
            "faster mid tier stays in mid_drafting");

    // Workload shifts to code (accept_len = 4.0 out of 4.0 at mid=3) -> steps up to probing_draft (width 7).
    feed_draft(g, 3, 3, Guard::kWindowMid, 180000);
    require(g.state() == State::probing_draft && g.choose(7) == 7,
            "saturated mid tier steps up to ceiling probe");

    // Ceiling wins (accept_len = 6.0, 50 ms/tok) -> returns to drafting.
    feed_draft(g, 7, 5, Guard::kWarmupProbeDraft + Guard::kWindowProbeDraft, 300000);
    require(g.state() == State::drafting && g.choose(7) == 7, "ceiling probe restores full width");
}

static void check_ceiling_three_skips_mid_tier() {
    Guard g;
    g.reset(3, true);
    require(g.mid_width() == 0, "ceiling 3 has no separate mid tier");
    feed_draft(g, 3, 0, Guard::kWarmupDraft + Guard::kWindowDraft, 220000);
    require(g.state() == State::probing_plain, "ceiling 3 low acceptance probes plain");
    feed_plain(g, Guard::kWarmupPlain + Guard::kWindowPlain, 95000);
    require(g.state() == State::paused && g.choose(3) == 0, "ceiling 3 pauses directly without probing_mid");
}

static void check_plain_slower_backs_off() {
    Guard g;
    g.reset(7, true);
    feed_draft(g, 7, 1, Guard::kWarmupDraft + Guard::kWindowDraft, 310000); // 155 ms/tok
    require(g.state() == State::probing_plain, "initial low acceptance probes plain");

    // Plain decode is slower (165 ms/tok) -> resume drafting and back off 4 windows.
    feed_plain(g, Guard::kWarmupPlain + Guard::kWindowPlain, 165000);
    require(g.state() == State::drafting && g.pauses() == 0 && g.resumes() == 1,
            "slower plain decode resumes drafting without pausing");

    // Four low-acceptance draft windows do not trigger another plain probe immediately.
    feed_draft(g, 7, 1, Guard::kWarmupDraft + 4 * Guard::kWindowDraft, 310000);
    require(g.state() == State::drafting, "backoff skips 4 low-acceptance windows");
}

static void check_ignores_tail_and_invalid_samples() {
    Guard g;
    g.reset(7, true);
    feed_draft(g, 3, 0, 20, 500000);
    feed_draft(g, 0, 0, 20, 500000);
    feed_draft(g, 7, 8, 20, 500000);
    feed_draft(g, 7, 0, 20, 0);
    require(g.state() == State::drafting && g.paused_steps() == 0,
            "clipped and invalid samples never skew state machine");
    feed_draft(g, 7, 1, Guard::kWarmupDraft + Guard::kWindowDraft, 310000);
    require(g.state() == State::probing_plain, "valid low-acceptance window enters probing_plain");
    feed_draft(g, 7, 1, 20, 50000);
    require(g.paused_steps() == 0 && g.state() == State::probing_plain,
            "non-zero draft width ignored during plain probe");
}

int main() {
    mca::llm::NanbeigeVerification v;
    require(v.choose(7, 48) == 0, "plain response");
    v.code = true;
    require(v.choose(7, 47) == 0 && v.choose(7, 48) == 7, "anchor");
    for (int i=0; i<4; ++i) v.observe(1);
    require(v.choose(7, 56) == 3 && v.choose(2, 56) == 2, "narrow and cap");
    v.observe(3);
    require(v.choose(7, 59) == 7, "expand");
    int winner = -1;
    const float scores[] = {0.5f, 1.0f, -1.0f};
    require(!v.uncertain(scores, 3, false, winner) && winner == 1, "confident row");
    require(v.uncertain(scores, 3, true, winner), "structural recheck");
    v.repair(59);
    require(v.choose(7, 67) == 0, "early repair disables speculation");
    check_disabled_and_metadata();
    check_high_acceptance_never_pauses();
    check_prose_mid_rejected_pause_backoff_and_recovery();
    check_mid_tier_wins_and_steps_up_to_ceiling();
    check_ceiling_three_skips_mid_tier();
    check_plain_slower_backs_off();
    check_ignores_tail_and_invalid_samples();
    std::printf("dense_draft_guard_test: PASS\n");
    return 0;
}
