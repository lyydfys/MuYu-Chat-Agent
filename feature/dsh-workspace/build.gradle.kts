plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    // Golden (screenshot) baselines for the console surfaces. Same setup as :feature:settings, which mirrors :core:designsystem.
    alias(libs.plugins.roborazzi)
}

android {
    namespace = "com.muyuchat.feature.dsh.workspace"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        compose = true
        // Console diagnostics in debug builds are the only place BuildConfig is read.
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            // Pure Kotlin/JVM policy tests must not depend on a device or on android.* mocks.
            isReturnDefaultValues = false
            // Robolectric renders the real Compose surface, which needs this module's merged resources and manifest.
            isIncludeAndroidResources = true
        }
    }
}

// Mirrors the other feature modules: Compose compiler reports are diagnostics only.
val composeCompilerReportsEnabled = providers.gradleProperty("mca.composeCompilerReports")
    .map { value -> !value.trim().equals("false", ignoreCase = true) }
    .orElse(true)
composeCompiler {
    stabilityConfigurationFiles.add(rootProject.layout.projectDirectory.file("config/compose/stability.conf"))
    if (composeCompilerReportsEnabled.get()) {
        reportsDestination = layout.buildDirectory.dir("compose-compiler/reports")
        metricsDestination = layout.buildDirectory.dir("compose-compiler/metrics")
    }
}

// Robolectric on JDK 21 needs these two module flags; identical to :core:designsystem and :feature:settings, where each was derived from a real failure.
tasks.withType<Test>().configureEach {
    jvmArgs(
        "--add-exports=java.base/jdk.internal.access=ALL-UNNAMED",
        "--add-opens=java.base/java.io=ALL-UNNAMED"
    )
}

// Committed baselines for this module: src/test/screenshots.
roborazzi {
    outputDir.set(layout.projectDirectory.dir("src/test/screenshots"))
}

// The independent official-DSH workspace container. It owns the WebView host and the outer MCA
// shell only. It deliberately has no dependency on the app, any other feature, the runtime
// implementation or the model gateway: DshRuntimeClient (core:dsh-contract) is injected by the
// app composition root. It must never construct the Node host or a second runtime.
dependencies {
    implementation(project(":core:dsh-contract"))
    // 分享进入要走无障碍输入通道：DSH 的编辑器忽略页面里的合成事件。
    implementation(project(":core:dsh-a11y"))
    implementation(project(":core:designsystem"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.core.ktx)
    implementation(libs.kotlinx.coroutines.android)
    // Second web kernel. The artifact is ABI-specific and large; the kernel is only used when
    // GeckoView can actually initialise on this device, otherwise the host keeps the system
    // WebView. See DshWebKernel.
    implementation(libs.geckoview.arm64.v8a)
    // ADB wireless pairing needs certificate TLS plus the RFC 5705 exporter; JSSE offers neither.
    implementation(libs.bouncycastle.bctls)
    implementation(libs.bouncycastle.bcprov)
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    // Golden screenshots: :feature:dsh-workspace:recordRoborazziDebug / :feature:dsh-workspace:verifyRoborazziDebug.
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.roborazzi)
    testImplementation(libs.roborazzi.compose)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    // The container manifest parser reads JSON with org.json. On the JVM that class is a throwing
    // stub, so the parser tests use the real artifact instead of mocking the format.
    testImplementation("org.json:json:20240303")
    debugImplementation(libs.androidx.compose.ui.tooling)
}
