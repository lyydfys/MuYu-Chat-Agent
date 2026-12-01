plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

android {
    namespace = "com.muyuchat.feature.chat"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
        // Compose UI 测试（androidTest）跑在真机/模拟器上。加这一行的原因见 Test 注释：
        // 本模块的交互（卡片按钮、审批动作）此前只能靠 `adb input tap` 验证，命中率不稳定；
        // Compose 测试能确定性地点击并断言回调。
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        unitTests {
            // Robolectric 渲染真实 Compose 表面，需要本模块 debug variant 的合并资源与 manifest；
            // 与 :feature:settings 的 golden 测试同一套配置，语音字幕读到的 stringResource 才真实。
            isIncludeAndroidResources = true
        }
    }
}

// JDK 21 module access for Robolectric -- 与 :feature:settings / :core:designsystem 完全相同的
// 两个 flag，原因见这两个模块的 golden/GOLDEN.md §5.2：
//  * --add-exports java.base/jdk.internal.access：Robolectric 的 FileDescriptorInterceptor 反射调用
//    SharedSecrets.getJavaIOFileDescriptorAccess()，API 36 的 application setup 会走到这里。
//  * --add-opens java.base/java.io：同一个 interceptor 用 setAccessible 读 FileDescriptor 私有字段。
// 只作用于本模块的 test worker，不改变生产 APK，也不影响同模块既有的纯 JVM 单测。
tasks.withType<Test>().configureEach {
    jvmArgs(
        "--add-exports=java.base/jdk.internal.access=ALL-UNNAMED",
        "--add-opens=java.base/java.io=ALL-UNNAMED"
    )
}

// G00/Q01: Compose compiler reports + metrics for stability/jank triage (diagnostics only; the
// emitted runtime behavior is unchanged). `-Pmca.composeCompilerReports=false` skips generating
// them for a build that only needs an artifact; the default keeps them enabled.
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

dependencies {
    implementation(project(":core:designsystem"))
    implementation(project(":core:engine"))
    // 聊天侧的 Agent 展示投影与加载端口放在中立模块：app 的数据层实现这些端口，
    // 于是既不 import feature:chat（Rule 12），也不迫使 chat 读取 agent 域契约。
    implementation(project(":core:chat-agent-surface"))
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation("org.jsoup:jsoup:1.18.3")
    testImplementation(libs.junit)
    testImplementation(libs.json)
    testImplementation(libs.kotlinx.coroutines.test)

    // Compose UI 测试：真实渲染 + 确定性点击，替代 adb input tap 的不稳定验证。
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.ext.junit)
    debugImplementation("androidx.compose.ui:ui-test-manifest")

    // 离线渲染证据：JVM 上的 Robolectric 真实渲染 Compose，不需要设备/模拟器。
    // 语音控件（按住说话）此前只有 androidTest，而验证设备 98a37aa7 不在 adb 上；把
    // createComposeRule 引入 test 源集后，partial/提示的语义树可以离线断言。
    // 依赖集与 :feature:settings 的 SettingsSpeechModelsCardUiTest 完全一致（同一版本的
    // Robolectric/Compose test artifact），因此离线构建不需要下载任何新产物。
    testImplementation(platform(libs.androidx.compose.bom))
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.androidx.test.ext.junit)
    // ui-test-junit4 提供 createComposeRule / onNodeWithText；ui-test-manifest 只声明宿主
    // ComponentActivity，作为 testImplementation 合并进单测 manifest，不进生产 APK。
    testImplementation("androidx.compose.ui:ui-test-junit4")
    testImplementation("androidx.compose.ui:ui-test-manifest")

    // 离线解析对齐：ui-test-junit4 的 android 变体请求 espresso-core 3.5.0，而 3.5.0 依赖的
    // androidx.test:runner:1.5.0 不在本机构建缓存里（--offline 会失败）。:feature:settings 的
    // 同一套测试依赖因为 roborazzi-core-android 顺带把 espresso-core 抬到 3.5.1（runner 1.5.2
    // 已缓存），所以它能离线跑。本模块不需要 roborazzi，只用一条版本约束做同样的对齐；
    // 断言全部走 Compose semantics，不使用 espresso。若之后缓存补齐可删掉这条约束。
    constraints {
        testImplementation("androidx.test.espresso:espresso-core:3.5.1")
    }
}
