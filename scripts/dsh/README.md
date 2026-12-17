# scripts/dsh - Android DSH payload staging

This directory stages the official DeepSeek Harness (DSH) Android payload that
`core:dsh-runtime` installs and executes. It contains **scripts and audit metadata only**:
payload binaries are never committed.

## Provenance

| Item | Value |
| --- | --- |
| Kernel package | `@deepseek-ai/dsh` `0.3.0-rc.3` (MIT), revision `npm-0.3.0-rc.3`; repo `deepseek-ai/deepseek-harness` |
| Kernel payload source | Official npm closure: 386 `@deepseek-ai/*` packages (all `0.3.0-rc.3` except 9 `versionExceptions`) + 254 third-party packages, plus 18 local patches (`scripts/dsh/patches/` + `pins.json`) and 5 `@mca/dsh-tool-*` tool packages. **Not** derived from the reference APK |
| Payload archive | `core/dsh-runtime/src/main/assets/dsh/payload.zip` (git-ignored): 42,547 file entries, 219,679,791 bytes, sha256 `8de27f26d7cd24e46f55d0a4980e5714a91277a63bbb52573c7124626a9124f4` |
| Known differences | 18 (17 `modify` + 1 `added`); unaccounted 0; 6 zero-byte placeholders; `merge-conflict` 0; `mobile-adaptation` 0 |
| Reference overlay | `dshhome/cordis.patch.yml`, 7,232 bytes, sha256 `ce62c0180619ec0649ae5932713377cab23486b5fd84c56a191fdbbaa62ba36e`; reference only, not seeded into the runtime home |
| Runtime | Termux Node 26.15.0, libc++ 30, ICU 79.1 and OpenSSL 4.1.1 from termux-node-lock.json. Other runtime files come from the v0.5.0 baseline. |
| Reference APK | `DeepSeekHarness.apk`, 162,006,797 bytes, sha256 `c324272bff00e8cce06e0baa2ebb9b88e524a5d246e06f8cb55d39df7c66dafa`, `woaiys3/deepseek-harness-android-app` release `v1.20.1` — read-only source of the unchanged runtime only |

The Android app is reference material, not official DSH Android support. Its Launcher keeps
`targetSdk 28` because it executes Node from writable app storage; MCA stays on
`targetSdk 36` and executes the Node ELF from `nativeLibraryDir` instead (proven by the R01
probe, see `E:\tmp\dsh-runtime\evidence`). The reference APK's own `cordis.patch.yml`
(`danger-full-access` + `approval: never` + Android bridge plugins) is **not** shipped into the
MCA runtime home; MCA seeds its own overlay.

**Android runtime update after v0.5.0.** Node 26.15.0 satisfies the pinned DSH
engine range `^24.22.3 || >=26.13.1`. Device acceptance is pending. To reproduce
the runtime from the published v0.5.0 APK, extract `assets/dsh/payload.zip` as
`base.zip`. Download the pinned URLs from `termux-node-lock.json` as
`debs/<package>.deb` (including `libc++.deb`). Run from the repository root.

```powershell
python -B scripts/dsh/termux_node.py --base base.zip --debs debs --out candidate
```

The tool checks the baseline and all five package digests before producing a
new archive and JNI executable. Stage both in the corresponding
`core/dsh-runtime/src/main` paths (`assets/dsh/payload.zip` and
`jniLibs/arm64-v8a/libdshnode.so`). Retain the installer manifest from the
base APK and run the relock commands below to refresh its Node and archive
metadata. Use the **updated** candidate archive for subsequent npm rebuilds.
The signed release script checks the actual APK with `termux_node.py --apk`.

**Retired tool packages.** The five `@deepseek-ai/dsh-tool-*` Android packages (`-android`,
`-shizuku`, `-accessibility`, `-vscreen`, `-browser`) are retired: the public registry never
published them, so a payload built from the official npm closure cannot carry them. The payload
ships five `@mca/dsh-tool-*` packages instead; the runtime installs them into
`profiles/web/node_modules` and the overlay declares them (`mca-tool-*` rows). The model-facing
tool contracts are unchanged (`third_party/mca-dsh/packages/`).

