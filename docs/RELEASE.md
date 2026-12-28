# Release Guide

MCA release APKs should be published through GitHub Releases, not committed to
the source tree.

## Build profiles

The standard local/debug validation APK is a complete dual-ABI package. Use
`docs/BUILD.md` or `scripts/build.ps1`; it must use
`-Pmca.abis=arm64-v8a,x86_64` and a configured QAIRT/QNN SDK. An arm64-only
APK is a deliberate public-release profile and must not be used as the local
debug/validation artifact.

## Signing

Create a local `signing.properties` file from `signing.properties.example`.
The file and keystore are ignored by Git.

Required keys:

```properties
storeFile=.signing/mca-release.jks
storePassword=...
keyAlias=mca-release
keyPassword=...
```

## Build an arm64 release APK

Use the repository root and the [build prerequisites](BUILD.md). The SDK root below must contain the QAIRT headers and runtime libraries. The separate Hexagon SDK must contain `incs`. Confirm signing configuration and use the same certificate as the installed release.

```powershell
$env:JAVA_HOME = '<jdk-21>'
$env:JAVA_25_HOME = '<java-25-runtime>'
$env:ANDROID_HOME = '<android-sdk>'
$env:MCA_QNN_SDK_ROOT = '<qairt-sdk>'
$env:MCA_HEXAGON_SDK_ROOT = '<hexagon-sdk>'
.\scripts\release.ps1 -OutRoot artifacts/releases/rc
```

If the JVM runs out of system memory during R8, append `-LowMemory` to the
release command. This limits the Gradle heap to 4352 MiB and the JVM to three
active processors. The build record includes the JVM arguments. All release
checks still run.

Wait for `RELEASE PASS`. The output folder contains the signed APK, checksum and audit directory. Keep the build record under `artifacts/release-build-records/` private. Inspect the signature, 16 KB alignment report, DSH assets, SPDX file, `libggml-hexagon-mca.so` and DSP libraries for v73, v75, v79, v81 and v85. The QNN runtime library list is separate. A successful Gradle task alone does not verify these artifacts.

## DSH component

The release APK contains the native executables, the baseline manifest and
`dsh-release.der`. Debug builds also include the payload for device tests.
The release script separates debug information from MCA's ARM64 libraries and
checks the allocated ELF sections before signing. Keep the symbols private.

Stage and verify the Android DSH payload before building. To export its signed
component, use Python 3.11+ with cryptography and the existing component signing
identity. Set `MCA_DSH_SIGNING_KEY` to the private key outside the checkout or
use the default `~/.mca-signing/dsh-release.pem`. Preserve a secure backup.
Losing this key requires a new app release with a new trust anchor.

```powershell
python scripts/dsh/component.py --out artifacts/releases/dsh-runtime --channel preview --revision 1
```

Increase the revision on each release within a channel. The signed index names
the package by the SHA-256 of its header. Keep the filename unchanged. Verify
local import and startup before distribution. Publish the matching `.mcadsh`
first and then `preview.index` or `stable.index` under the separate GitHub
release tag `dsh-runtime`. Keep the last working package available. HTTPS
mirrors must serve the same files. The download UI cannot work until the
artifacts are hosted. Keep the public app updater pointing at the MCA release.

Changes to Node, the native host or incompatible bridge APIs require an APK
update. Use the DSH console for trial and activation on installations already
managed by a committed closure. Ordinary installations retain one previous
signed package for rollback. A legacy installation without a cached package
needs its matching signed component to reinstall offline.

## Publish

1. Update the app version and increment the code. Run the full JVM test matrix, review skipped tests and check relevant native paths. Record any unverified surfaces and actual commands. Keep submodule revisions and patch evidence with the build.
2. Install the signed APK over the previous version on a device with existing data. Check cold start, re-entry, model inventory, chat, authenticated streaming, cancellation, unload and recovery. Record measurements and limitations separately for each backend.
3. Push the verified source commit. Create a draft GitHub Release targeting that exact commit. Attach only the signed APK and matching checksum from this run. Compare both asset sizes and SHA-256 digests with local files before publication.
4. Publish a stable tag only after acceptance. Confirm the release URL, tag commit and update discovery. Mark preview builds as prereleases. If a published binary needs a fix, increment the version and build again to keep existing downloads traceable.

The [v0.6.1 notes](releases/v0.6.1.md) identify a specific artifact. Follow the naming contract below for future builds.

## In-app update contract

The app checks the official `lyydfys/MuYu-Chat-Agent` GitHub Release from the
Runtime settings screen (automatically at most once per 24 hours, or manually).
This is client-side polling; it does not require FCM or a separate update
server. Only a non-draft, non-prerelease Release with a valid stable SemVer
tag is offered.

For the updater to recognize an asset, publish the signed APK and a checksum
alongside the Release:

```text
MCA-v<version>-arm64-v8a.apk
MCA-v<version>-arm64-v8a.apk.sha256
```

The current build also supports `x86_64` and a single ABI-neutral APK whose
filename has no ABI marker. ABI-specific assets must use the corresponding
marker; the updater never silently installs another architecture. The APK
must keep the same package name and release signing certificate, use a
`versionName` matching the tag (for example, tag `v0.3.0` and version name
`0.3.0`), and increment `versionCode`.

Before opening the Android installer, MCA validates the GitHub HTTPS asset,
SHA-256 (API digest or the `.sha256` sidecar), package name, version name, and
version code. Keep the Release body focused on user-facing update notes; it is
shown in the in-app update card.
