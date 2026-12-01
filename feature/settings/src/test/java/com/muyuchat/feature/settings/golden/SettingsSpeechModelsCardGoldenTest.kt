package com.muyuchat.feature.settings.golden

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.muyuchat.feature.settings.SpeechCardFixture
import com.muyuchat.feature.settings.TestSpeechModelsCard
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Pixel baselines for the speech card's Kokoro-voice and recognition-language sections.
 *
 * Why these exist: the production device (98a37aa7) is not reachable over adb, so "does the voice
 * section really show?" and "do the language chips really show?" cannot be answered from device
 * pixels. These captures answer the *rendering* half offline: the real `SettingsSpeechModelsCard`
 * composable is composed by Robolectric at the module's pinned device geometry and written to PNG.
 * They are not a claim about the device; see `SP-CARD-UI` NOT_RUN items in the task report.
 *
 * Six states, one per rule that can regress on its own:
 *
 * 1. `kokoro-installed` -- Kokoro's row is installed, so the voice title, the current-voice
 *    sentence (「当前音色：中文女声 zf_001」), the preview button and the voice group chips must
 *    all be rendered. This is the positive half of "you can actually pick a voice".
 * 2. `kokoro-missing` -- the same card with the Kokoro row **not installed**. The voice title,
 *    the current-voice sentence, the preview button and every voice chip must be absent, while the
 *    ASR row and the recognition-language chips stay visible. This is the guard against the
 *    misleading "model not installed but voices offered" state.
 * 3. `language-en` -- identical content with the persisted language moved to English, so the
 *    `English` chip is the selected one and the sentence reads 「当前语言：English」. Without this
 *    a projection could silently keep painting 「自动」 as selected.
 * 4. `kokoro-installed-dark` -- the six-language card on the dark colour scheme, so body copy,
 *    the current-language sentence and the selected chip must stay readable without relying on the
 *    light background.
 * 5. `language-large-font` -- the six-language card at the module's own large-font tier
 *    (`fontScale = 1.3`, the breakpoint `SettingsSectionGrid` branches on). The language chips must
 *    wrap instead of overflowing or clipping their labels.
 * 6. `language-ja` -- the persisted language moved to 日本語, so the new chip's selected state and
 *    the sentence 「当前语言：日本語」 are both pinned.
 *
 * The first three captures deliberately keep the **three**-chip fixture that predates the
 * language extension: their committed pixels must not change. Captures 4-6 use the six-chip
 * fixture that mirrors the extended production projection.
 *
 * Each capture is full-window (`1078x2338` = 411x891dp @ 420dpi), the same geometry as the other
 * settings goldens, so the card can be compared with the rest of the module's baselines.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
public class SettingsSpeechModelsCardGoldenTest {

    @Test
    public fun `Kokoro 已安装时语音卡片在浅色主题下的外观`() {
        settingsGolden(name = "settings-speech-card-kokoro-installed-light", dark = false) {
            CardPage { TestSpeechModelsCard(state = SpeechCardFixture.kokoroInstalled()) }
        }
    }

    @Test
    public fun `Kokoro 未安装时语音卡片在浅色主题下的外观`() {
        settingsGolden(name = "settings-speech-card-kokoro-missing-light", dark = false) {
            CardPage { TestSpeechModelsCard(state = SpeechCardFixture.kokoroMissing()) }
        }
    }

    @Test
    public fun `识别语言切到 English 后语音卡片在浅色主题下的外观`() {
        settingsGolden(name = "settings-speech-card-language-en-light", dark = false) {
            CardPage { TestSpeechModelsCard(state = SpeechCardFixture.kokoroInstalledEnglish()) }
        }
    }

    @Test
    public fun `Kokoro 已安装时语音卡片在深色主题下的外观`() {
        settingsGolden(name = "settings-speech-card-kokoro-installed-dark", dark = true) {
            CardPage { TestSpeechModelsCard(state = SpeechCardFixture.kokoroInstalledSixLanguages()) }
        }
    }

    @Test
    public fun `大字体下六个识别语言 chip 换行且不截断`() {
        settingsGolden(
            name = "settings-speech-card-language-large-font-light",
            dark = false,
            fontScale = SettingsGoldenDevice.LARGE_FONT_SCALE
        ) {
            CardPage { TestSpeechModelsCard(state = SpeechCardFixture.kokoroInstalledSixLanguages()) }
        }
    }

    @Test
    public fun `识别语言切到日本語后语音卡片在浅色主题下的外观`() {
        settingsGolden(name = "settings-speech-card-language-ja-light", dark = false) {
            CardPage { TestSpeechModelsCard(state = SpeechCardFixture.kokoroInstalledJapanese()) }
        }
    }
}

/**
 * Places the card at the same top-left origin the runtime page uses (it is the first item of the
 * page's `LazyColumn`), so the capture shows the card's own spacing rather than a centring effect.
 */
@androidx.compose.runtime.Composable
private fun CardPage(content: @androidx.compose.runtime.Composable () -> Unit) {
    Column(modifier = Modifier.fillMaxSize().padding(16.dp)) {
        content()
    }
}
