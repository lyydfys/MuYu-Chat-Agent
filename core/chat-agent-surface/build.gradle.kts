plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.kotlin.android)
}

android {
    namespace = "com.muyuchat.core.chat.agent.surface"
    compileSdk = libs.versions.compileSdk.get().toInt()

    defaultConfig {
        minSdk = libs.versions.minSdk.get().toInt()
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

// The one boundary that lets "agent work happens inside a conversation" stay architecturally clean.
//
// The chat renders agent turns and the app owns the Room projections that feed them. Two facts made
// that arrangement violate Rule 12 (app/agent/** must not import feature:chat) as soon as it shipped:
//
//   * `app/.../agent/projection/*Loader.kt` implements the chat's loader ports, so it had to import
//     `com.muyuchat.feature.chat.*` — the app data layer reaching into a UI module;
//   * moving those types into `core:agent-contract` instead would force `feature:chat` to read the
//     agent domain contract, which its own KDoc forbids ("feature:chat is downstream of it").
//
// A neutral module resolves both directions: only display projections and `suspend`-only ports live
// here, with no Compose, no Android, no Room and no knowledge of either side's internals.
//
// This module must stay platform-free (no android/androidx/compose imports) and hold no behaviour:
// every function here is a pure projection or a one-method port.
dependencies {
    implementation(libs.kotlinx.coroutines.core)
    testImplementation(libs.junit)
}
