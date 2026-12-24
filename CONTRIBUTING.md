# Contributing

Thanks for your interest in MCA.

MCA is an Android local-first AI workspace with a stable signed release line.
Contributions should be small, focused, compatible with existing user data,
and easy to verify on the affected runtime.

## Mandatory Project Contract

Before changing code, read the [MCA architecture and maintainability hard lock](docs/architecture/MCA_PROJECT_HARD_LOCK.md).
It defines required ownership and dependency boundaries, feature and data compatibility,
UI preservation, verification, exceptions, and handoff evidence for maintainers and agents.
Existing architecture debt must not expand, and passing a scoped check is not proof of
complete production acceptance. Include the relevant evidence and unverified items with
each contribution.

## Development Setup

1. Install JDK 21 for Gradle and Android tasks. Install a Java 25 runtime and
   set `JAVA_25_HOME` when running LiteRT-LM engine JVM tests. Java source
   targets remain defined by the build scripts.
2. Install Android SDK, NDK, and CMake versions compatible with `gradle/libs.versions.toml`.
3. Clone with submodules:

```bash
git clone --branch enterprise-refactor --recurse-submodules https://github.com/lyydfys/MuYu-Chat-Agent.git
```

4. Follow [the build guide](docs/BUILD.md) for the standard dual-ABI debug package. Use [the release guide](docs/RELEASE.md) for signed ARM64 builds. Keep Gradle and native tasks sequential in one checkout.
5. Start with the [architecture map](docs/ARCHITECTURE.md). Include a regression test, affected runtime, data impact and rollback path. For documentation changes run `python tools/verification/check_current_docs.py`.

## Contribution Guidelines

- Keep changes scoped to one feature or bug fix.
- Do not commit API keys, model weights, personal paths, generated APKs, or build outputs.
- Do not vendor large model files into the repository.
- Prefer existing UI patterns and module boundaries.
- Add or update tests when changing shared parsing, download, storage, or native bridge behavior.
- Clearly label experimental device-specific inference changes.

## Local Image Generation

Local image generation is experimental. When changing image engine behavior,
please include:

- Device model and SoC.
- Model bundle name and component list.
- Image size, steps, thread count, and elapsed time.
- Crash logs or native output when applicable.

## Pull Request Checklist

- `git status` is clean except intended changes.
- No secrets or private paths are present.
- Submodules are not accidentally bumped.
- Build or focused tests were run, or the PR states why they were not.
