package com.muyuchat.core.designsystem.golden

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.core.designsystem.onboarding.McaOnboardingModelPage
import com.muyuchat.core.designsystem.onboarding.McaOnboardingWelcomePage
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The first-run guide rendered in English, proving `values-en` reaches the screen.
 *
 * This exists as its own class because the locale is a *class-level* Robolectric config: pinning it
 * per test would mean re-declaring the whole qualifier string in every method. The default baselines
 * in [OnboardingGoldenTest] are recorded in `zh-rCN`, so without this set a half-finished translation
 * would still pass every test - the Chinese copy would simply be shown to English users and nothing
 * would diff.
 *
 * Only two pages are pinned here on purpose. The point is not to re-baseline the whole flow in a
 * second language (that doubles the maintenance surface for no extra signal); it is to keep one
 * end-to-end proof that resources are read from the translated set at all, on the page a brand new
 * user sees first and on the page with the most copy.
 *
 * The qualifier order matters: locale segment first, then size, then density - the platform's own
 * resource-qualifier order, which Robolectric enforces.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "en-rUS-w411dp-h891dp-420dpi")
public class OnboardingEnglishGoldenTest {

    @Test
    public fun `英文欢迎页在浅色主题下的外观`() {
        golden(name = "onboarding-welcome-light-en", dark = false, locale = "en-rUS") {
            McaOnboardingWelcomePage(onStart = {})
        }
    }

    @Test
    public fun `英文模型页在浅色主题下的外观`() {
        golden(name = "onboarding-model-light-en", dark = false, locale = "en-rUS") {
            McaOnboardingModelPage(
                onDownloadRecommended = {},
                onSkip = {},
                onBack = {},
                modelLabel = "Qwen3.5-0.8B standard · MNN 3.6"
            )
        }
    }
}
