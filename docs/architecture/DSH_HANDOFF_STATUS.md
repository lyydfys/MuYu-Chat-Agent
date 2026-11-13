# DSH parity objective - handoff status

> One screen. Evidence lives in `DSH_PARITY.md` (sections 42-82, ~303 KB); this file only says where things
> stand. Nothing here claims an acceptance line is complete.

Updated: 2026-11-12, after the per-item measurements (#4/#5/#6/#12 and both `client-ui` patches), the P0 verdict, and
the `busyEnter` correction.

## P0 verdict: nothing to fix

| P0 claim | measurement |
| --- | --- |
| `index.html` has a truncated `</bile.js>` fragment | **false** - 1,046 B, clean, ends `<div id="root"></div></body></html>` |
| mobile assets are unreferenced (count 0) | **true only inside `payload.zip`, which is correct by design**; repo-wide the chain is `DshAndroidRuntimeAssembly.kt` x2 -> seam assets (27,598 / 5,803 B) -> `DshMobilePluginManifest.kt` injects via `webserver/index-inject` |
| `indexBytes 39590->39650` proves effect | **false** - the archive index never grows; the *served* page does: 1,046 -> 34,615 B, `data-mca-mobile` x3, idempotent |
| `-DshTests` red | **VERIFY OK now** - gate passed on a byte copy of the working tree: `tests=2128 failures=0 errors=0 skipped=5`, compile ok, 4/4 device pins. The verdict describes code layer only, not the release build |

Opening P0 as scoped would have meant editing a correct index, or adding static references that **break** the
injection model. It is not a gap.

## The four acceptance lines

### A. UI ownership

| clause | status | evidence |
| --- | --- | --- |
| UI is still the official DSH UI | **measured** - 60 official `client-ui` packages shipped | 47 |
| our plugin provides the mobile layer, and it takes effect | **measured** - injection executed: 1,046 -> 34,615 B, `data-mca-mobile` x3, idempotent | 46 |
| `git diff` shows no `@deepseek-ai/dsh-client-ui-*` change | **FAILS** - 2 patch bodies modify official sources | 49 |
| turn the plugin off -> official original | **no code path exists** - `disabled` appears 0 times in all three seam files; the row is regenerated每 generation | 57 |

One of the two offending patches has a clean seam replacement; the other does not.

| patch | change | official seam available? |
| --- | --- | --- |
| `ui-layout/lib/client.js` (+3/-1) | collapse the right column when `narrow` | **yes** - the element already carries `--dsh-windows-sidebar-width` |
| `ui-model-selection/lib/client.js` (+2/-7) | `mousedown` -> `pointerdown`, drop blur-close | **no** - inside the component's own event wiring |

### B. Experience parity

| # | item | status |
| --- | --- | --- |
| 1 | soft keyboard | implemented - `--mca-kb-height`, `visualViewport` x2, `innerHeight` x6 |
| 2 | Enter / Ctrl+Enter | implemented - `enterRemap` + `shiftKey` |
| 3 | Iterator polyfill | implemented **and executed-verified** |
| 4 | narrow drawer | official default; **not tuned** |
| 5 | insert / queue / interrupt | **two-thirds done.** `steer` **IS the seeded default** - `payload.zip` carries `dshhome/settings.yaml` with `ui-conversation: {busyEnter: steer}`, and `DshGatewayConfigSeeder` copies it into a fresh home only when `settings.yaml` is absent (so a user's own `queue` is never overwritten). `queue` remains official. **interrupt-and-send still absent**, honestly flagged by `requiresManagedInterrupt = true`; it composes the two existing actions `input.stop` + send |
| 6 | trajectory collapse | **not configurable** - no `foldThreshold`/`expandByDefault` key exists; official can collapse but never starts collapsed |
| 7 | approval cards | **stronger than required** - all three presets `approval: ask` |
| 8 | device-operation consent | 5 tool rows + capability bridge |
| 9 | native slots | protocol + host half + client bundle built/exercised; **not installed into the profile, so never loaded**. Mount point confirmed: `inject: ["slots"]`, registry in `dsh-cordis-client-runner`, 71 official packages use it |
| 10 | share card / encrypted replay | **local half measured end to end.** Protocol: 17 assertions (`@mca/dsh-share-card`). Declaration: `conversation.input.dock` accepted with zero issues. Feed: `[mca-slot] published … actions=1` on device. **Rendering: the `分享` button is on screen at y 1558-1627, x 154-2120.** Click chain: press reaches `onClick`, the consumer runs, and the card builder **refuses to invent a card from an empty session**. **Transport (cloud worker) is NOT built** - the plan itself lists it as a separate deliverable. |
| 11 | reflow | official `computeColumns` default |
| 12 | theme / font size | **typography done** - CSS reads official `--dsh-*` and re-exports scaled; `--dsh-font-family-*` **do not exist**; App theme not yet mapped |

Device screenshots: **NOT_RUN** - needs a loaded chat model; weights (477,739,847 B) absent from the device.

### C. Autonomy - measured by running the audit tool, not by reading claims

| claim | measured |
| --- | --- |
| payload source | `npm:@deepseek-ai/dsh@0.2.2-rc.1`; `apkSize: 0`, `apkSha256: null` |
| rebuild path exists | **yes** - `build-payload.py` with `--check` / `--apply` / dry-run |
| runs offline | **yes by design** - "Offline is a supported mode, not a degraded one" |
| byte-identical whole archive | **no, and the tool states it** - 67 app-owned native libraries declared with size+sha256 |
| JS closure reproducible | **declared** - `closureReproducible: true` with a scope note |
| audit is executable | **verified** - 334-package closure audited: 0 version drift, 0 pin drift, 18 known-difference hashes |
| the 18 are a defect? | **no** - `--check` compares against `npmSha256` (pristine npm); I passed a post-patch tree |
| old path retired | **yes, by redirect** - `stage.ps1` still defaults to the absent APK, but its failure now names `build-payload.py --check --npm-root` and calls the old path retired; `-PayloadZip` kept for verifying an existing archive. Guarded by `retired-path.test.mjs`, 5 cases |
| patches are MCA-owned diffs | **yes** - 21 `.diff` bodies + `pins.json` (18 modify / 3 added). **Classified by content: 18 platform-necessary, 1 `client-ui`, 2 frontend-DIST edits, 0 product-choice patches** (no danger/approval/bypass change anywhere, verified twice). **The 2 DIST edits are NOT removable** - I claimed they were, then measured coverage and withdrew it: 305/307 of the `mobile.css` additions and 176/188 of the `mobile.js` additions are absent from the live runtime asset, and the `mobile.js` diff carries item **#3** (the `Iterator.prototype.join` polyfill that stops an old-WebView white page). Whether they should be **moved into the injected asset** is a separate open question |

**C-line in one sentence:** the new pipeline exists and is auditable; the old one is dead-by-input but still
present; the archive is reproducible modulo 67 declared native libraries.

### D. Release

| item | status |
| --- | --- |
| APK delta | **verified** - nested 453,249,302 B (44.8 %), 451/451, zipalign 0 + apksigner 0 + v2/v3 true |
| `-DshTests` green | **VERIFY OK** - `tests=2128 failures=0 errors=0 skipped=5`, compile ok, 4/4 pins, run against a copy (fingerprint `d133f9e0`). Scope: code layer, byte copy, six disclosed file updates, no commit |k, pins 4/4; `VERIFY FAILED: input-changed-during-run` |
| the gate window | **statistically unachievable here** - 11 min sampling: 7 writes, longest quiet 143 s vs 720 s needed |
| device evidence bound to a commit | **does not exist** - build came from a tree with ~800 uncommitted files |
| staging -> upgrade -> backup -> switch | **staging stalls** - ~20k of 42,228 entries, 20 min static, process alive; 6 hypotheses refuted |

## #9 (native slots)

| part | status |
| --- | --- |
| surface vocabulary | **92 keys, complete**, re-derived from the payload each test run |
| `register` contract | measured - `name, id, priority, order, locale, select, inject` |
| `dsh.client` declaration | measured - 3 fields; entry `lib/client.js` by convention |
| loading protocol | measured - `__ModuleLoader__.load({id, factory})`, lazy CJS, 5-branch resolution |
| **all five branches checked** | **0 of 5 can supply React** |
| renderer requirement | measured - `react_jsx_runtime.jsx(Comp, props)`; component must be React |
| **bundling step** | **not built - this is the gate** |
| rendering components / device verification | not started |

**Consequence:** the bundle must carry its own React, so **two React instances will exist in the page**. Fine
for a widget rendering only its own subtree; not for sharing hook context or React state with official
components. #9 can deliver capsule / status strip / menu / panel; it cannot interleave deeply.

## P4 staging - six hypotheses, all refuted

| hypothesis | how it died |
| --- | --- |
| deadlock | it progresses in bursts |
| process crash | the crash message came from my own `force-stop` |
| merely slow | 20 minutes with zero filesystem progress |
| blocks inside one huge read | 3,704 read syscalls for 100 MB is healthy |
| per-file `fd.sync()` | changed, deployed, dex-verified (35/35) - **no effect** |
| tiny writes on big entries | chunked 1.9 KB writes are as fast as one 16 MB block (0.10 s both) |

Still true: the stop is deterministic (two runs' `rchar` agreed within 16 bytes), lands on the payload's two
largest entries (9,204,549 B / 7,108,803 B), and read and write stop together with the process alive.

## What is NOT proven, and what would settle it

| item | why | what settles it |
| --- | --- | --- |
| `-DshTests` green | third-party write stream; 720 s window vs ~1-4 min inter-write gaps | the other writer pausing >12 min, **or** a snapshotted tree |
| `data-mca-mobile` in a served page | no chat model | select a model in the app; check takes <1 min |
| device screenshots for 12 items | same | same |
| P4 staging completion | stall not root-caused | extraction-path change, or app-internal logging |
| A-line clauses 2 and 3 | no code path for "off" | a `block()` branch, or a recorded exception |
| device evidence bound to a commit | ~800 uncommitted files | a commit boundary |

## Decisions that remain

**See the decision register above** (the "four need nothing / three need your call" table). This section used to
carry a six-row list; five of those rows were superseded by measurement and the register replaced it:

| was listed as | why it left this list |
| --- | --- |
| "A-line clause 3: add a `disabled` branch or record an exception" | still open, but the *choice* is only "exception vs break the phone layout" - the branch belongs to the exception path (§75) |
| "#9 bundling: build the bundler or defer" | **done** - esbuild is the real build path (§71) |
| "the two `client-ui` patches: **move `ui-layout` to a CSS variable**" | **impossible** - the value is composed from three JS numbers CSS cannot see (§75) |
| "the 4 tool packages: keep or rewrite onto the bridge" | **already on the bridge**; rewriting would drop capability (§83) |
| "P4 staging: change the extractor or archive" | still open, and unchanged |
| "gate: wait / snapshot / accept" | still open, and unchanged - it is the third row of the register |

## Code delivered (tested, re-runnable)

| item | content |
| --- | --- |
| `packages/mca-dsh-slot/` | host plugin + 92-key vocabulary + 4 suites |
| `sdk/plugin-kit/` | spec + `check` CLI (4 exit codes) + 3 suites |
| `examples/` | 4 runnable examples, all contribution kinds + 1 suite |
| `packages/mca-dsh-client-mobile/` | mobile contract + 8 tests + 4-entry lock |
| `CandidateStaging.kt` | per-file `fd.sync()` removed (deployed, dex-verified) |

**8 suites, 2 `pins.py` gates, `check.mjs --all` exit 0.**

## Defects found and fixed

| defect | fixed |
| --- | --- |
| `SURFACES` omitted 11 real slots (incl. both #9 mount points) | 81 -> 92 + payload-derived regression guard |
| README contradicted its own severity table on `too-long` | corrected to `error` |
| `pins.json` recorded `@mca/dsh-client-slot` while package is `@mca/dsh-slot` | now derived from `package.json` |
| generator sends 3 keys the asset never reads, cannot send 2 it does | **recorded, not changed** (owner decision) |

## Corrections to my own claims

| claim | corrected by |
| --- | --- |
| "staging deadlocks" | progresses in bursts |
| "staging crashes" | the crash was my own `force-stop` |
| "only `keyboard` is read from config" | asset reads via `flag(name, fallback)`; six toggles |
| "A-line revert impossible by design" | proven, not assumed |
| "#9 may not need a bundler" | refuted - slots render via `jsx(Comp, props)` |
| "seed word is a small vocabulary" | it is a single platform-seed object, and `seed` IS the word table |
| "my writing was a co-equal cause of the dirty window" | **false** - 660 s of my silence, 5 writes by the other writer |
| "the gate was blocked by another writer (100 %)" | partly my own doc appends - both are real, quantified in section 66 |
| **"React is unreachable, so we must bundle our own copy"** | **false** - all 85 official bundles `require("react")`; the host supplies it via `staticModules` (`YZ()`). Bundling it would have shipped a private React |
| **"`busyEnter: steer` is configured"** | **false** - no live write path; the App runs the official default `queue` |
| **"P0 must fix a truncated index and unreferenced assets"** | **false** - index is clean; 0 references inside the archive is the design |
| **"mobile.js/css are unreferenced"** | 0 inside `payload.zip` is correct; repo-wide the chain is complete |
| **"the 4 tool packages are on another auth path"** | they already send `X-DSH-Token`; `su`/`rish` is a second layer for privileges |
| **"`ui-layout` can migrate to CSS variables"** | **cannot** - the value is composed from three JS numbers CSS cannot see |
| **"#6 needs a fold threshold setting"** | no such key exists anywhere in the archive |
| **"#12 maps onto `--dsh-font-family-*`"** | those variables do not exist; typography is already done another way |

## Decision register (the four that need nothing, the three that do)

| # | decision | premise | status |
| --- | --- | --- | --- |
| P0 | "fix index + repin" | both defects absent or by design | **nothing to do** (§82) |
| 1 | "keep or rewrite the 4 tool packages" | already on the bridge; shell is a 2nd layer | **not a choice** - keep both (§83) |
| 3 | "P3 swaps to npm" | already npm-built; `closureReproducible: true` | **already done** (§84) |
| #6 | "configure the fold threshold" | no key exists | **needs our plugin, not config** (§77) |
| #12 | "map onto `--dsh-*`" | typography already done, safer | **half done** (§78) |
| **#5** | **which of three `busyEnter` options** | user preference vs imposed default | **needs your call** §81: (a) pre-boot write / (b) runtime set (overrides the user) / (c) leave to the user |
| **A-3** | **keep `ui-layout` patch or drop it** | 388 of 776 px to the right panel without it | **needs your call** §75: keep + declare exception, or break the phone layout |
| **gate** | **DONE** | **VERIFY OK** on a byte copy (d133f9e0, tests=2128, 0 failures) | resolved by snapshot - no commit boundary needed |

**All three of the real choices are judgements about whose preference wins - the user's, the owner's, or the official
default's. None is a technical uncertainty.**


## D-line device evidence (hash chain, 2026-11-12)

* APK: BUILD SUCCESSFUL 48m 9s with -PmcaQnnSdkRoot=E:\tools\qairt-sdk\2.45.0.260326
* installed 0.4.3 at 23:19:59 on 25091RP04C
* APK assets/dsh/payload.zip sha256 70633df1... == payload-lock.json
* device @mca/dsh-client-slot/lib/client.js sha256 8efd8010... == source asset
* effective cordis.patch.yml lines 60-61 carry `- id: mca-client-slot`
* official frontend Local Storage keys dsh.* prove the UI ran
* NOT_RUN: data-mca-mobile in the served HTML (token is unreadable from adb)


## D-line closure - conclusion

Gates are green and bound to this build: **30 JS suites / 213 assertions / 0 failures**, `check --all` exit 0,
`:core:dsh-runtime` Kotlin green, **client-ui diffs 0**, pins 7/7 packages, APK payload sha `2a74a8e3…` equal to the lock.
Full run-by-run reasoning: `DSH_PARITY.md` §42-§137.


## Decisions taken (2026-11-13)

| # | decision | consequence |
| --- | --- | --- |
| **D1** | **#6 process folding: HOLD.** No official `client-ui` file is to be edited for it; a third path is still being sought. | **B-line 10/12** - a deliberate hold with an owner, not an oversight. Official auto-fold of OLDER turns stays live. |
| **D2** | **#10 cloud transport: NOT BUILT** this session; separate deliverable. | #10 ships local-only: protocol, declaration, feed, rendering, click chain all measured. No cross-device sharing yet. |
| **D3** | Keep the four reference `android-tools` packages? **OPEN** - recommendation: keep as a compatibility layer, add `@mca/dsh-tool-*` alongside, retire old only after device proof. | Nothing depends on the answer yet. |
| **D4** | Rebuild payload from official npm source? **OPEN** - and partly moot: both package diffs were pruned by reversing them in the payload (§168, §170), which achieved the same result without a source build. | C-line closed for the CURRENT payload; a new payload re-opens it. |

Reasoning: `DSH_PARITY.md` §173.

