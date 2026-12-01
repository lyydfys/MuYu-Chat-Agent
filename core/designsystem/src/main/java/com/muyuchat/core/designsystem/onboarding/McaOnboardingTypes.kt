package com.muyuchat.core.designsystem.onboarding

import androidx.annotation.StringRes
import com.muyuchat.core.designsystem.R

/**
 * Which install shape the first-run flow offers.
 *
 * This mirrors `:app`'s persisted choice by name only. It is declared here so the pages render without
 * importing `:app` (a `:feature:`/`:core:` module may not depend on it), and the composition root maps
 * one onto the other.
 *
 * ## Why the copy is resource ids, not literals
 *
 * A row title has to be translated, and a literal in an enum constructor is outside composition, so
 * it cannot call `stringResource`. Storing `@StringRes` ids keeps the enum free of prose and moves
 * the actual text into the `strings_onboarding.xml` files under `values` and `values-en`, where the
 * translator can reach it. The page resolves the id at its own composable call site.
 *
 * ## Why the summaries describe what actually happens now
 *
 * The container (proot + rootfs) install is driven by this flow: choosing 「本机运行」 starts the real
 * pipeline through `DshContainerInstallPort` and the same page shows the owner's own progress, retry
 * and cancel. The summary therefore promises exactly that, and no more: it names the cost, says the
 * install starts on selection, and says it can be cancelled on the page.
 *
 * Choosing 「先只用手上的功能」 records the other answer and installs nothing; the runtime can be added
 * later from 「设置 › DSH 控制台」, which is the console's own entry point — not a promise this page
 * makes up.
 */
public enum class McaOnboardingPathChoice(
    /** Row title. */
    @StringRes public val label: Int,
    /** One-line explanation of the tradeoff, shown under the label. */
    @StringRes public val summary: Int,
    /** Stable identifier; never localised. */
    public val wireName: String
) {
    EXPERIENCE(
        R.string.onboarding_path_experience_title,
        R.string.onboarding_path_experience_body,
        "experience"
    ),
    PRODUCTION(
        R.string.onboarding_path_production_title,
        R.string.onboarding_path_production_body,
        "production"
    );

    public companion object {
        /** Highlighted first; the flow never preselects, so the user must answer. */
        public val Recommended: McaOnboardingPathChoice = EXPERIENCE

        public fun fromWire(raw: String?): McaOnboardingPathChoice? {
            val text = raw?.trim().orEmpty()
            if (text.isEmpty()) return null
            return entries.firstOrNull { it.wireName.equals(text, ignoreCase = true) }
        }
    }
}

/**
 * The page the first-run flow is showing.
 *
 * The ordinal is the step number in the progress row, so declaration order is user-visible.
 *
 * Titles and subtitles are resource ids for the same reason as [McaOnboardingPathChoice]: they are
 * read outside composition here and resolved by the page that shows them.
 */
public enum class McaOnboardingStep(
    @StringRes public val title: Int,
    @StringRes public val subtitle: Int
) {
    WELCOME(
        R.string.onboarding_step_welcome_title,
        R.string.onboarding_step_welcome_subtitle
    ),
    PATH(
        R.string.onboarding_step_path_title,
        R.string.onboarding_step_path_subtitle
    ),
    MODEL(
        R.string.onboarding_step_model_title,
        // Deliberately does not promise an immediate download: this build's flow has no download
        // port wired (`downloadAvailable = false`), and the page's body copy already says where and
        // when downloading happens. A subtitle offering "download one now" would contradict the
        // primary action sitting right below it.
        R.string.onboarding_step_model_subtitle
    ),
    DONE(
        R.string.onboarding_step_done_title,
        R.string.onboarding_step_done_subtitle
    )
}
