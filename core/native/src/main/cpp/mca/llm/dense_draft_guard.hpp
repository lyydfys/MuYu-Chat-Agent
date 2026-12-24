#ifndef MCA_LLM_DENSE_DRAFT_GUARD_HPP
#define MCA_LLM_DENSE_DRAFT_GUARD_HPP

#include <algorithm>
#include "nanbeige_verification.hpp"
#include <cstdint>

namespace mca::llm {

// Request-local, self-calibrating 3-tier runtime guard for dense draft-dflash2 ({0, mid, ceiling}).
// Decisions depend strictly on measured wall time per committed token and observed acceptance
// length on the active request (never on chipset, model name, or allowlists).
//
// When paused (width 0), LlamaSpeculativeEngine skips draft() and verifies a 1-token target batch
// while keeping common_speculative_process() running so the draft KV cache stays warm and
// synchronized for lossless re-probing if the workload shifts (e.g. prose -> code).
class DenseDraftGuard {
public:
    NanbeigeVerification verification;
    enum class State {
        disabled,
        drafting,
        probing_plain,
        probing_mid,
        mid_drafting,
        paused,
        probing_draft
    };

    struct Transition {
        const char *from{"disabled"};
        const char *to{"disabled"};
        double accept_len{0.0};
        double draft_ms_per_tok{0.0};
        double plain_ms_per_tok{0.0};
        unsigned pause_tokens{0};
    };

    static constexpr int kMidWidth = 3;
    static constexpr unsigned kWarmupDraft = 1;
    static constexpr unsigned kWindowDraft = 6;
    static constexpr unsigned kWarmupMid = 1;
    static constexpr unsigned kWindowMid = 6;
    static constexpr unsigned kWarmupPlain = 2;
    static constexpr unsigned kWindowPlain = 12;
    static constexpr unsigned kWarmupProbeDraft = 1;
    static constexpr unsigned kWindowProbeDraft = 6;
    static constexpr unsigned kRefreshPlainMin = 8;
    static constexpr unsigned kRefreshPlainWindow = 16;
    static constexpr unsigned kInitialPauseTokens = 64;
    static constexpr unsigned kMaxPauseTokens = 192;
    static constexpr unsigned kInitialBackoffWindows = 4;
    static constexpr unsigned kMaxBackoffWindows = 16;
    static constexpr double kSpeedMargin = 0.05;
    static constexpr double kFastPauseRatio = 1.15;

    static const char *state_name(State s) {
        switch (s) {
            case State::disabled: return "disabled";
            case State::drafting: return "drafting";
            case State::probing_plain: return "probing_plain";
            case State::probing_mid: return "probing_mid";
            case State::mid_drafting: return "mid_drafting";
            case State::paused: return "paused";
            case State::probing_draft: return "probing_draft";
        }
        return "disabled";
    }

    // Opt-out check for dense drafts that explicitly ask for fixed width via metadata.
    static bool is_fixed_metadata(const char *value, int bytes) {
        if (!value || bytes != 5) return false;
        return value[0] == 'f' && value[1] == 'i' && value[2] == 'x' &&
               value[3] == 'e' && value[4] == 'd';
    }

    void reset(int ceiling, bool enabled) {
        *this = {};
        if (!enabled || ceiling < 2) return;
        ceiling_ = ceiling;
        mid_width_ = (ceiling >= 5) ? kMidWidth : 0;
        state_ = State::drafting;
        warmup_left_ = kWarmupDraft;
        pause_tokens_ = kInitialPauseTokens;
        backoff_windows_ = kInitialBackoffWindows;
    }

    bool enabled() const { return state_ != State::disabled; }
    State state() const { return state_; }
    int mid_width() const { return mid_width_; }
    bool is_paused_width() const { return state_ == State::probing_plain || state_ == State::paused; }
    int active_width() const {
        if (is_paused_width()) return 0;
        if (state_ == State::probing_mid || state_ == State::mid_drafting) return mid_width_;
        return ceiling_;
    }
    int choose(int allowed) const {
        if (!enabled() || allowed <= 0) return allowed;
        return std::min(allowed, active_width());
    }

    unsigned pauses() const { return pauses_; }
    unsigned resumes() const { return resumes_; }
    unsigned paused_steps() const { return paused_steps_; }
    double last_accept_len() const { return last_accept_len_; }
    double last_draft_cost_us() const { return draft_cost_us_; }
    double mid_cost_us() const { return mid_cost_us_; }
    double plain_cost_us() const { return plain_cost_us_; }

    bool take_transition(Transition &out) {
        if (!has_transition_) return false;
        out = last_transition_;
        has_transition_ = false;
        return true;
    }

