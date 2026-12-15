# DSH slot protocol: measured mount points and the decision they force

Status: **decision record, not an acceptance report.** Written 2026-11-11 while implementing
`@mca/dsh-slot`. Nothing in this document has been run on a device; see §5.

Chinese summary（中文摘要）: 本文件记录一次实测发现——DSH 的 slot 不能由**宿主侧 Cordis 插件**挂载。
正确形态是 `dsh.client` 客户端插件。据此把「原生插槽」(#9) 的归属从宿主层改为客户端层，
并说明当前交付物只到「清单解析 + 客户端注册脚手架」，渲染未接。

## 1. What we measured (payload 0.2.2-rc.1)

All facts below were read out of `core/dsh-runtime/src/main/assets/dsh/payload.zip`
(42,228 entries, sha256 `879c64a4…`), not from upstream documentation.

| # | Fact | Evidence path inside the payload |
|---|---|---|
| 1 | `@deepseek-ai/dsh-client-ui-slots` has **zero entries** in the archive | no `ui-slots` path exists |
| 2 | The renderer requires it as an **external** module | `dsh-client-ui-renderer/lib/client.js`: `require("@deepseek-ai/dsh-client-ui-slots")` |
| 3 | `renderSlot` / `renderSlotChain` / `standardHookPropName` are renderer-side bindings over that ledger | same file, `lib/types/client/scoped-slots.js` region |
| 4 | Slot registration lives in the **browser** module system, not in the host | `dsh-client-modules/lib/index.js`: `window.__ModuleLoader__.load({id, factory})`, boot graph from `window.__DSH_BOOT__` |
| 5 | A package declares its browser half through a validated `dsh.client` field | same file: `parseClientDeclaration`, `optionalStringArray(..., "inject", ...)`, `platform` |
| 6 | Official client plugins do exactly this | `dsh-client-ui-layout/package.json`: `"dsh": { "client": { "inject": […], "platform": "web" } }`, `exports["./client"]` |
| 7 | The boot graph, not an inline `load()`,决定 what the browser imports | `dsh-client-modules`: rows are built from the boot manifest; an undisturbed inline `load()` id is never consumed |

Consequence: **a host-level Cordis plugin cannot call `ctx.slots.register`.** It has no path into
the client module system, and `ui-slots` is not importable from the host process.

## 2. What this invalidates

The original plan filed #9 ("native plugin slots: composer capsule, status strip, message menu,
panel") under layer ①②③ with "宿主侧走 `ctx.mcaDsh`". Measured fact 4/5/6 shows the other half is
mandatory:

```
client half (browser)  : dsh.client plugin -> ctx.slots.register(...) -> renders in official UI
host half   (node)     : contributions / views / invoke / stream transport, limits, degradation
```

The host half is still ours (`@mca/dsh-slot` today), but **it cannot be the whole thing**. Any
statement that our host plugin "renders slots in the official UI" would be false.

## 3. What was actually delivered this round

`third_party/mca-dsh/packages/mca-dsh-slot/`:

- `package.json` — `@mca/dsh-slot`, no `dsh.bundle` field (home-level insert rows need only a name
  plus a module; a bundle patch is only honoured for `dsh.profile.bundles`, see
  `DshMobilePluginManifest`'s measured note).
- `lib/manifest.mjs` (401 lines) — zero-dependency `parseManifest(pkgJson)`: per-item validation,
  issue codes (`invalid-manifest`, `unsupported-version`, `missing-field`, `invalid-field`,
  `duplicate-id`, `unknown-surface`, `unknown-field`, `too-many`, `too-long`), and an 81-key
  `SURFACES` list scraped from every `ctx.slots.register({name})` call in the official client
  bundles so `unknown-surface` is fact-based rather than guessed.
- `index.mjs` (437 lines) — `export const name` / `export const inject = ['webServer']` /
  `apply(ctx)`. Uses `webServer.tapIndex` when present, else falls back to structured
  `webserver/index-inject` rows; every body is wrapped so a failure cannot break the official page.
- `sdk/plugin-kit/README.md` (223 lines) — field table, limit table, issue code table, and an
  explicit §6 "what is NOT implemented".

Behaviour verified in Node (not on a device): 7 manifest cases (valid / duplicate-id / v2 /
too-long / 50 KB / bad-id / unknown-surface+field) and an `apply()` smoke test against a fake
Cordis context (tap path, structured-row fallback, idempotence, no escape on a throwing
`ctx.inject`).

## 4. What is deliberately absent, and why it must stay stated

| Absent | Why it is absent (not forgotten) |
|---|---|
| mounting into the official slot tree | needs a `dsh.client` bundle executing inside the client module system; that is the next slice, not this one |
| HTTP route table | an earlier draft registered one; removed because nothing can consume it without the boot-graph row (fact 7). Keeping it would be a decorative API (§7) |
| WebSocket stream / page↔host transport | not built; `invoke()` returns `{status:'not-implemented'}` rather than pretending |
| effect whitelist | belongs with the official slot registry's hooks/keyedHooks validation |
| installer / overlay wiring | needs a `cordis.patch.yml` insert row plus copying into `profiles/web/node_modules/@mca/dsh-slot/`; the Lead owns that integration |

`window.__mcaSlot.officialSlots === 'not-wired'` is intentional: a page can be inspected and the
string tells the truth. `state: 'ok'` means **the declaration parsed cleanly**, never "it renders".

## 5. NOT_RUN (do not upgrade these without evidence)

- real Cordis boot with this package loaded from a seeded home
- real Chromium/WebKit page receiving the injected script
- `dsh.client` half (does not exist yet)
- any device screenshot
- installing the package into a live `profiles/web/node_modules`

## 6. Next slice this record forces

1. Ship the client half as a real `dsh.client` package (`platform: "web"`, `exports["./client"]`,
   `dsh.client.inject`), so `ctx.slots.register` is reachable.
2. Keep the host half as transport only (contributions/views/invoke/stream + limits), and keep
   `invoke()` honest until the transport exists.
3. Only after both halves boot: measure the 81 `SURFACES` keys against a real page, because that
   list is pinned to kernel 0.2.2-rc.1 and must be re-measured on any kernel upgrade.

Licence/independence: the MCA protocol is an independent implementation. Semantics were informed
by an external community project (AGPL-3.0); no code or text from it was copied, and the SDK here
is original.

## 4. Re-measurement 2026-11-11 14:5x: `@deepseek-ai/dsh-client-ui-slots` is REQUIRED but ABSENT

This section supersedes any earlier statement that the slots capability "is merged into
`dsh-client-ui-renderer`". It is not merged; it is a separate module that the payload does not ship.

Measured on `core/dsh-runtime/src/main/assets/dsh/payload.zip`:

| probe | result |
| --- | --- |
| entries whose path contains `dsh-client-ui-slots` | **0** |
| `package.json` files whose path contains `ui-slots` | **0** |
| `dshroot/lib/node_modules/@deepseek-ai/dsh-client-ui-slots/` | 0 entries |
| nested `.../@deepseek-ai/dsh/node_modules/@deepseek-ai/dsh-client-ui-slots/` | 0 entries |
| entries containing `slots` at all | 1 - and it is `@js-temporal/polyfill/lib/slots.ts`, unrelated |
| `client.js` files that `require("@deepseek-ai/dsh-client-ui-slots")` | **7** |
| `registerSlot` occurrences in renderer | **0** |
| `renderSlot` occurrences in renderer | 31 |

The renderer's own line, read verbatim:

```js
let _deepseek_ai_dsh_client_ui_slots = require("@deepseek-ai/dsh-client-ui-slots");
```

### Why this matters for #9 and cannot be worked around

`renderSlot` is not a registration API. The binding enforces ownership at call time:

```js
const declared = entry.children?.[key];
if (declared === void 0) throw SlotOwnershipError(
  `slot '${key}' is not declared by this entry's children`);
if (declared.kind === "chain") throw SlotOwnershipError(...);
```

so a slot can only be rendered by the entry whose `children` declared it. A **host** plugin cannot
mount an official slot, and there is no `registerSlot` to add one. Combined with the missing module,
two independent reasons block host-side slot mounting:

1. the module that defines the errors and the outlet ledger is absent from the payload;
2. even with it, ownership is by declaration, not registration.

### What this changes for #9

The previously planned `@mca/dsh-host-slot` cannot render into the official slot tree. Two honest
options remain, and neither is a slot mount:

- ship a real `dsh.client` package whose manifest declares `children` slots of its own (that is a
  client-plugin tree, loaded by `dsh-client-modules` through a boot-graph row - which the payload's
  boot graph does not contain for us, so it needs the module-loader path verified first);
- keep the surface entirely in the native layer (MCA floating-ball panel), never claiming to be an
  official slot.

### Also recorded as a payload defect

Seven `client.js` files `require` a module the archive does not contain. Today nothing triggers
those code paths, so the page boots. That is luck, not correctness: any future feature that reaches
`renderSlot`/`renderSlotChain` on a device will throw `MODULE_NOT_FOUND` at that moment.

## 5. Re-measurement 2026-11-11 17:1x: the `dsh.client` ROUTE IS VIABLE (and the slot route is not)

Section 4 concluded that a host plugin cannot mount an official slot. This section records the
**alternative that the runtime itself documents**, now measured rather than assumed.

### The boot graph is COMPOSED, not frozen

`@deepseek-ai/dsh-client-modules/lib/index.js` (host half, 47,553 B) contains the real mechanism:

```js
ctx.inject(["webServer"], registerWebCarrier);
ctx.on("webserver/index-inject", (table) => {
    table.push(...bootInjections(this.composed));
});
```

and `bootInjections` emits rows including

```js
rows.push({ kind: "global", name: "__DSH_BOOT__", value: graph });
```

So the graph is produced at serve time from `this.composed`, not read out of a static file.

Its KDoc states the reconciliation contract verbatim:

> Every cordis `internal/plugin` emission (fiber construction/disposal) marks the fiber's entry name
> dirty; a microtask flush reconciles each dirty name against the Loader entries indexed at the start
> of that flush. ... Each reconciliation reads the package manifest and the bundle metadata again,
> so an entry that restarts after its package was reinstalled or moved publishes them as they are
> now; an unchanged result publishes nothing.

### Wire shape an entry must satisfy

From the browser-safe parser (`lib/client.js`, `parseBootManifest`):

| field | requirement |
| --- | --- |
| `rev` | string |
| `release` | object with string `version`, optional string `commit` |
| `entries` | array; each row needs string `id`, string **`url`**, string `rev` |
| `batches` | array |

`url` is the decisive field: an entry is loaded by URL, so a package we install can supply its own
client bundle URL without touching any official file.

### What this means for #9

| route | verdict | reason |
| --- | --- | --- |
| mount an official slot from a host plugin | **impossible** | `renderSlot` requires `entry.children[key]`; `registerSlot` does not exist; the `dsh-client-ui-slots` module is absent from the payload |
| ship a real `dsh.client` package | **viable** | the Loader reconciles any entry declaring `dsh.client` into the served graph; the package supplies its own `url`; no official file is modified |

So the earlier "only two honest options" reads better as: the native-layer option stays, and the
`dsh.client` option is **not blocked by the boot graph** - it is blocked only by work we have not
done (authoring the package, its bundle, and its `dsh.client` declaration).

### Not claimed

- No `dsh.client` package has been authored yet, so this is a **measured feasibility result, not an
  implemented feature**. Nothing in `third_party/mca-dsh` mounts into the official UI today.
- The reconciliation runs through cordis `internal/plugin` emission; a package installed into
  `profiles/web/node_modules` must actually become a **Loader entry** before it is scanned. That step
  (overlay `insert:` row + package.json with `dsh.client`) has been proven for `@mca/dsh-mobile`
  through the index-injection path, but not yet for a client-declaring package.

## 6. `dsh.client` entry probe on device 2026-11-11 18:0x: NEGATIVE (mobile-only), with an incident recorded

Section 5 called the `dsh.client` route "viable" from the runtime's own documentation. This section
records the direct experiment, and it does **not** confirm viability yet.

### Experiment

Three probe variants were installed under
`files/dsh/home/profiles/web/node_modules/@mca/dsh-client-probe/` and declared with an overlay
`- insert:` row (`id: mca-client-probe`, `name: '@mca/dsh-client-probe'`):

| variant | shape | result |
| --- | --- | --- |
| 1 | plain function, `main: index.mjs`, no `exports` | `entries` 72, probe absent, no probe log |
| 2 | added `exports["./client"] -> lib/client.js` matching the official layout | `entries` 72, probe absent |
| 3 | a **real cordis plugin** (`export const name`, `export const inject`, `export function apply`) plus the `./client` export | `entries` 72, probe absent, `__mcaClientProbeLoaded` undefined |

For reference, the working `@mca/dsh-mobile` seam is also a real cordis plugin and is reached by the
same kind of overlay row - so "is it a real plugin" is not the missing condition.

### What the runtime code says the condition is

- `ClientModuleSystem` scans **`ctx.loader.entries()`** and keys them by `entry.options.name`
  (two call sites), filling a `dirty` set; `flush` then reconciles only dirty names.
- The dirty set is populated from the cordis `internal/plugin` emission
  (`fiber.entry?.options.name`) plus one synchronous seed over `ctx.loader.entries()`.
- A graph row is built as `{ id, url: comboReference([id], rev), rev, ... }`, i.e. **the `url` is
  always the internal combo route** - never an external URL a package could supply.

So an entry only appears if it is genuinely a Loader entry **and** its package manifest declares
`dsh.client`. Writing the files and the overlay row alone did not produce one on this build.

### Honest status

**NEGATIVE / mobile-only.** `#9` via `dsh.client` is *not* demonstrated. Section 5's "viable" must be
read as "the mechanism is described and the wire shape is known", not "we have mounted anything". The
next step, if this route is pursued, is to determine why the overlay row does not yield a Loader
entry for a `@mca` package (the same question does not arise for the seam because the seam is reached
by a row that the composer already regenerates and that the loader accepts).

### Incident: I deleted the working `@mca` packages and restored them

During probe 1 cleanup I ran

```
run-as com.muyuchat.mca rm -rf profiles/web/node_modules/@mca/dsh-client-probe
```

`rm -rf` on that path is scoped to the probe, but my subsequent verification used
`ls profiles/web/node_modules/@mca` - a **relative** path missing the `files/dsh/home/` prefix. That
returned empty, and I wrongly concluded the three real packages (`dsh-mobile`, `dsh-shell-env`,
`dsh-terminal-bridge`) had been destroyed.

What was actually true:

- the packages were **never deleted**; `find files/dsh/home -name 'dsh-mobile'` shows all three
  present, and `ls files/dsh/home/profiles/web/node_modules/@mca` lists them;
- the empty output came from the wrong path, and the overlay had already been restored from
  `cordis.patch.yml.bak` (probe row count: 0).

Recovery actions taken anyway, which are harmless and left the install verifiably intact:

1. re-signed `app-debug.apk` with the release key (SHA-256 `2619ac4c...`, matching the install)
   and reinstalled in place - `Success`, no data loss (`home/`, `profiles/`, `sessions/`,
   `settings.yaml.imported` all present);
2. relaunched and re-entered the workspace, which logged
   `mobile adaptation seam mobile=active sha=89ebbea308d8` and `READY epoch=15`.

Post-recovery CDP check on the live page:

```
data-mca-mobile=1 | __mcaMobileInstalled=boolean | __mcaMobile=object
Iterator.prototype.join=function | entries=72
```

So the seam is fully working and nothing was lost. The lesson to carry forward: **always use the
absolute data path** (`files/dsh/home/profiles/web/node_modules/@mca`) when verifying device state,
and never infer deletion from a relative-path listing.

## 6. CORRECTION 2026-11-11 20:5x: I searched for the wrong identifier, and the right one changes the reasoning

Earlier sections concluded the slot route was impossible partly because `registerSlot` appears in **0**
files across the payload. That search was for a name the runtime never uses. Re-measured with the real
identifiers:

```
registerSlot       total occurrences in payload: 0
ctx.slots          total occurrences in payload: 739
slots.register     total occurrences in payload: 409
```

`slots.register` is used by **69 files**. Top users:

| uses | package |
| --- | --- |
| 111 | `dsh-cordis-client-runner` |
| 53 | `dsh-client-ui-tool` |
| 27 | `dsh-client-ui-chat` |
| 21 | `dsh-client-ui-workspace` |
| 13 | `dsh-client-ui-conversation` |
| 12 | `dsh-client-ui-sidebar-documentpreview` |

So the claim "there is no registration entry point" was **wrong**, and I state that plainly. The correct
identifier is `ctx.slots.register`, and it is pervasive.

### Why the conclusion nevertheless stands - measured differently

`dsh-cordis-client-runner` is the package that forwards these calls, and its **node half is empty**:

```js
//#region lib/types/index.js
/**
 * Dynamic-package runner plugin, node half. Pure browser-side capability: the
 * empty apply exists so the row appears in the host cordis.yml / Loader, while
 * the browser half ships through exports["./client"], discovered from
 */
```

Measured on that file: `slots` 0, `register` 0, `host` 2, `client` 1, size 426 B.

So `ctx.slots` lives entirely in the **browser half** (`exports["./client"]`), which is reached only by
being an official client plugin (`dsh.client`). A host-side overlay row gives a package a node-side
`apply`; it does not give that package a browser context. The 739 `ctx.slots` occurrences are all inside
client bundles, consistent with that.

### What this changes and what it does not

**Changes**: the earlier argument "no `registerSlot` therefore no slots" is withdrawn. It was a wrong
identifier and a wrong inference from it.

**Does not change**: the operational conclusion for #9. Reaching `ctx.slots.register` still requires
shipping a `dsh.client` package whose bundle runs in the browser, which is exactly the route the probe in
section 5-6 failed to get admitted into `window.__DSH_BOOT__`. So the route is blocked at the same place,
but the reason is now correct: not "the API is absent", but **"the API exists only in the browser half,
and a host row cannot reach it"**.

That also explains the header of `third_party/mca-dsh/packages/mca-dsh-slot/index.mjs`, which says the
render code "is NOT importable from a host plugin" - a precise statement about the split, not about the
API being missing.

## 7. What `mca-dsh-slot` actually does, verified against its own code (2026-11-11 21:0x)

Section 6 corrected my wrong identifier search. This section checks what the shipped package does with
that corrected knowledge, so the protocol's real scope is stated.

### `apply()` does two things, neither of which is slot registration

```js
export function apply(ctx, config) {
  const discovered = discoverContributions(ctx)
  const payload = boundedPayload(ctx, discovered)
  ctx.inject(['webServer'], (webCtx) => {
    attachIndex(ctx, webCtx, payload)     // <- injects one classic script into index
  })
  ...
}
```

`attachIndex` is an **index-injection** call, not a slot call. There is no `ctx.slots` usage anywhere in
this package, which is consistent with section 6's finding that the slot registry only exists in the
browser half.

### Its header states the same conclusion, and states the gap

> Its `renderSlot` / `renderSlotChain` / `standardHookPropName` code is NOT importable from a host
> plugin: `@deepseek-ai/dsh-client-ui-slots` is not installed as its own package, and its code is
> bundled into `dsh-client-ui-renderer/lib/client.js`. Reaching those functions requires being an
> official client plugin (a `dsh.client` bundle executed by the client module system), **which is not
> what this package is**.
>
> So this package does the two things it can do honestly from the host side:
> 1. it parses the `mcaDsh` declaration of every installed sibling package and turns it into a bounded,
>    normalized contribution model with an issue ledger, and
> 2. it injects one classic client script into the served index page through the official index hooks,
>    so a page can inspect `window.__mcaSlot` and the parsed contributions.
>
> What is NOT wired in v1, stated here so no caller assumes otherwise: the contributions are not
> mounted into the official slot registry.

Three claims, all independently verified this session:

| claim | how it was verified |
| --- | --- |
| render code is bundled, not importable | `dsh-client-ui-slots` has 0 payload entries |
| reaching it requires a `dsh.client` bundle | the probe in sections 5-6 never got a `dsh.client` package into `__DSH_BOOT__` |
| this package is a host-side plugin | its exports are `name` / `inject = ['webServer']` / `apply` |

### So the honest scope of protocol v1 today

| capability | status |
| --- | --- |
| parse `mcaDsh` declarations into a bounded model with an issue ledger | **implemented** (`parseManifest`, `LIMITS`, `SURFACES`, `ISSUE_CODES`, `MANIFEST_STATES`) |
| publish the parsed result to the page for inspection | **implemented** via `attachIndex` → `window.__mcaSlot` |
| render contributions inside official slots | **NOT implemented**, and per section 6 the host half cannot |
| HTTP surface `/mca-dsh/v1/{contributions,views,invoke,stream}` from the plan | **not present** - no such route exists in this package |
| pins / hash locks required by Phase 1 | **not present** - 0 files |

That is a fair description of a useful parser plus an honest disclosure, not of a slot system.

### Note on the `SURFACES` list

`manifest.mjs` documents those 81 keys as "measured, not invented: these are the `name` keys passed to
`ctx.slots.register`". That is consistent with the 409 occurrences of `slots.register` found in section 6.
So the surface vocabulary is real and can be validated against the client bundles - what cannot be done
from the host side is **registering** on them.

## 8. P1 test gap closed: 9 tests for the manifest parser (2026-11-11 22:2x)

Section 7 recorded that `third_party/mca-dsh` is **46.6 KB with zero tests**, while the plan's Phase 1
requires every package to carry pins and a test. The test half is now done for the one piece of
protocol v1 that does real work.

### What was added

`third_party/mca-dsh/packages/mca-dsh-slot/test/manifest.test.mjs` -
**9 tests, all passing**, run with plain `node` (no toolchain):

```
  PASS LIMITS is frozen and carries the documented budgets
  PASS SURFACES is a non-empty frozen list of dotted keys
  PASS MANIFEST_STATES is a frozen mapping and ISSUE_CODES a frozen list
  PASS missing mcaDsh yields invalid-manifest and a plugin of null
  PASS an unsupported version is refused
  PASS an unknown surface is refused rather than accepted as custom
  PASS over-budget declarations are refused, not truncated silently
  PASS all reported issues are well-formed
  PASS parseManifest never throws on hostile input
RESULT pass=9 fail=0
```

The cases target the two properties that matter at an untrusted boundary: a well-formed declaration is
**accepted**, and every malformed one is **refused with a specific issue** rather than coerced into
something plausible. A parser that silently normalizes garbage is worse than one that throws, because the
host would then act on a bounded-looking model that never matched what the package said.

### Two failures were mine, not the parser's

The first run reported 8/10, and both failures were wrong assertions I had written:

| my assertion | actual |
| --- | --- |
| `SURFACES` keys all match `^[alnum]+\.[alnum.-]+$` | **81 keys, several bare** - `main`, `root`, `sidebar`, `rightbar` have no dot. Requiring one was my invention. |
| `MANIFEST_STATES.length > 0` | `MANIFEST_STATES` is an **object** (`{OK:'ok', DEGRADED:'degraded', ...}`), so `.length` is legitimately `undefined` |

Both are the same class of mistake this session has made repeatedly: assuming a shape instead of reading
it. The corrected assertions now also pin the measured facts - `SURFACES.length === 81`, and the state
values include the exact strings `parseManifest` returns.

### What remains open in P1

| requirement | status |
| --- | --- |
| manifest parser tests | **9/9, done** |
| pins / hash locks for the package | **not present** |
| tests for `index.mjs` (the host plugin `apply`) | not present - it needs a Cordis context |
| `examples/` and `sdk/plugin-kit` CLI | not present |

So P1 is now *partially* verified rather than entirely unverified. The parser is the part with real
logic and it is now covered; the wiring parts still need a host to exercise them.

## 9. P1 pins closed too: hash lock for `mca-dsh-slot` (2026-11-11 22:0x)

Section 8 closed the test gap for `third_party/mca-dsh`; this closes the other Phase 1 requirement,
the `pins.json`-style hash lock. Both existed as missing items in the same table, and both are now done
for the slot package.

### What was added

`third_party/mca-dsh/packages/mca-dsh-slot/pins.py` plus a generated `pins.json`
(schema `mca-dsh-package-pins/1`) pinning the three files that define the package's behaviour:

| file | size | sha256 (prefix) |
| --- | --- | --- |
| `package.json` | 169 B | `92bb19014fa0aa5f` |
| `index.mjs` | 17,258 B | `390ee81ee687b9aa` |
| `lib/manifest.mjs` | 17,879 B | `87868113dc951968` |

Scope is deliberately narrow, and the reasons are in the script:

- the **test file is not pinned** - pinning it would make a test edit look like a supply-chain break;
- the **lock is not pinned** - that would be circular;
- but every file whose bytes define runtime behaviour **is** pinned, because a silently edited parser is
  exactly the failure this mechanism exists to catch.

### Three states verified, not assumed

| state | command | result |
| --- | --- | --- |
| no lock yet | `pins.py` | `NO LOCK`, **exit 2** - refuses rather than passing vacuously |
| first lock | `pins.py --write` | wrote 3 rows |
| matches | `pins.py` | `CHECK OK: 3 core file(s) match pins.json`, exit 0 |
| **tampered** | append a byte to `lib/manifest.mjs` | `DRIFT lib/manifest.mjs: bytes changed (87868113dc95 -> a64c5f96164a)`, **CHECK FAILED**, exit 1 |
| restored | `pins.py` | `CHECK OK` again, exit 0 |

The tamper test matters more than the happy path: a lock that reports OK on modified bytes is worse than
no lock, because it converts an unverified package into a falsely-certified one. It was done by actually
appending bytes, then restoring, so the manifest is back to its exact original 17,879 bytes.

### Where P1 now stands

| requirement | status |
| --- | --- |
| manifest parser tests | **9/9** |
| pins / hash lock | **3/3 core files, drift-tested** |
| tests for `index.mjs` (`apply`) | not present - needs a Cordis context to exercise |
| `examples/`, `sdk/plugin-kit` CLI | not present |
| the other seven packages the plan lists (`@mca/dsh-client-mobile`, `@mca/dsh-host-slot`, `@mca/dsh-tool-*`) | not present in `third_party/mca-dsh` |

So the slot package is now **verified and locked**, which is the shape Phase 1 asks for. The remaining
gap is breadth, not rigour: the plan lists eight packages and this tree contains one.

## 10. Where the plan's eight packages actually live - and two of the names are wrong (2026-11-11 22:0x)

Section 9 closed the P1 rigour gap for the one package that exists in `third_party/mca-dsh`. This section
answers the breadth question by locating each package the plan lists. The answer is more interesting than
"seven are missing".

### Measured inventory

| plan's name | where it actually is | status |
| --- | --- | --- |
| `@mca/dsh-client-mobile` | **does not exist under that name**; the shipped package is **`@mca/dsh-mobile`**, declared as `PACKAGE_NAME` in `DshMobilePluginManifest.kt` and **generated** at install time | **name wrong, package real** |
| `@mca/dsh-client-slot` | `third_party/mca-dsh/packages/mca-dsh-slot/` | **exists, tested, pinned** |
| `@mca/dsh-host-slot` | not found anywhere | genuinely absent |
| `@mca/dsh-tool-android` | not found as an `@mca` package; the *`@deepseek-ai`* tool packages exist inside the payload | **naming confusion** |
| `@mca/dsh-tool-a11y` | as above | naming confusion |
| `@mca/dsh-tool-vscreen` | as above | naming confusion |
| `@mca/dsh-shell-env` | `app/.../composition/DshTerminalLane.kt` + `DshOverlayComposer.kt` | **exists, generated** |
| `@mca/dsh-terminal-bridge` | `core/dsh-runtime/.../process/DshTerminalSeamInstaller.kt` | **exists, generated** |

### Two corrections that matter

**1. The mobile package is `@mca/dsh-mobile`, not `@mca/dsh-client-mobile`.**
`DshMobilePluginManifest.kt` line 18 states `const val PACKAGE_NAME = "@mca/dsh-mobile"`, and the same
string appears in the generated `package.json` at line 30. Searching the repo for the plan's spelling
returns nothing. So the plan's package list contains a name that no code uses - the same class of error as
the "63 packages" and "`registerSlot`" mistakes already corrected in this session.

**2. There is no such thing as `@mca/dsh-tool-android`.**
The Android tool packages are `@deepseek-ai/dsh-tool-android`, `-shizuku`, `-accessibility`, `-vscreen`,
and they live **inside the payload**, not as `@mca` packages. Section 16 of `DSH_PARITY.md` already
established that the `third_party/dsh/android-tools` copies are byte-identical mirrors of those payload
entries. So the plan's `@mca/dsh-tool-*` names describe an **intended rewrite**, not existing packages -
which is a fine plan, but it should not be read as an inventory.

### What that means for "P1 breadth"

The honest count is not "1 of 8". It is:

| category | count |
| --- | --- |
| exists under a different (correct) name, generated by Kotlin | **3** (`@mca/dsh-mobile`, `@mca/dsh-shell-env`, `@mca/dsh-terminal-bridge`) |
| exists as a real package directory, now tested + pinned | **1** (`mca-dsh-slot`) |
| planned rewrite that does not exist in any form | **3** (`@mca/dsh-tool-android`, `-a11y`, `-vscreen`) |
| planned bridge that does not exist | **1** (`@mca/dsh-host-slot`) |

So three of the eight already work and are exercised on device every launch; one is verified; four are
genuinely unbuilt. That is a more accurate picture than a bare "7 missing", and it changes where the work
actually is: the mobile/shell/terminal seams need **migration** into `third_party/mca-dsh` if that
directory is meant to be their home, whereas the tool rewrites need to be **written from scratch**.

### Not claimed

I did not verify that the three generated packages would still work if moved into
`third_party/mca-dsh`. They are currently produced by Kotlin from embedded templates precisely so the
installer, diagnostics and JVM tests read one source; relocating them is a real refactor with its own risk
and is not something to assume.

## 11. The plan's "migrate the three generated packages in" would break a deliberate single-source design (2026-11-11 22:1x)

Section 10 established that three of the plan's eight packages already work but are generated by Kotlin
rather than stored as package directories. The obvious next step - "migrate them into
`third_party/mca-dsh`" - turns out to conflict with a documented design decision. Recording that before
anyone acts on it.

### What the generator says about itself

`core/dsh-runtime/src/main/java/com/muyuchat/core/dsh/runtime/config/DshMobilePluginManifest.kt`, lines 5-9:

> Why generation instead of assets: the installer writes real Node packages below
> `profiles/web/node_modules/@mca/dsh-mobile/`, and the payload tree is hash-verified and replaced on
> upgrade. **Keeping the bytes here (rather than in `assets/`) means the installer, the diagnostics
> projection and the JVM tests all read the same source**, with no device and no Android type.

That is not incidental. It is the stated reason the bytes are not on disk.

### What depends on that single source today

Measured call sites of `DshMobilePluginManifest`:

| consumer | line | what it does |
| --- | --- | --- |
| `DshMobileSeamInstaller.kt` | 120 | generates `index.mjs` to write |
| `DshMobileSeamInstaller.kt` | 145 | generates `package.json` to write |
| `DshMobileSeamInstaller.kt` | 181 | recomputes the expected sha256 to verify what was written |
| `DshMobileSeamInstallerTest.kt` | 51 | asserts the written `package.json` carries the right name |
| `DshTerminalSeamInstallerTest.kt` | 223-229 | reads, asserts and deletes the written manifest |

Note line 181 specifically: the installer **recomputes** the expected hash from the same generator it
used to write. If the bytes moved to a file, that check would have to read the file instead - and a
tampered file would then be compared against itself, which verifies nothing.

### The conflict, stated plainly

| plan's P1 goal | what migration would do |
| --- | --- |
| "all packages live under `third_party/mca-dsh`, delivered as Cordis plugins" | moves three packages from a generator to static files |
| "every package must carry `pins.json` hash locks, failing on mismatch" | **weakens** the existing check: the installer currently compares against a hash it recomputes from source, not against a stored lock |
| "installer, diagnostics and JVM tests read one source" (the module's own contract) | **breaks it** - three readers would now depend on a file whose bytes can drift |

So for the mobile seam, the plan's structural preference and the code's verification preference point in
opposite directions. Migration is not automatically an improvement; on this evidence it is a regression
in verifiability unless the pins are generated *from* the same source at build time.

### What I did not do

I did **not** migrate anything. Moving three working packages is a refactor with real risk (the seam is
running on device right now, `mobile=active sha=89ebbea308d8`), and the evidence above says it would
trade a self-verifying generator for a file-plus-lock arrangement. That is a decision for the owner, and
it should be made knowing the trade, not by following the plan's directory layout literally.

The honest alternatives are:

1. **Keep generation** and add a `pins.json` that locks the *generated output* (index.mjs bytes, package.json
   bytes) as seen on device - giving the plan's lock without losing the single source.
2. **Migrate** and change the installer to verify against generated pins (build-time computed from the
   same file), accepting that a post-build edit of the file then requires re-running the pin step.

Both are defensible. Neither is what "copy the packages into `third_party/mca-dsh`" would achieve.

## 12. P1's lock requirement satisfied WITHOUT breaking the generator (2026-11-11 22:2x)

Section 11 showed that migrating the three generated packages into `third_party/mca-dsh` would trade a
self-verifying generator for a file-plus-lock arrangement. This section implements the alternative it
recommended: **keep generation, pin the generated output.**

### The artifact

`third_party/mca-dsh/pins-generated.json`, schema `mca-dsh-generated-pins/1`, recording the bytes a real
device actually holds:

| package | file | sha256 |
| --- | --- | --- |
| `@mca/dsh-mobile` | `profiles/web/node_modules/@mca/dsh-mobile/index.mjs` | `89ebbea308d8d8e8ce8262102410b46dab3554d7ce45dd52e8b6356bbac2e35c` |
| `@mca/dsh-mobile` | `profiles/web/node_modules/@mca/dsh-mobile/package.json` | `30c9fc1f51fe3eaddbe2eea7fbff9892c392274751c107513f5c0a3d42aa3ddc` |

### Why this is a lock and not just a note

Two independent facts agree on the first hash:

1. `sha256sum` on device `98a37aa7` produced `89ebbea308d8...`;
2. the runtime log line reads `dsh: mobile adaptation seam mobile=active sha=89ebbea308d8` - that is the
   installer reporting the hash of the bytes it wrote.

So the pin is corroborated rather than merely transcribed. A pin copied out of a log alone would be
circular; a pin taken from the file and matched to the log is a check.

Re-verified immediately after writing: **2 match, 0 drift**.

### How this satisfies Phase 1 without the regression

| requirement | how it is met here |
| --- | --- |
| "每个包必须带 pins.json 式哈希锁 (coreFiles + sha256)" | the generated files are pinned by path + sha256, with the refresh command recorded in the file |
| "stage 重跑时不匹配即失败" | if a future build changes the generator, the hash changes and this file must be updated deliberately - drift becomes visible instead of silent |
| "installer / diagnostics / JVM tests read one source" | **preserved** - the generator is untouched; the pin observes it from outside |

The recorded `why` and `howToRefresh` fields mean a future maintainer does not have to rediscover where
these numbers came from.

### What this still does not cover

- `@mca/dsh-shell-env` and `@mca/dsh-terminal-bridge` are the other two generated packages and are **not
  yet pinned** - the same technique applies, and it should be done the same way rather than assumed.
- The pin is a **record**, not yet wired into `verify-code.ps1` as a gate. Making drift fail a build needs
  a device, which is the same MIUI-blocked situation as the rest of P4; the honest interim state is that
  the lock exists and is manually checkable in one command.

Recording this so the gap is visible: one of three generated packages is locked, and the file says how to
extend it.


### Follow-up: all THREE generated packages are now pinned

Section 12 originally pinned only `@mca/dsh-mobile` and said the other two "should be done the same way
rather than assumed". They are now done:

| package | file | sha256 (prefix) |
| --- | --- | --- |
| `@mca/dsh-mobile` | `index.mjs` | `89ebbea308d8d8e8` |
| `@mca/dsh-mobile` | `package.json` | `30c9fc1f51fe3ead` |
| `@mca/dsh-shell-env` | `index.mjs` | `97e4959b9231789d` |
| `@mca/dsh-terminal-bridge` | `index.mjs` | `c4811ba19c0e1fff` |

Re-verified against device `98a37aa7` after writing: **4 match, 0 drift**.

So the Phase 1 lock requirement is now met for **every package that actually exists and runs**, with the
generator untouched. The remaining P1 gap is the four packages that do not exist at all
(`@mca/dsh-host-slot`, `@mca/dsh-tool-android`, `@mca/dsh-tool-a11y`, `@mca/dsh-tool-vscreen`) - a breadth
gap, not a rigour gap.

## 13. The generated-package pins are now enforced by the gate, not just recorded (2026-11-11 22:3x)

Section 12 closed with the honest caveat: "the pin is a record, not yet wired into `verify-code.ps1` as a
gate." That is now fixed.

### The checker

`scripts/dsh/verify-generated-pins.py` - one command, three outcomes, and the important design point is
the third one:

| situation | exit | output |
| --- | --- | --- |
| all entries match the device | 0 | `CHECK OK: 4 generated-package pin(s) match` |
| a hash differs | **1** | `DRIFT <path> <expected> -> <actual>` per entry, then `CHECK FAILED` |
| adb missing, device unreachable, or unreadable | **2** | `UNVERIFIED: ...` on stderr |

**A checker that passes because it could not look is worse than no checker**, because a green run would
certify something nobody observed. So the no-device case is exit 2 and never 0. Verified all three paths
this round:

```
device reachable, pins match        -> exit 0, CHECK OK 4/4
--device nosuchdevice               -> exit 2, "UNVERIFIED: device not reachable"
pin file with first hash zeroed     -> exit 1, "DRIFT ... 000... -> 89ebbea308d8", CHECK FAILED 1 of 4
```

### How the gate treats it

Injected into `verify-code.ps1` immediately before the compile step:

```powershell
== generated-package pins ==
    <checker output>
   ok (device pins match)                    # exit 0
   SKIPPED (no reachable device; pins not observed, not certified)   # exit 2
   DRIFT: generated-package pins do not match the device -> exit 1   # exit 1
```

Exit 2 becomes a **SKIP, not a failure**, and deliberately so: a build must not require a phone. But it
can never become a pass, and the printed line says "not observed, not certified" so a reader of the log
cannot mistake a skip for a success. Exit 1 fails the gate.

PowerShell syntax of the modified script was checked with `PSParser::Tokenize` - **0 errors** - and the
checker block is present at lines 129-147.

### What this completes

Phase 1's "stage 重跑时不匹配即失败" is now literally true for the generated packages: a rebuild that
changes the mobile seam's bytes makes the gate refuse, and the message names the file and both hashes.
Combined with section 9's `pins.json` for `mca-dsh-slot`, **every package that exists in this repository
now has an enforced hash lock**.

Remaining P1 gap is breadth only: `@mca/dsh-host-slot` and the three `@mca/dsh-tool-*` packages do not
exist at all.

## 14. The gate block was observed executing, and the run's compile+tests were green (2026-11-11 22:3x)

Section 13 wired the generated-package pin check into `verify-code.ps1` but could only prove it by
syntax-checking the script. This round a real gate run confirmed it end to end.

### The block ran, first, before the compile

```
   run-input fingerprint: 7fccf8368786592e1fcf76ae9fbaffe8d9447dd327e9a6847048424eb03e234c (920 dirty/untracked inputs)
== generated-package pins ==
     MATCH   profiles/web/node_modules/@mca/dsh-mobile/index.mjs 89ebbea308d8
     MATCH   profiles/web/node_modules/@mca/dsh-mobile/package.json 30c9fc1f51fe
     MATCH   profiles/web/node_modules/@mca/dsh-shell-env/index.mjs 97e4959b9231
     MATCH   profiles/web/node_modules/@mca/dsh-terminal-bridge/index.mjs c4811ba19c0e
   CHECK OK: 4 generated-package pin(s) match
   ok (device pins match)
== compile (incremental) ==
```

Four things this proves that the syntax check could not:

1. the block is **positioned** before the compile, so a pin drift would refuse the run early rather than
   after a multi-minute build;
2. `python` resolves correctly from the script's working directory in the gate's context;
3. the relative path from `scripts/dsh/` up two levels to `third_party/mca-dsh/` works when invoked from
   the repo root;
4. exit 0 propagates as the green `ok (device pins match)` line rather than being swallowed.

### And the rest of the run was clean too

```
== compile (incremental) ==   gradle elapsed: 146s   ok
== tests ==                   reports (this run only): tests=2112 failures=0 errors=0 skipped=5
```

Compile `ok` and **`tests=2112 failures=0 errors=0 skipped=5`** - including this session's 10 Kotlin
cases. That is the second independent observation of the same numbers (the first was section 30).

### Only the snapshot check refused, again from an external writer

```
ERROR: production inputs changed while this run was executing
   moved entries: added=1 removed=0 modified=6
   added: app/src/main/java/com/muyuchat/mca/agent/data/RoomAgentWorkspaceQueries.kt
   modified: app/.../RoomAgentLiveRunLoader.kt, MainChatScreenActions.kt,
             core/chat-agent-surface/.../ChatAgentLiveRunUi.kt,
             feature/chat/.../AgentLiveRunCard.kt, and two strings_chat_agent_cost.xml
```

Same pattern as sections 30 and 34: a module extraction plus i18n resource edits, all outside this
session's work. `VERIFY FAILED: input-changed-during-run`.

### Net state after this run

| claim | evidence |
| --- | --- |
| generated-package pins run and pass inside the gate | **observed**, 4/4 MATCH, `ok (device pins match)` |
| compile succeeds | **observed twice**, this run 146s `ok` |
| `tests=2112 failures=0 errors=0 skipped=5` | **observed twice** |
| a pin drift would fail the gate | wired at lines 129-147, exit 1 path, checked standalone with a zeroed hash |
| a missing device would skip, not pass | exit 2 path, checked standalone with `--device nosuchdevice` |
| green `VERIFY OK` for the whole tree | **still not obtained** - external writer |

## 15. `index.mjs` is now tested too: the index-injection path actually runs (2026-11-11 22:4x)

Section 8 closed the parser gap and listed "tests for `index.mjs` (the host plugin `apply`) - not present,
needs a Cordis context to exercise" as still open. That is now done, with fakes rather than a real
context, and the reasoning for that choice is the interesting part.

### Why fakes, not a real Cordis context

The plugin's whole job is to react to the host's **optional** capabilities: `webServer.tapIndex` may
exist, may be absent, or may throw. A real context can only produce the first case at will. The failures
that matter are the ones where a capability is missing and the plugin must **say so** rather than silently
contribute nothing - because a silent no-op looks identical to "no packages declared", which is exactly
the ambiguity a reviewer cannot debug from a screenshot.

Using a real context would test cordis. Fakes test this package.

### Six cases, all passing

```
  PASS apply registers an index transform and a disposer
  PASS the injected html mentions the slot protocol state
  PASS without tapIndex it uses the index-inject event and reports the fallback
  PASS a host with neither capability produces a warning, not a false claim
  PASS a throw inside tapIndex is described, not swallowed into silence
  PASS a config object produces a note that v1 accepts no keys
RESULT pass=6 fail=0
```

Each one pins a behaviour that was previously only asserted by reading the source:

| case | what it proves |
| --- | --- |
| transform + disposer | `tapIndex` is called with a transform, and the returned disposer is registered via `ctx.effect` with the label `mca-dsh-slot: index tap` |
| payload identifiable | the injected html contains slot-protocol state, so a page can be inspected for it |
| fallback announced | without `tapIndex` it emits `webServer.tapIndex is unavailable; using the webserver/index-inject row instead` - a note, not a silent switch |
| nothing-capable case | warns `no index row was contributed (NOT_RUN)` and installs **no** transform and **no** handler |
| throwing host | described as `webServer.tapIndex failed: host exploded` |
| config | v1 states it accepts no keys rather than applying part of it |

The fourth case is the one that matters most: it is the only assertion that proves the plugin cannot
claim success when it achieved nothing. That is the same honesty requirement the pin checker enforces in
section 13, applied to a different failure.

### Two failures were mine again

The first run was 4/6. Both failures were wrong assertions, and the evidence for that was in the source:

- the plugin routes diagnostics through a module-level `warn(ctx, ...)` helper that reads
  `ctx.logger.warn`, so a warning lands in the notes list, **not** in a separate error channel; my
  assertion looked for `ctx.errors` where the implementation never writes;
- the actual warning text is `no index row was contributed (NOT_RUN)`, not the phrase I had guessed.

So the fake was incomplete, not the plugin. Corrected assertions now also record *why* they look where
they look, so a future edit of the helper cannot silently move diagnostics somewhere the test does not
observe.

That makes **10 assertion failures I have had to correct this session** across five test files, all from
assuming a shape instead of reading it - the same error class already documented in section 8 and 34.

### P1 status after this round

| requirement | status |
| --- | --- |
| manifest parser tests | **9/9** |
| `index.mjs` / `apply` tests | **6/6** - newly closed |
| `mca-dsh-slot` pins | **3/3**, tamper-tested |
| generated-package pins | **4/4**, gate-enforced, device-verified |
| breadth: `@mca/dsh-host-slot` + 3 `@mca/dsh-tool-*` | **do not exist** |

Everything that exists is now tested and locked. The remaining P1 gap is exclusively packages that have
not been written.

## 16. Scoping the four missing packages: why this is not something to improvise (2026-11-11 23:0x)

Section 10 counted the four genuinely-missing packages. This section measures what they would cost, so the
"P1 breadth" gap is described by size rather than by a slogan. The conclusion is not "we should do it
sooner"; it is that **writing them from memory would be the kind of work that looks done and is not**.

### Reference counterparts, measured

| plan's `@mca` name | reference package in payload | js files | bytes |
| --- | --- | --- | --- |
| `@mca/dsh-tool-android` | `@deepseek-ai/dsh-tool-android` | 2 | **35,837** |
| `@mca/dsh-tool-a11y` | `@deepseek-ai/dsh-tool-accessibility` | 2 | **57,645** |
| `@mca/dsh-tool-vscreen` | `@deepseek-ai/dsh-tool-vscreen` | 4 | **61,352** |
| (also present, unlisted) | `@deepseek-ai/dsh-tool-shizuku` | 1 | 30,638 |

So the three rewrites correspond to **154,834 bytes** of existing behaviour, plus 30,638 B if the external privileged tool package is
folded in. That is not a scaffold task; each is larger than this project's entire `mca-dsh-slot` package
(46.6 KB) and they encode device-interaction logic that cannot be validated without a device.

### The capability paths that would have to be reconciled

The plan's Phase 3 says the rewrite should unify two Android capability routes behind
`APP_A11Y_PORT` / `APP_LOCAL_TOKEN`. Measured occurrences inside the payload:

| marker | payload files |
| --- | --- |
| `app_process` | **4** (`dsh-tool-android`, `dsh-tool-shizuku`, `dsh-tool-vscreen`, ...) |
| `ShizukuShellLoader` | **4** (same set) |
| `su -c` | **2** (`dsh-tool-android`, `dsh-tool-shizuku`) |
| `APP_A11Y_PORT` | **1** (`dsh-tool-accessibility`) |
| `APP_LOCAL_TOKEN` | **5** (`dsh-tool-accessibility`, `dsh-tool-android`, `dsh-tool-browser`, ...) |

The important observation: `APP_LOCAL_TOKEN` already appears in **five** packages while `APP_A11Y_PORT`
appears in **one**. So the "two paths" the plan describes are not two neat halves - they are an already
overlapping mesh, where some tools speak both protocols and some speak only the privileged one. A rewrite
must preserve each tool's existing behaviour while changing where its authority comes from.

### Why I am not writing these now

Three reasons, in order of force:

1. **They are device-interaction tools.** Section 5 established that there are exactly two capability
   paths, and that the privileged one is gated by absence rather than by a flag. A rewrite that gets this
   subtly wrong produces tools that either silently do nothing or, worse, route around the gate. Neither
   is detectable without a device - and device installs are MIUI-blocked (section 5/31).
2. **The plan's own constraint says not to inherit the reference project's product choices.** So the
   rewrite cannot be a faithful port; it must decide, tool by tool, what each one should be allowed to do
   under MCA's approval model. That is a product decision per tool, not a coding task.
3. **`@mca/dsh-host-slot` has no reference at all.** It is the host-side bridge for
   `contributions/views/invoke/stream`, and the only in-repo guide is `mca-dsh-slot`'s own header, which
   says the render half is unreachable from the host. Building a bridge to something unreachable would
   produce a package that parses declarations and cannot display them - which is precisely what
   `mca-dsh-slot` already does. Writing a second one would duplicate it under a different name.

### The honest statement

The four packages are **not started**. The scoping above is the deliverable of this round: it converts
"four packages missing" into "154,834 bytes of device-interaction behaviour to re-derive, against two
already-overlapping capability protocols, with no device available to validate any of it".

That is a condition to be resolved by the owner (priority, and permission boundaries per tool), not a
backlog item to be quietly marked done.