**Reference overlay vs runtime overlay.** `dshhome/cordis.patch.yml` is the reference overlay
recorded in the payload (`payload-sources.json`); the runtime home overlay is generated per
host generation by `DshOverlayComposer` and is **not** seeded from this file. The 0.3.0-rc.3
reference overlay was validated by composing it with the real cordis include (245 ids including the profile patch,
0 warnings). It keeps the advisory shell shape (`bash-sandbox` disabled + `bash-local`
inserted), defaults `permission` to `workspace-write` with `approval: ask`, and explicitly
disables the desktop-only telemetry rows.

**Current build / verification (2026-12-17).** The current 0.3.0-rc.3 development payload is **not** staged
from the reference APK. It is assembled from the official npm closure by
`scripts/dsh/build-payload.py --apply` (`--npm-root` = the installed 0.3.0-rc.3 closure,
`--runtime-from` = the updated candidate for `runtime/`; 18 patches applied from
`scripts/dsh/patches/`), then installed and re-locked with `scripts/dsh/relock-payload.py
--apply`. `python scripts/dsh/build-payload.py --check --npm-root <official 0.3.0-rc.3 closure>`
and `python scripts/dsh/relock-payload.py --check` both report `CHECK OK`. `stage.ps1` (below)
remains the legacy reference-APK staging front-end: it extracts a payload from a reference APK
(or an already-built `-PayloadZip`), and its static `$executables` list still marks `bin/git`
and `git-remote-http(s)` as `required = $true`, which the npm-built payload does not carry (six
0-byte placeholders, no git/python ELF). It therefore fails closed on the current payload until
that script is updated — a known limitation, not the verification path. See the `2026-12-17
内核升级` section of `docs/architecture/DSH_PAYLOAD_PROVENANCE.md` for commands, change list and
unverified items.

## Web preset compaction after v0.5.1

Web presets load their own compaction plugin with the host instance disabled.
For the `mca` provider the Android patch reserves one quarter of the available
message budget, up to 8,192 tokens, when the preset leaves headroom unset.
The implicit summary cap is 8,192 tokens. Explicit policies and the configured
context and completion budgets remain in force.

Run the regression with Node 24.19 or newer and Python. It loads the original
plugin and the copy from the packaged archive with the same npm dependencies.

```powershell
node scripts/dsh/test-compaction.mjs scripts/dsh/npm/node_modules core/dsh-runtime/src/main/assets/dsh/payload.zip
```

## Command

Current payload (0.3.0-rc.3) is assembled from the official npm closure, not extracted from the
reference APK:

```powershell
# Install the locked packages into scripts/dsh/npm/node_modules, replacing any previous install.
npm ci --prefix scripts/dsh/npm --ignore-scripts --omit=dev --os=android --cpu=arm64
# Audit the installed packages against payload-sources.json (read-only).
python .\scripts\dsh\build-payload.py --check --npm-root scripts/dsh/npm/node_modules

# assemble a candidate archive from the closure + scripts/dsh/patches; runtime/ is reused from
# the updated candidate because npm does not publish the Termux bionic node/rg/curl + runtime/lib
python .\scripts\dsh\build-payload.py --apply --npm-root scripts/dsh/npm/node_modules `
    --runtime-from candidate/payload.zip --out <candidate.zip>

# after payload-sources.json and the packaged payload are updated, refresh lock + manifests
python .\scripts\dsh\relock-payload.py --apply
python .\scripts\dsh\relock-payload.py --check
```

The legacy reference-APK staging front-end (still the path documented by the emitted layout
below; see the known stage.ps1 limitation in the Provenance section):

```powershell
# from the repository root; JAVA/SDK not required for staging
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\dsh\stage.ps1 `
    -Apk E:\tmp\dsh-runtime\DeepSeekHarness.apk
```

Optional:

```powershell
# stage from an already-extracted payload.zip
... -PayloadZip E:\tmp\dsh-runtime\payload.zip

# re-pin payload-lock.json after auditing a NEW source build (never do this to silence a mismatch)
... -UpdateLock

# additionally extract the full payload tree to third_party/dsh/payload for inspection
... -Extract
```