    // Called once per completed speculative step with the actually verified draft width,
    // accepted draft token count, and total step wall time (draft + verify + inject + sample + trim).
    void observe(int draft_width, unsigned accepted, uint64_t elapsed_us) {
        if (!enabled() || elapsed_us == 0) return;

        if (is_paused_width()) {
            if (draft_width != 0 || accepted != 0) return;
            observe_plain_step(elapsed_us);
            return;
        }

        const int expected = active_width();
        // Ignore shortened tail/boundary blocks so they never skew steady-state cost per token.
        if (draft_width <= 0 || draft_width != expected || accepted > static_cast<unsigned>(draft_width)) {
            return;
        }
        observe_draft_step(accepted, elapsed_us);
    }

private:
    double probe_accept_threshold() const {
        // Conservative screen before measuring plain decode directly: ~3.59 at n_max=7, ~2.85 at n_max=5, ~2.11 at n_max=3.
        return 1.0 + 0.37 * static_cast<double>(ceiling_);
    }

    double mid_step_up_threshold() const {
        // Near saturation of the mid tier (e.g. >= 3.25 out of 4.0 at mid=3) indicates structured/code text.
        return static_cast<double>(mid_width_) + 0.25;
    }

    void reset_window() {
        win_steps_ = 0;
        win_tokens_ = 0;
        win_us_ = 0;
    }

    void transition_to(State next, unsigned pause_tokens_note = 0) {
        last_transition_ = {
            state_name(state_),
            state_name(next),
            last_accept_len_,
            draft_cost_us_ / 1000.0,
            plain_cost_us_ / 1000.0,
            pause_tokens_note,
        };
        has_transition_ = true;
        state_ = next;
        reset_window();
    }

    void enter_paused(bool double_backoff) {
        if (double_backoff) {
            pause_tokens_ = std::min(kMaxPauseTokens, pause_tokens_ * 2);
        }
        ++pauses_;
        pause_remaining_ = pause_tokens_;
        warmup_left_ = kWarmupPlain;
        transition_to(State::paused, pause_tokens_);
    }

    void observe_plain_step(uint64_t elapsed_us) {
        ++paused_steps_;
        if (state_ == State::probing_plain) {
            if (warmup_left_ > 0) {
                --warmup_left_;
                return;
            }
            win_us_ += elapsed_us;
            ++win_tokens_;
            if (++win_steps_ < kWindowPlain) return;

            plain_cost_us_ = static_cast<double>(win_us_) / static_cast<double>(win_tokens_);
            if (plain_cost_us_ < ceiling_cost_us_ * (1.0 - kSpeedMargin)) {
                if (mid_width_ > 0 && !mid_tested_slow_) {
                    warmup_left_ = kWarmupMid;
                    transition_to(State::probing_mid, static_cast<unsigned>(mid_width_));
                } else {
                    enter_paused(false);
                }
            } else {
                // Drafting beat or matched paused single-token decode: keep drafting and back off probing.
                probe_after_windows_ = backoff_windows_;
                backoff_windows_ = std::min(kMaxBackoffWindows, backoff_windows_ * 2);
                ++resumes_;
                warmup_left_ = kWarmupDraft;
                transition_to(State::drafting, 0);
            }
            return;
        }

        // State::paused: keep plain_cost_us_ fresh against thermal/context drift via EMA.
        if (warmup_left_ > 0) {
            --warmup_left_;
        } else {
            win_us_ += elapsed_us;
            ++win_tokens_;
            if (++win_steps_ >= kRefreshPlainWindow) {
                const double sample = static_cast<double>(win_us_) / static_cast<double>(win_tokens_);
                plain_cost_us_ = plain_cost_us_ > 0.0 ? 0.5 * plain_cost_us_ + 0.5 * sample : sample;
                reset_window();
            }
        }
        if (pause_remaining_ > 0) --pause_remaining_;
        if (pause_remaining_ == 0) {
            if (win_steps_ >= kRefreshPlainMin && win_tokens_ > 0) {
                const double sample = static_cast<double>(win_us_) / static_cast<double>(win_tokens_);
                plain_cost_us_ = plain_cost_us_ > 0.0 ? 0.5 * plain_cost_us_ + 0.5 * sample : sample;
            }
            ++resumes_;
            warmup_left_ = kWarmupProbeDraft;
            transition_to(State::probing_draft, 0);
        }
    }

