# Optional Agent kernel

The standard Android build uses the Kotlin implementation. It does not package
a Rust shared library. This directory is an input to the Gradle task even when
the optional kernel is disabled.

The experimental Rust workspace is separately licensed and is not included
in this source distribution. To build it, supply the licensed workspace here,
including its Cargo manifest, lockfile, crates and toolchain configuration.
Run the checks in `tools/agent-kernel/run-rust-checks.ps1` before enabling
`-PmcaWithAgentKernel=true`. The Android build also requires the matching NDK.