stage.ps1 fails closed on:

- a missing required executable (`node`, `rg`, `curl`, `git`, `git-remote-http(s)`),
- an executable that is not an ELF file,
- any sha256/size/version difference against `scripts/dsh/payload-lock.json` (unless
  `-UpdateLock` is explicitly passed after re-audit),
- a failed copy of the payload archive into the module assets.

## Emitted layout

```
core/dsh-runtime/src/main/assets/dsh/payload.zip      # official payload (git-ignored)
core/dsh-runtime/src/main/assets/dsh/MANIFEST.json    # runtime sha256 manifest (git-ignored)
core/dsh-runtime/src/main/jniLibs/arm64-v8a/           # ELF executables renamed lib*.so (git-ignored)
  libdshnode.so            <- runtime/bin/node
  libdshrg.so              <- runtime/bin/rg
  libdshcurl.so            <- runtime/bin/curl
  libdshgit.so             <- bin/git
  libdshgitremotehttp.so   <- git/libexec/git-core/git-remote-http
  libdshgitremotehttps.so  <- git/libexec/git-core/git-remote-https
  libdshpython.so          <- python/bin/python3.14
third_party/dsh/MANIFEST.json   # source/version/sha256/sizes/licenses (git-ignored)
third_party/dsh/FILES.tsv       # full payload file list for audit (git-ignored)
scripts/dsh/payload-lock.json   # committed pin: apk/payload/executables/critical-file sha256
```

**Measured warning (updated 2026-12-17) about the five `libdshgit*` / `libdshpython` rows above.**
The *native-library layout* lists them because `stage.ps1` maps those names unconditionally, but
the payload this project actually ships (kernel `0.3.0-rc.3`, `payload.zip` sha256 `5ae1a242…`,
42,547 entries) contains **no** `bin/git`, `git/libexec/git-core/git-remote-http(s)` or
`python/bin/python3.14` entry to link them against. `scripts/dsh/payload-lock.json` therefore pins
only three executables (`node`, `rg`, `curl`), and
`DshAndroidRuntimeAssembly.prepareLinkFarm` skips a mapping whose payload parent directory does
not exist. Do not read the listing above as "the payload carries git and python3.14"; it does not.
`bin`, `git`, `npm`, `pnpm`, `python` and `rish` are six 0-byte *file* entries in the archive
(`placeholderEntries`), not directories.

`PackageManager` extracts `jniLibs/*/lib*.so` into `app.info.nativeLibraryDir` at install
time, which is outside the writable app home and therefore executable on `targetSdk 36`.
Everything else (the kernel tree, `runtime/lib/*.so`, `dshhome` template) is extracted from
`payload.zip` into `files/dsh/payload` and either read or `dlopen`ed; it is never `exec`ed.

The app assembly creates symlinks `files/dsh/payload/bin/<tool> -> <nativeLibraryDir>/libdsh<tool>.so`
so PATH-based tool spawns (Node child processes) resolve to an executable location.

## Executable command dispatcher (D11)

	argetSdk 36 cannot execute the payload's own `/system/bin/sh` wrapper scripts
(in/bash, in/npm, in/npx, in/pnpm, in/pip, in/python) from app storage, so
those names need an executable that lives in 
ativeLibraryDir. src/main/cpp/dsh_cmd.c is that
dispatcher: it maps its own rgv[0] to the real entry point (node + 
pm/bin/npm-cli.js,
pnpm/bin/pnpm.cjs with the copy-import flag, <python> -m pip, or /system/bin/sh with
bash-only leading options stripped) and execs it. It is an executable ELF, which AGP's
externalNativeBuild does not package, so it is built and staged separately:

`powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\dsh\build-exec-dispatch.ps1
# optional: -NdkRoot <path>, -CheckOnly (build + verify, do not stage)
`

The script compiles the C with the project's NDK for rm64-v8a, verifies the result is an
ET_DYN executable with the /system/bin/linker64 interpreter, then copies it to
jniLibs/arm64-v8a/libdshcmd.so (git-ignored, like the payload ELFs).