    void observe_draft_step(unsigned accepted, uint64_t elapsed_us) {
        if (warmup_left_ > 0) {
            --warmup_left_;
            return;
        }
        win_us_ += elapsed_us;
        win_tokens_ += 1u + accepted;
        unsigned target_window = kWindowDraft;
        if (state_ == State::probing_draft) target_window = kWindowProbeDraft;
        else if (state_ == State::probing_mid || state_ == State::mid_drafting) target_window = kWindowMid;
        if (++win_steps_ < target_window) return;

        const double step_cost = static_cast<double>(win_us_) / static_cast<double>(win_tokens_);
        const double accept_len = static_cast<double>(win_tokens_) / static_cast<double>(win_steps_);
        draft_cost_us_ = step_cost;
        last_accept_len_ = accept_len;

        if (state_ == State::probing_mid) {
            mid_cost_us_ = step_cost;
            const bool beats_plain = plain_cost_us_ > 0.0 && step_cost < plain_cost_us_ * (1.0 - kSpeedMargin);
            const bool beats_ceiling = ceiling_cost_us_ <= 0.0 || step_cost < ceiling_cost_us_ * (1.0 - kSpeedMargin);
            if (beats_plain && beats_ceiling) {
                mid_tested_slow_ = false;
                slow_windows_ = 0;
                warmup_left_ = 0;
                transition_to(State::mid_drafting, 0);
            } else {
                mid_tested_slow_ = true;
                enter_paused(false);
            }
            return;
        }

        if (state_ == State::mid_drafting) {
            mid_cost_us_ = step_cost;
            if (accept_len >= mid_step_up_threshold()) {
                slow_windows_ = 0;
                ++resumes_;
                warmup_left_ = kWarmupProbeDraft;
                transition_to(State::probing_draft, 0);
                return;
            }
            if (plain_cost_us_ > 0.0 && step_cost > plain_cost_us_ * (1.0 + kSpeedMargin)) {
                ++slow_windows_;
                if (step_cost > plain_cost_us_ * kFastPauseRatio || slow_windows_ >= 2) {
                    slow_windows_ = 0;
                    mid_tested_slow_ = true;
                    enter_paused(false);
                    return;
                }
            } else {
                slow_windows_ = 0;
            }
            reset_window();
            return;
        }

        ceiling_cost_us_ = step_cost;

        if (state_ == State::probing_draft) {
            if (plain_cost_us_ > 0.0 && step_cost < plain_cost_us_ * (1.0 - kSpeedMargin)) {
                // Workload shifted back to high acceptance (e.g. prose -> code/structured output).
                pause_tokens_ = kInitialPauseTokens;
                backoff_windows_ = kInitialBackoffWindows;
                probe_after_windows_ = 0;
                slow_windows_ = 0;
                mid_tested_slow_ = false;
                transition_to(State::drafting, 0);
            } else if (mid_width_ > 0 && !mid_tested_slow_ &&
                       mid_cost_us_ > 0.0 && mid_cost_us_ < plain_cost_us_ * (1.0 - kSpeedMargin)) {
                slow_windows_ = 0;
                transition_to(State::mid_drafting, 0);
            } else {
                enter_paused(true);
            }
            return;
        }

        // State::drafting
        if (plain_cost_us_ <= 0.0) {
            if (probe_after_windows_ > 0) {
                --probe_after_windows_;
                reset_window();
                return;
            }
            if (accept_len < probe_accept_threshold()) {
                warmup_left_ = kWarmupPlain;
                transition_to(State::probing_plain, kWindowPlain);
            } else {
                reset_window();
            }
            return;
        }

        // plain_cost_us_ is already known from an earlier probe on this request.
        if (step_cost > plain_cost_us_ * (1.0 + kSpeedMargin)) {
            ++slow_windows_;
            if (step_cost > plain_cost_us_ * kFastPauseRatio || slow_windows_ >= 2) {
                slow_windows_ = 0;
                if (mid_width_ > 0 && !mid_tested_slow_) {
                    warmup_left_ = kWarmupMid;
                    transition_to(State::probing_mid, static_cast<unsigned>(mid_width_));
                } else {
                    enter_paused(false);
                }
                return;
            }
        } else {
            slow_windows_ = 0;
        }
        if (probe_after_windows_ > 0) --probe_after_windows_;
        reset_window();
    }

    State state_{State::disabled};
    int ceiling_{0};
    int mid_width_{0};
    unsigned warmup_left_{0};
    unsigned win_steps_{0};
    unsigned win_tokens_{0};
    uint64_t win_us_{0};
    unsigned pause_tokens_{kInitialPauseTokens};
    unsigned pause_remaining_{0};
    unsigned slow_windows_{0};
    unsigned backoff_windows_{kInitialBackoffWindows};
    unsigned probe_after_windows_{0};
    unsigned pauses_{0};
    unsigned resumes_{0};
    unsigned paused_steps_{0};
    bool mid_tested_slow_{false};
    double last_accept_len_{0.0};
    double draft_cost_us_{0.0};
    double ceiling_cost_us_{0.0};
    double mid_cost_us_{0.0};
    double plain_cost_us_{0.0};
    bool has_transition_{false};
    Transition last_transition_{};
};

} // namespace mca::llm

#endif // MCA_LLM_DENSE_DRAFT_GUARD_HPP
