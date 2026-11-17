package com.muyuchat.feature.dsh.workspace.ui

import android.provider.Settings
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import com.github.takahirom.roborazzi.captureRoboImage
import com.muyuchat.core.designsystem.McaTheme
import org.robolectric.RuntimeEnvironment
import java.io.File

/**
 * Module-local golden harness for the console surfaces, mirroring :feature:settings.
 *
 * The pins below are a baseline contract rather than a preference: changing any of them changes
 * every pixel of every console golden, so such a change has to be recorded and reviewed as one.
 */
public object ConsoleGoldenDevice {
    /** Portrait width in dp: the narrowest current MCA target layout. */
    public const val WIDTH_DP: Int = 411

    /** Portrait height in dp, long enough that the console's sections fit without scrolling. */
    public const val HEIGHT_DP: Int = 891

    /** Screen density; Pixel-class default. */
    public const val DENSITY_DPI: Int = 420

    /** Platform-default font scale, so text metrics do not follow the host machine. */
    public const val FONT_SCALE: Float = 1.0f

    /** Product's primary market locale; baselines are recorded in Chinese. */
    public const val LOCALE_QUALIFIER: String = "zh-rCN"

    /** Robolectric qualifier string; segment order is the platform's, locale first then density. */
    public const val QUALIFIERS: String =
        "$LOCALE_QUALIFIER-w${WIDTH_DP}dp-h${HEIGHT_DP}dp-${DENSITY_DPI}dpi"
}

/**
 * Renders [content] and writes (record) or compares (verify) one golden PNG called [name].
 *
 * The background is painted from the theme so a capture is opaque and a diff never depends on
 * what the image viewer puts behind a transparent pixel.
 */
public fun consoleGolden(
    name: String,
    dark: Boolean,
    content: @Composable () -> Unit
): Unit {
    pinConsoleGoldenEnvironment()
    captureRoboImage(file = consoleGoldenFile(name)) {
        // Through the production entry point: mcaColorScheme is internal to :core:designsystem, and a
        // second colour authority in this module would drift from the app's real theme.
        McaTheme(darkTheme = dark) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(MaterialTheme.colorScheme.background)
            ) {
                content()
            }
        }
    }
}

private fun pinConsoleGoldenEnvironment() {
    RuntimeEnvironment.setQualifiers(
        "+${ConsoleGoldenDevice.LOCALE_QUALIFIER}-w${ConsoleGoldenDevice.WIDTH_DP}dp" +
            "-h${ConsoleGoldenDevice.HEIGHT_DP}dp-${ConsoleGoldenDevice.DENSITY_DPI}dpi"
    )
    RuntimeEnvironment.setFontScale(ConsoleGoldenDevice.FONT_SCALE)

    val resolver = RuntimeEnvironment.getApplication().contentResolver
    Settings.Global.putFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 0f)
    Settings.Global.putFloat(resolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 0f)
    Settings.Global.putFloat(resolver, Settings.Global.WINDOW_ANIMATION_SCALE, 0f)
}

private fun consoleGoldenFile(name: String): File {
    val fileName = if (name.endsWith(".png", ignoreCase = true)) name else "$name.png"
    val directory = consoleGoldensDirectory()
    directory.mkdirs()
    return File(directory, fileName)
}

private fun consoleGoldensDirectory(): File {
    val configured = System.getProperty("roborazzi.output.dir")
    if (!configured.isNullOrBlank()) return File(configured)
    var candidate: File? = File("").absoluteFile
    while (candidate != null) {
        val screenshots = File(candidate, "src/test/screenshots")
        if (File(candidate, "build.gradle.kts").isFile) return screenshots
        candidate = candidate.parentFile
    }
    return File("src/test/screenshots")
}