Runtime side:

- DshNodeCommand.environment exports DSH_PAYLOAD_DIR so the dispatcher resolves the JS/Python
  entries without guessing;
- prepareRuntimeLinks should link in/{npm,npx,pnpm,pnpx,pip,pip3,bash} to
  libdshcmd.so (without those links the dispatcher is packaged but not reachable, and the
  closure reports those names as typed-blocked rather than pretending they work);
- DshCommandClosure reports the whole closure (DIRECT / NODE_SCRIPT / PYTHON_MODULE /
  DISPATCHER / BLOCKED(reason)) and never claims GNU bash: in/bash is a sh compatibility
  layer (gnuBash=false).

## Android Landlock sandbox runner (D01)

The pinned payload ships the official `bash-sandbox` / `sandbox-local` seam but no Android
Landlock launcher, so the reference overlay disables `bash-sandbox`. MCA supplies the missing
platform runner as an executable PIE and passes it through the official provider's
`runnerCommand`; the payload bytes and `payload-lock.json` are not changed.

```powershell
powershell -NoProfile -ExecutionPolicy Bypass -File .\scripts\dsh\build-sandbox-runner.ps1
# optional: -NdkRoot <path>, -CheckOnly (build + verify, do not stage)
```

It compiles `core/dsh-runtime/src/main/cpp/dsh_sandbox.c` for `arm64-v8a`, verifies the
ET_DYN/linker64 contract, and stages `jniLibs/arm64-v8a/libdshsandbox.so` (git-ignored). The
seeder runs its `--probe` before composing the overlay:

- usable kernel: keep official `bash-sandbox`, configure `sandbox.runnerCommand`, omit
  `bash-local`, record `# mca-sandbox: kernel`;
- unusable/missing: disable `bash-sandbox`, insert `bash-local`, record
  `# mca-sandbox: advisory (reason)`.

The fallback is deliberately honest: without the kernel runner the UI must not claim workspace
isolation. Device acceptance is in `artifacts/dsh-v2/verification/LANDLOCK-WORKSPACE-WRITE.md`.

## Real PTY (D12)

src/main/cpp/dsh_pty.c implements a real POSIX PTY (paired posix_openpt/grantpt/unlockpt/
ptsname_r, setsid+TIOCSCTTY, 	ermios, TIOCSWINSZ, bounded SIGTERM/SIGKILL stop) and is
built as libdshpty.so by the module's externalNativeBuild. DshPtyNative loads it lazily; a
missing/broken library is a typed NATIVE_LOAD_FAILED, and DshTerminalFactory then reports
PIPE_FALLBACK (no isatty, no resize, no SIGWINCH, no job control) instead of pretending to be
a terminal. The real PTY is unverified without an arm64 device.

## Licensing

The manifest lists the full dependency closure with licenses. Notes that need review before
public distribution:

- `readline` (GPL-3.0) and `git` (GPL-2.0) are included in the reference payload.
- The reference payload's `python/npm/pnpm` **wrapper scripts** cannot be executed from
  writable app storage on `targetSdk 36`; only the ELF executables above are mirrored. Node,
  `rg`, `curl`, `git` and `python3.14` need their wrapper scripts re-implemented as symlinks or
  native executables before those tools can run from DSH on MCA.
- DSH itself is MIT; the reference Android app is MIT (its `vscreen` LGPL parts are not used
  by MCA).

## D24 closure upgrade device acceptance

`closure-upgrade-acceptance.ps1` and `D24-CLOSURE-UPGRADE-ACCEPTANCE.md` verify the candidate ->
trial -> stop-proof -> recovery path on a real device. A same-version candidate is materialised
**on the device** from the APK's own verified payload archive by the debug-only staging source
(`app/src/debug`, absent from release variants); nothing is hand-crafted through `adb push`/`run-as`.
The trial itself is started from the DSH console, because no API/agent entry may start an upgrade.
The checklist is **NOT RUN** in the authoring slice and only reports PASS from captured evidence.

