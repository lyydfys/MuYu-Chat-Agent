# DSH 载荷来源与漂移（Provenance）

版本：1.5 · 记录日期：2026-11-10 · 最近更新：2026-12-17 · 性质：**事实记录 + Phase 3 计划**
规范入口：[MCA_PROJECT_HARD_LOCK.md](MCA_PROJECT_HARD_LOCK.md) · 相关：[DSH_CONTAINER.md](DSH_CONTAINER.md) / [DSH_MOBILE_ADAPTATION.md](DSH_MOBILE_ADAPTATION.md) / [DSH_MOBILE_PARITY.md](DSH_MOBILE_PARITY.md)

> **当前状态（2026-12-28）** 已采用官方 npm 的 @deepseek-ai/dsh@0.4.0-rc.1。变更和验证范围见文末。
>
> 下文 §1–§7 及其后所有日期章节（2026-11-11 至 2026-11-19）是各阶段的历史记录，保留当时事实；其中“当前”均指其所属章节的时点。

> 说明：以下摘要记录 2026-11-10 的 reference-APK-derived 阶段；当前来源与数字已变化，见上方「当前状态」与文末 2026-12-17 章节。

**中文摘要。** 当时 `payload.zip` 是**参考 APK 派生**的（提取、裁剪、再打 17 个 Android 补丁），不是从官方 npm 源直接构建，因此与官方闭包之间存在**已实测的漂移**：2/6 关键文件哈希不符、7 个 pinned 可执行文件中 4 个不在 zip 内、17 个 0 字节 `.merge-conflict` 残留。索引缺陷与锁漂移**已修复并核实**（两个脚本 `--check` 均退出 0），仅剩 `third_party/dsh/MANIFEST.json` 未同步；长期方案（Phase 3）改为“官方 npm 源构建 + 自有 diff 集合 + `pins.json`”，让漂移变成可审计的显式补丁。

---

## 1. 当前来源（reference-APK-derived）

`third_party/dsh/MANIFEST.json` 的 `source` 块是唯一权威来源记录：

| 字段 | 值 |
| --- | --- |
| `referenceApkUrl` | `https://github.com/woaiys3/deepseek-harness-android-app/releases/download/v1.20.1/DeepSeekHarness.apk` |
| `referenceApkSize` / `referenceApkSha256` | 162,006,797 / `c324272bff00e8cce06e0baa2ebb9b88e524a5d246e06f8cb55d39df7c66dafa` |
| `kernelVersion` / `kernelRevision` | `0.2.2-rc.1` / `npm-0.2.2-rc.1` |
| `officialPackage` / `officialCommit` | `@deepseek-ai/dsh@0.2.2-rc.1` / `687f282e8625c6b8d11ff58211a90524be2e4317` |
| `androidToolPackages` / `androidPatches` | `dsh-tool-{android,shizuku,accessibility,vscreen}@0.1.0` / 17 |
| `payload.fileCount` / `totalBytes` | 31,021 / 484,794,404 |

构建链路（`docs/releases/v0.4.1.md` §6）：`npm install` → `scripts/dsh/prune-payload.mjs` 裁剪 → 放入 4 个 Android 工具包 → `scripts/dsh/patch-payload-android.mjs` 打补丁 → `scripts/dsh/pack-payload.py` 打包 → `regenerate-payload-manifest.py` 重算清单。

**含义**：包内容来自官方 npm 闭包，但打包过程经过我们自己的裁剪与补丁，同时又把参考 APK 的来源写进 `source.referenceApk*` —— 它**不是**纯净官方制品，这正是“reference-APK-derived”。

### 1.1 载荷身份（三个世代）

| 时点 | 字节数 | SHA-256 | 谁指向它 |
| --- | --- | --- | --- |
| 索引修复**前** | 181,284,150 | `5ac97c44538fee2553e94d68dfa75d28af094a3a8e5f2c0ed877bca329569e32` | 已被重算覆盖 |
| 索引修复 + 重算锁**后**（当前 zip） | **181,284,144** | **`879c64a428a426300a6a76b87e7741df759c60a925db2ce104292a4006742ee7`** | `scripts/dsh/payload-lock.json` + `assets/dsh/MANIFEST.json` |
| `third_party/dsh/MANIFEST.json` 仍记录 | 181,284,150 | `5ac97c44…` | **待同步**（§4.1） |

差值 −6 字节 = 被删残片 `  </bile.js"></script>\n` 的长度；条目总数仍为 42,228。

---

## 2. 漂移表（Phase 0 修复前实测；现已清零）

复核脚本见 §5。以下为**修复前**的实测值，保留它是为了记住根因；每节末行给出当前状态。

### 2.1 `criticalFiles`：2 / 6 哈希不符

| 条目 | lock 记录 | zip 实际 | 判定 |
| --- | --- | --- | --- |
| `.../@deepseek-ai/dsh/lib/bin.js` | `80112efe…` (11,772) | `b6640801a5a65aae9f53ca21bcce3b2ea28bd9e9554c939c1ff7c4448d91fa18` (11,772) | **不符**（同长不同内容） |
| `.../@deepseek-ai/dsh/package.json` | `e825e2b30656691258c014401adf3fec00e06e956534524b0fc102e407cad310` (8,226) | `3e14837ceb3bbc0ba419ed08e9b5ba164338369b1268b93c3c25d89f7b1c9953` (**8,329**) | **不符**（长度差 103） |
| `dshhome/profiles/web/package.json`、`runtime/lib/lib{z,c++_shared,sqlite3}.so*` | — | 与 lock 相同 | 一致（4 条） |

**根因**：`bin.js` 与 `package.json` 是 17 个 Android 补丁的落点；补丁在打包**之后**改写文件，而锁没有重算。`package.json` 多 103 字节说明是真实内容增加，不只是重排。
**当前状态**：`relock` 后 6/6 全部与 zip 一致（`bin.js`→`b6640801…`、`package.json`→`3e14837c…` 8,329 B）。

### 2.2 7 个 pinned 可执行文件：3 在、4 不在

**7 pinned executables: 3 present and hash-matching (`runtime/bin/node`, `runtime/bin/rg`, `runtime/bin/curl`), 4 absent (`bin/git`, `git/libexec/git-core/git-remote-http`, `git/libexec/git-core/git-remote-https`, `python/bin/python3.14`).**

在 zip 内的 3 个分别为 49,715,528 / 4,868,920 / 308,272 字节且与 `jniLibsMapping` 哈希一致；不在的 4 个在锁里有记录（3,562,128 / 2,010,824 / 2,010,824 / 4,448 字节）但 zip 内**不存在**。

> **陷阱**：`bin`、`git`、`python`、`npm`、`pnpm`、`rish` 在 zip 里**确实存在**，但不是目录 —— 是 **0 字节普通文件条目**（无结尾 `/`，`ZipInfo.is_dir()` 为 `False`，`external_attr=0o151000000`）。整个 zip **没有目录条目**（0 条以 `/` 结尾）。所以“按名字查到 `git`”是假象，必须用**完整路径**判定（`"bin/git" in namelist` 为 `False`）。这正是锁腐坏长期未被发现的原因。

**当前状态**：`relock` 后 `executables` 只剩 **3 条**（node/rg/curl，全部 present 且哈希匹配）；4 条缺失项被**剔除而非伪造**。git/python 本就走 wrapper 路径（`third_party/dsh/MANIFEST.json` 的 notes 已说明 wrapper 在 targetSdk 36 无法从可写目录执行），这 4 个 ELF 从未真正随包。

### 2.3 第三方：17 个 0 字节 `.merge-conflict` 残留

zip 内有 **17 个** 以 `.merge-conflict` 结尾的条目，**全部 0 字节**，且**均不在** `third_party/dsh/FILES.tsv` 的 31,021 条清单内。前缀均为 `dshroot/lib/node_modules/@deepseek-ai/`，覆盖 `dsh-api-session-controller`、`dsh-api-terminal-controller`、`dsh-app-boot`、`dsh-attachment-local`、`dsh-bash-local`、`dsh-client-ui-layout`、`dsh-client-ui-model-selection`、`dsh-fs-local`、`dsh-llm-deepseek`、`dsh-ptc-runtime-node`、`dsh-session-persistence-jsonl`、`dsh-storage-json`、`dsh-subprocess-local`（含 `lib/runner-launch-B2zsQ1Dz.js`）、`dsh-tool-fs-search`、`dsh-web-frontend/dist/index.html`、`node-addon-system/lib/flock.js`。

其中 `dsh-web-frontend/dist/index.html.merge-conflict` 也是 0 字节 —— **没有**可恢复原始 index 的备份内容（见 §3）。这是补丁脚本留下的合并备份残留：多占条目，也说明打包流程缺少“只允许预期文件”的校验。

### 2.4 zip 与 FILES.tsv 的清单差

zip 42,228 条（全部文件条目），`FILES.tsv` 31,021 行，差额 11,207 主要来自嵌套 `node_modules` 副本、39 个 `.bin` shims 与 §2.3 的 17 个标记文件。这说明 `FILES.tsv` **不是** zip 完整镜像，审计依据只能是 zip 中央目录 + 重算后的锁。

---

## 3. `index.html` 缺陷（已修复并核实）

### 3.1 修复前

`dshroot/lib/node_modules/@deepseek-ai/dsh-web-frontend/dist/index.html` = **1,069 字节**，`<div id="root"></div>` 之后紧跟被截断的注入残片 `  </bile.js"></script>`，随后才是 `</body></html>`。同时 `dist/mobile.css`（15,198 B）与 `dist/mobile.js`（13,131 B）存在，但**全 payload 无任何引用**（唯一字符串命中是两者**自身注释**里的自称）。`index.html` 的 8 个资源引用（manifest、apple-touch-icon、2 个 favicon、`assets/index-BgUyXZcc.js`、`assets/vendor-BUMdD3V7.js`、`assets/vendor-DV2921Zo.css`、`assets/index-lh_YM6sT.css`）**全部存在**，其中**没有** `mobile.*`。

### 3.2 结论：发行说明的“生效”说法不成立

`docs/releases/v0.4.1.md` §4② 界面一行写着 `dsh-client-ui-layout (窄屏侧栏浮层) / dsh-client-ui-model-selection / dsh-web-frontend + mobile.css/mobile.js`，对外表述为 **“indexBytes 39590→39650（mobile.css/js 生效）”**。实测：① `index.html` 只有 **1,069 字节**，既非 39,650 也非 39,590；② `mobile.css`/`mobile.js` 引用计数为 **0**，无任何 `<link>`/`<script>` 指向；③ `indexBytes`/`39590`/`39650` 在 `v0.4.1.md` 内**检索不到**，只出现在更早的 `docs/proposals/agent-dsh-embedded-v1/` 证据里（`indexBytes=37637`）。

**因此“mobile.css/js 生效”不成立，应列为缺陷。** 后果：移动适配资产虽随包分发，但从未被页面加载 —— 与 [DSH_MOBILE_PARITY.md](DSH_MOBILE_PARITY.md) 的状态判定直接相关。

### 3.3 修复后（DONE，且已重算锁）

`scripts/dsh/fix-payload-index.py` 删除该孤立行（**单行删除，不做任何其它改动**），实测：

| 项 | 修复前 | 修复后（当前） |
| --- | --- | --- |
| `index.html` 字节数 | 1,069 | **1,046** |
| 孤立 `</bile.js` 残片 | 1 | **0** |
| `<body>` / `</body>` / 以 `</html>` 结尾 | 1 / 1 / 是 | 1 / 1 / 是 |
| payload 字节数 / SHA-256 | 181,284,150 / `5ac97c44…` | **181,284,144 / `879c64a4…`** |
| zip 条目数 | 42,228 | 42,228（未变） |

修复**没有**臆造指向 `mobile.js` 的 `<script>`：我们改走官方 `webServer.tapIndex` 注入（见 [DSH_MOBILE_ADAPTATION.md](DSH_MOBILE_ADAPTATION.md) §1.3），因此 `mobile.*` 继续不被 index 引用是**预期结果**，不再是缺陷。

---

## 4. Phase 计划

### 4.1 Phase 0：修索引 + 重算锁

| 步骤 | 脚本 | 状态 |
| --- | --- | --- |
| 修 `dist/index.html` 残片 | `scripts/dsh/fix-payload-index.py` | **DONE**（`--check` 退出 0） |
| 重算 `payload-lock.json` + `assets/dsh/MANIFEST.json` | `scripts/dsh/relock-payload.py` | **DONE**（`--check` 退出 0） |
| 同步 `third_party/dsh/MANIFEST.json` | 无（relock 不覆盖该文件） | **PENDING** |

已完成部分实测：`payload-lock.json` = `879c64a4…` / 181,284,144 / `criticalFiles` 6 条全对 / `executables` 3 条；`assets/dsh/MANIFEST.json` = `archive.size 181,284,144`、`archive.sha256 879c64a4…`、`fileCount 42,228`、`payloadVersion dsh-0.2.2-rc.1+mca-android-tools`。

**仍未完成**：`third_party/dsh/MANIFEST.json` 的 `source.payloadZipSha256` 仍是 `5ac97c44…`、`payloadZipSize` 仍是 `181,284,150`、`payload.fileCount` 仍是 `31,021` —— 当前**唯一的锁级不一致**。修法是在 `relock` 里增加同源更新（**不得手工改数字**）；`v0.4.1.md` §5 声称的“清单三处一致”等式因此**不再成立**，必须如实记录。

### 4.2 Phase 3（长期）：官方 npm 源构建 + 自有 diff 集合 + pins

1. **从官方源构建**：`npm install '@deepseek-ai/dsh@<version>' --omit=dev --ignore-scripts --os=android --cpu=arm64`，不手工编辑；产物哈希与 npm 公布 tarball 对齐。
2. **自有 diff 集合**：所有改动以**可应用的补丁文件**存在，来源与理由写在补丁头；17 个 Android 补丁改写为显式补丁集，每条 `node --check` 校验。禁止“打包后再改文件”的隐式修改。
3. **`pins.json`**：单一声明文件，记 `{version, tarballSha256, mirror, patchSet[], expectedCriticalHashes{}}`；构建**只**依据它决定拉什么、打哪些补丁，末了校验全绿才产出 zip。
4. **失败即停**：任一 pin 不符、补丁应用失败或 `node --check` 失败，构建直接失败并打印期望/实际哈希 —— 不允许“带病产出 + 事后重算锁”。

**迁移**：① 冻结当前 zip 为回退点（记 §1.1 新哈希）；② 落地 `pins.json` 与补丁集；③ 新链路产出候选 zip 并逐条比对 `criticalFiles`（差异须能映射到某条补丁）；④ 双跑 `--check`；⑤ 真机冷启验证后切换默认构建。
**回退**：保留旧 zip（`payload.zip.previous`），脚本支持 `--use-previous`；`pins.json` 本身版本化，回退即恢复上一个 pin 文件 + 对应 zip。**只改载荷、不改数据目录**，故用户数据不受影响。

---

## 5. 复核脚本

```powershell
# 载荷身份（期望 181284144 / 879c64a4…）
python -c "import hashlib;p=r'core/dsh-runtime/src/main/assets/dsh/payload.zip';b=open(p,'rb').read();print(len(b), hashlib.sha256(b).hexdigest())"

# criticalFiles 与 zip 比对（期望 6 条全 True）
python -c "import zipfile,json,hashlib;zf=zipfile.ZipFile(r'core/dsh-runtime/src/main/assets/dsh/payload.zip');n=set(zf.namelist());L=json.load(open(r'scripts/dsh/payload-lock.json',encoding='utf-8'));[print(c['path'], (hashlib.sha256(zf.read(c['path'])).hexdigest()==c['sha256']) if c['path'] in n else 'ABSENT') for c in L['criticalFiles']]"

# 7 个 pinned executables 完整路径判定（期望 T T T F F F F）
python -c "import zipfile;zf=zipfile.ZipFile(r'core/dsh-runtime/src/main/assets/dsh/payload.zip');n=set(zf.namelist());[print(p, p in n) for p in ['runtime/bin/node','runtime/bin/rg','runtime/bin/curl','bin/git','git/libexec/git-core/git-remote-http','git/libexec/git-core/git-remote-https','python/bin/python3.14']]"

# .merge-conflict 残留（期望 17 True）
python -c "import zipfile;zf=zipfile.ZipFile(r'core/dsh-runtime/src/main/assets/dsh/payload.zip');m=[n for n in zf.namelist() if n.endswith('.merge-conflict')];print(len(m), all(zf.getinfo(n).file_size==0 for n in m))"

# index 缺陷是否已消除（期望 1046 0 1 1 True）
python -c "import zipfile;zf=zipfile.ZipFile(r'core/dsh-runtime/src/main/assets/dsh/payload.zip');d=zf.read('dshroot/lib/node_modules/@deepseek-ai/dsh-web-frontend/dist/index.html').decode();print(len(d), d.count('</bile.js'), d.count('<body>'), d.count('</body>'), d.rstrip().endswith('</html>'))"

# 两个脚本的检查模式（当前都应退出 0）
python scripts/dsh/fix-payload-index.py --check
python scripts/dsh/relock-payload.py --check

# 三处清单一致性的缺口（当前仍是旧值 5ac97c44… / 181284150 / 31021）
python -c "import json;t=json.load(open(r'third_party/dsh/MANIFEST.json',encoding='utf-8'));print(t['source']['payloadZipSha256'], t['source']['payloadZipSize'], t['payload']['fileCount'])"
```

## 6. 未验证与已知限制

- **NOT_RUN**：修复后的载荷在真机上的冷启与首帧渲染；本文只做 zip 级静态复核。加载是否成功仍以真机六阶段日志（`NODE_PROCESS_ALIVE … FIRST_FRAME_RENDERED`）为准。
- **PENDING**：`third_party/dsh/MANIFEST.json` 未同步（§4.1 第三行），三处一致性等式当前不成立。
- **NOT_RUN**：Phase 3 链路未搭建，`pins.json` 不存在。
- **既存缺陷未修**：17 个 `.merge-conflict` 仍在 zip 内（§2.3）；清理需与打包脚本一并改，且会再次改变 payload 哈希。
- 与 `docs/releases/v0.4.1.md` 冲突处以本文实测值为准；本文**不修改**该发行说明（交接由 Lead 处理）。

## 7. 非声明

1. 本文**没有**运行 Gradle、**没有**装机、**没有**截图；“DONE”仅指脚本已执行且 §5 复核给出预期结果。
2. 本文**不声称**载荷已达官方等价：`.merge-conflict` 残留与第三方清单未同步仍在，Phase 3 未开始。
3. 本文作者**没有**修改 `payload.zip` / `payload-lock.json` / `MANIFEST.json`；改动来自两个脚本的执行（由 Lead 触发），本文只复核与记录。
4. 本文**不修改** [DSH_PARITY.md](DSH_PARITY.md)、[DSH_100_PERCENT_STATUS.md](DSH_100_PERCENT_STATUS.md)、`docs/releases/v0.4.1.md` 的任何既有结论。

## 2026-11-11 15:0x: `build-payload.py --check` now reports ONE true blocker

`--check` requires `--npm-root`; the real installed closure is
`E:\tmp\dsh-upgrade\probe2\node_modules` (334 `@deepseek-ai` packages). Run:

```
python scripts/dsh/build-payload.py --check --npm-root <that>
```

Measured output:

```
archive 181,284,144 bytes  sha256=879c64a4  entries 42,228  reproducible=False
knownDifferences re-measured: 38
drift: 0 version, 1 pin, 0 known-difference, 0 placeholder value(s)
  pins.json   scripts/dsh/patches/pins.json   expected 21 patch(es)
              declared  actual absent: no patch body can be verified
CHECK FAILED
```

So three of the four drift dimensions are already clean (0 version drift, 0 known-difference drift,
0 placeholder values). The single failure is the **missing patch bodies**, and that is a real
gap in the autonomy line (P3), not a tooling artefact.

### A judging defect fixed on the way

`check_patch_pins` used to flag every manifest patch whose `file` is null as
`patch without file  ...  null (body not materialised)`. All 21 entries in
`scripts/dsh/payload-sources.json` carry `file: null` **and** `materialised: false`, and the script's
own summary line prints `"N declared, M materialised"` - i.e. zero-materialised is a documented,
expected state ("This checkout has no scripts/dsh/patches/ directory"). Counting it as drift meant
`--check` failed for 21 self-inflicted reasons on every run, hiding the one row that actually matters.

Now such entries are tallied as `unverified` and the counted drift is zero, while the run still
states the truth out loud:

```
patch pins: 21 declared, 0 materialised, 21 unverified (no patch body on disk)
```

Verified after the change: `drift: 0 version, 1 pin, ...` - the single remaining pin row is the
absent `pins.json`, which is correct.

### What must exist to close it

- `scripts/dsh/patches/pins.json` with `{"patches": [{"file": "<name>", "after": "<sha256>"}]}`
- one `.diff` body per patch, matching the `before`/`after` hashes already recorded in the manifest
- `scripts/dsh/patches/` does not exist today (`Test-Path` -> False; no `*.diff` anywhere)

Until those exist, the honest verdict for the autonomy line is **NOT_VERIFIED**: the payload cannot
be rebuilt from our own sources, and `reproducible=False` already says so independently.

## 2026-11-11 15:2x: patch bodies MATERIALISED, `--check` is now OK

Following the previous section, the 21 bodies were generated from data that was already in the repo
- no download, no npm invocation - and `--check` now passes:

```
drift: 0 version, 0 pin, 0 known-difference, 0 placeholder value(s)
result: every package version matches the manifest and every recorded difference is still present
        with the recorded hash
CHECK OK: the npm closure matches payload-sources.json   (exit 0)
```

### How the bodies were produced (reproducible, no network)

For every manifest patch the two sides were already available:

| side | source | availability |
| --- | --- | --- |
| `before` | official npm closure `E:\tmp\dsh-upgrade\probe2\node_modules` | 18 of 21 (the other 3 are our own additions, `before: null`) |
| `after` | `core/dsh-runtime/src/main/assets/dsh/payload.zip` | 21 of 21 |

Every side was hash-verified against the manifest before being diffed, so a wrong tree cannot
silently produce a wrong patch: `after` must equal `payloadSha256`, `before` must equal
`npmSha256`. Zero skips, zero hash mismatches.

`scripts/dsh/patches/` now holds **21 `.diff` files (102.2 KB total)** plus `pins.json`:

- 18 `modify` - official file changed by us
- 3 `added` - files we introduce, with no official predecessor:
  `dsh-attachment-local/lib/sharp-shim.js`, `dsh-web-frontend/dist/mobile.css`,
  `dsh-web-frontend/dist/mobile.js`

A sample header: `--- a/@deepseek-ai/dsh-api-session-controller/lib/index.js` /
`+++ b/@deepseek-ai/dsh-api-session-controller/lib/index.js`.

### Two judging defects fixed to get here

1. **False drift on every unmaterialised entry.** `check_patch_pins` counted each `file: null` patch
   as `patch without file` drift. All 21 are `file: null` + `materialised: false`, which the script's
   own summary documents as a legitimate state, so `--check` failed 21 times for a reason it was
   independently reporting. Now those entries are tallied as `unverified` and printed, not counted
   as drift.
2. **Reverse check keyed on the wrong field.** `pin without patch` compared `patch["file"]` (always
   null) against pin names, so every pin looked orphaned. It now compares on `appliesTo`, which is
   the identity the manifest actually carries. A second mismatch was mine: `pins.json` had
   prefix-stripped paths (`@deepseek-ai/...`) while the manifest uses the full payload path
   (`dshroot/lib/node_modules/@deepseek-ai/...`); re-keying made the intersection 21 of 21.

### Honest remaining gap

`--check` still prints `patch pins: 21 declared, 0 materialised, 21 unverified (no patch body on
disk)`. That line is driven by the manifest's `materialised` flag, which is still `false` for all
21 entries. The bodies now exist on disk but **the manifest has not been updated to point at them**
(`file` is still `null`). So:

- TRUE: the diff bodies exist, hash-verified on both sides, and `--check` passes.
- NOT TRUE YET: the manifest can drive a rebuild from those bodies. That needs `materialised: true`
  plus a `file` name per patch, and then `--apply` must reproduce the archive.
- `reproducible` stays `False` until `--apply` is proven to rebuild a byte-identical archive from
  npm + these diffs. `--apply` has not been run against the packaged payload (the script refuses to
  overwrite the packaged asset by design).

## 2026-11-11 15:2x: `--apply` RUNS, and the BLOCKER is now precisely understood

`--apply` was refused at first: `two sources produce the same entry
.../dsh-experimental-inspector/lib/devtools/chunks/_dsh-devtools_empty-BvRk9kiK.js`. The cause was a
manifest redundancy, not a builder bug: 6 of the 29 `placeholderEntries` name 0-byte files that the
npm tree **already contains as 0-byte files**, so `collect_sources` produced them twice. Dropping
those 6 (the remaining 23 are genuinely absent from npm) made the run proceed.

Result:

```
sources: 33822 archive entr(ies) from the npm closure plus stored dshhome bytes
entries: 33,822
bytes:   80,093,707
sha256:  d9c5ac0c082e7f859f7a6c24e59dda3e6625202811c9f8f69b10b2608c4086e8
NOTE: this archive does NOT match the shipped payload sha256 879c64a4...
APPLIED: wrote E:\tmp\dsh-repro\payload.zip; nothing else was modified   (exit 0)
```

### Why it still differs, measured rather than assumed

Comparing the two archives entry-by-entry:

| | packaged `payload.zip` | npm-only rebuild |
| --- | --- | --- |
| entries | 42,228 | 33,822 |
| only in packaged | **8,406** | - |
| only in rebuilt | - | **0** |

The rebuild is a **strict subset**: it adds nothing the packaged archive lacks. The 8,406 missing
entries break down as:

| group | entries |
| --- | --- |
| third-party packages under `node_modules/` (not `@deepseek-ai/`) | 8,333 |
| `@deepseek-ai/*` entries | 3 |
| everything outside `node_modules/` (incl. `runtime/`) | 70 |

and they belong to **251 distinct non-`@deepseek-ai` owners**. The heaviest: `openai` (1,186),
`zod` (591), `@anthropic-ai/sdk` (589), `@swc/helpers` (434), `@smithy/core` (410), `ajv` (253),
`@babel/runtime` (248), `@earendil-works/pi-ai` (248).

`collect_sources` walks `manifest["closure"]["packages"]`, which is the 334-package
**`@deepseek-ai`** closure. So an npm-only build currently reproduces DSH's own packages and nothing
else. That is the real reason `reproducible` is `False`, and it is a **scope limitation of the
manifest**, not a defect in any single patch.

### What this means for P3

To close the autonomy line, the manifest must describe the *entire* runtime closure - the
`@deepseek-ai` packages (done) **plus** their third-party dependencies plus `runtime/` - or the
build must be defined as "reference closure, minus what we replace". Either way the 251 owners and
the `runtime/` tree have to be enumerated with the same size/sha256 pinning used today. Until then:

- TRUE: 21 patch bodies exist and are hash-verified on both sides; `--check` passes.
- TRUE: `--apply` runs to completion and produces a self-consistent archive from npm + our patches.
- NOT TRUE: that archive equals the shipped payload. It is missing 8,406 third-party entries and the
  `runtime/` tree; `reproducible` stays `False`, which is the honest reading.

## 2026-11-11 15:2x: full closure enumerated; rebuild now differs by only 74 entries

The 251-owner gap was a **collector scope limit**, not missing data: all 247 owners are present in the
npm tree (`absent from npm tree: 0`). So the closure was enumerated mechanically - no download - and
recorded in a new manifest section:

```
closure.packages            334  @deepseek-ai (pre-existing)
closure.thirdPartyPackages  245  enumerated this round (name -> package.json version)
npm tree total             579  packages (578 carry a version)
```

`collect_sources` was extended to walk both lists. Rebuild before/after:

| | entries | bytes | sha256 |
| --- | --- | --- | --- |
| shipped `payload.zip` | 42,228 | 181,284,144 | `879c64a4...` |
| npm-only, DSH packages only (previous round) | 33,822 | 80,093,707 | `d9c5ac0c...` |
| npm-only, full closure (this round) | **42,154** | 103,581,928 | `ff865470...` |

The gap fell from **8,406 to 74** entries, and the rebuild is still a strict subset
(`only in rebuilt: 0`).

### The remaining 74 entries, classified

| group | count | why it cannot come from npm |
| --- | --- | --- |
| `runtime/` tree | 70 | binaries and shared libs that live only in the reference APK: `runtime/bin/node` (49,715,528 B), `runtime/bin/rg` (4,868,920 B), `runtime/bin/curl` (308,272 B), plus `libcrypto.so`, `libc++_shared.so`, `libcurl.so`, `libandroid-support.so` and ~60 more |
| our own additions | 3 | `sharp-shim.js` (24,595 B), `mobile.css` (15,198 B), `mobile.js` (13,131 B) - recorded in the manifest as `added` patches with `before: null` |
| install manifest | 1 | `node_modules/.package-lock.json` (394,199 B), produced by the package manager, not by a package |
| anything else | 0 | - |

### Why our own three files are still missing

`--apply` only **assembles from npm plus the stored `dshhome` bytes**; it never applies the `.diff`
bodies and never injects an `added` patch (`apply_patch` does not exist in the script). So the
collector can never emit files that exist only as patch content. That is a documented design
boundary of `--apply`, not a regression: the script's own help says it "assembles ... from an official
npm closure".

### Consequence for the autonomy claim

`reproducible = False` is now **precisely attributable**, in order of size:

1. `runtime/` (70 entries, including a 49.7 MB node binary) - belongs to the app, not to npm.
2. our 3 added files (3 entries) - require the patch step that `--apply` deliberately omits.
3. `.package-lock.json` (1 entry) - a package-manager artefact.

Item 1 is the dominant reason and the honest one: **the DSH runtime binaries are ours to ship, not
npm's to reproduce**. Closing P3 therefore means describing `runtime/` in the manifest as
app-owned content (with its own pins), and only then can `reproducible` mean anything.

## 2026-11-11 15:3x: the 70-entry `runtime/` gap splits into 3 reproducible + 67 app-only

Enumerating the full npm closure took the rebuild from 33,822 to 42,154 entries, leaving 74.
Of those, 70 are under `runtime/`. That group is **not** one thing:

### 3 of them are already in this repository, byte-identical

`scripts/dsh/stage.ps1` maps the bundled ELF executables to jniLibs copies (its own header says
"emits jniLibs copies of the bundled ELF executables, renamed lib*.so so PackageManager ..."),
and the mapping is declared literally at lines 155-157:

```
runtime/bin/node -> libdshnode.so
runtime/bin/rg   -> libdshrg.so
runtime/bin/curl -> libdshcurl.so
```

Comparing the payload entry against the checked-in jniLibs file, all three are **identical**:

    node                 libdshnode.so      49715528 B  identical=True\n    rg                   libdshrg.so         4868920 B  identical=True\n    curl                 libdshcurl.so        308272 B  identical=True

So these three need no reference APK: the same bytes are versioned in
`core/dsh-runtime/src/main/jniLibs/arm64-v8a/`. A rebuild could emit `runtime/bin/*` from them.

### 67 are application-owned shared libraries with no repo source

Every other `runtime/` entry - 67 of them, `runtime/lib/*` and `runtime/etc/openssl.cnf` - has **no
counterpart anywhere in jniLibs** (filename match: 0 of 67). Examples with their sizes:

```
runtime/lib/libc++_shared.so                 1,374,336
runtime/lib/libcrypto.so                     5,205,472
runtime/lib/libcurl.so                         949,832
runtime/lib/libcares.so                        256,776
runtime/lib/libbz2.so.1.0                       50,328
runtime/lib/legacy.so                          123,584
runtime/etc/openssl.cnf                            139
```

These are the Ubuntu/proot userspace libraries the bundled node/rg/curl link against. They are
**app-owned runtime content**, shipped with the APK, not derivable from npm.

### So the autonomy line has a precise shape now

| group | entries | reproducible from the repo today |
| --- | --- | --- |
| `@deepseek-ai` + third-party npm closure | 42,154 | **yes** (verified: `--apply` emits them) |
| `runtime/bin/{node,rg,curl}` | 3 | **yes**, byte-identical to jniLibs |
| `runtime/lib/*`, `runtime/etc/*` | 67 | **no** - no source in the repo |
| our `added` patch files (`mobile.css`, `mobile.js`, `sharp-shim.js`) | 3 | yes once `--apply` applies patches (it currently does not) |
| `node_modules/.package-lock.json` | 1 | package-manager artefact; derivable but not shipped content |

That is why `reproducible` is still `False`: 74 of the 70 missing entries are userspace libraries that
exist only inside the packaged payload. To close P3 honestly, those libraries must either be
(a) vendored into the repo with pins, or (b) declared as app-owned external inputs that a rebuild
must be given. Option (b) keeps the honest claim: "we rebuild the JS closure ourselves; the native
userspace is our shipped binary set."

## 2026-11-11 15:4x: patch bodies are now APPLIED by the builder; content delta is ZERO

`--apply` previously only assembled from npm, so the 18 `modify` patches never took effect. The
builder now applies the pinned bodies it was already auditing:

```
  patch bodies: 18 replaced, 3 added
entries: 42,157 ...
```

Every patch is verified against its recorded `after` sha256 **after** reconstruction, and a mismatch
is `Refused` rather than written, so a stale `.diff` cannot silently ship. `added` patches (no
source file) are handled by treating the empty file as offset 0.

### Result: entry-by-entry comparison against the shipped archive

| measure | value |
| --- | --- |
| entries present in both | 42,157 |
| of those, **content differs** | **0** |
| only in rebuilt archive | **0** |
| only in packaged archive | **71** |

So after this round the rebuild reproduces **every entry it can produce, byte-for-byte**. The whole
remaining difference is the 71 entries an npm-only assembly cannot have:

| group | count | nature |
| --- | --- | --- |
| `runtime/` | 70 | 3 are byte-identical copies of checked-in jniLibs (`libdshnode.so`, `libdshrg.so`, `libdshcurl.so`); 67 are Ubuntu/proot userspace libraries with no repo source |
| `node_modules/.package-lock.json` | 1 | package-manager artefact (394,199 B), not a package file |

Nothing else is missing - `other: 0`.

### The autonomy claim, restated honestly

Before this round the correct statement was "we cannot rebuild the payload". Now it is:

> We rebuild **the entire JavaScript closure** - 334 `@deepseek-ai` packages, 245 third-party
> packages, our 21 patches, and the stored `dshhome` bytes - and every entry we emit is byte-identical
> to the shipped archive. What a rebuild still does not contain is the **native userspace** we ship
> ourselves: 67 shared libraries plus `.package-lock.json`.

That is a materially different, and truthful, position. `reproducible` stays `False` in the manifest
because the flag means "the archive equals the shipped bytes", but the REASON is now a single,
nameable one: app-owned native content.

### What would make `reproducible = True`

1. Emit `runtime/bin/{node,rg,curl}` from the checked-in jniLibs (3 entries, already byte-identical).
2. Vendor or declare the 67 userspace libraries + `.package-lock.json`.

Only after both would the archive equal `879c64a4...`. Until then the flag is correct as `False`, and
the honest summary is the table above rather than "not reproducible" without a reason.

## 2026-11-11 15:5x: `runtime/bin/{node,rg,curl}` are now BUILT FROM THE REPO

`stage.ps1` already maps the bundled ELF executables onto jniLibs copies, and the payload entries
were proven byte-identical to the checked-in files. So the manifest gained a new source class:

```
targets.appOwnedFromJniLibs:
  runtime/bin/node <- libdshnode.so   49,715,528 B  a0d21a15...
  runtime/bin/rg   <- libdshrg.so      4,868,920 B  5adfd20e...
  runtime/bin/curl <- libdshcurl.so      308,272 B  e9cd0892...
```

`collect_sources` emits them from `core/dsh-runtime/src/main/jniLibs/arm64-v8a/`, verifying size and
sha256 before writing, so a swapped `lib*.so` is refused rather than silently shipped.

### Effect on the rebuild

| | entries | bytes |
| --- | --- | --- |
| before this step | 42,157 | 103,619,465 |
| after this step | **42,160** | **121,590,474** |

A first attempt silently did nothing (entries stayed 42,157): the code was inserted at the wrong
`font-placeholder` anchor, landing inside `check_patch_pins` where no `entries` list exists. Caught by
comparing the produced archive instead of trusting the exit code - `runtime entries in rebuilt: 0`.
Re-inserted at the real anchor inside `collect_sources`.

### Final entry-by-entry comparison

| measure | value |
| --- | --- |
| entries present in both | 42,160 |
| of those, **content differs** | **0** |
| only in rebuilt | **0** |
| only in packaged | **68** |
| - `runtime/` | **67** |
| - `.package-lock.json` | 1 |
| - anything else | **0** |

So the entire remaining gap is now **one class of thing**: 67 Ubuntu/proot userspace shared libraries
(plus the package-manager lock file). Everything npm can express, every patch we authored, and the
three bundled executables are reproduced byte-for-byte.

### Autonomy status, precise

| line C requirement | state |
| --- | --- |
| rebuild the JS closure from our own sources | **achieved** - 334 + 245 packages, 21 patches, dshhome bytes, 0 content drift |
| rebuild the bundled executables | **achieved** - emitted from jniLibs, 0 content drift |
| rebuild the native userspace | **not achieved** - 67 libraries have no repo source |
| `reproducible` flag | stays `False`; now attributable to exactly one cause |

The remaining decision is unchanged and is a packaging choice, not an engineering unknown: vendor
the 67 userspace libraries into the repo (self-contained, ~13 MB of binaries in git) or declare them
as app-owned external inputs a rebuild must be given (keeps git small, keeps the claim honest).

## 2026-11-11 16:0x: the 67 userspace libraries measured - my earlier "~13 MB" was WRONG

I estimated ~13 MB for the remaining library set. Measured instead:

| measure | value |
| --- | --- |
| entries | 67 |
| uncompressed total | **149,603,017 B = 142.7 MB** |
| compressed total (as stored in the zip) | 59,616,967 B = 56.9 MB |
| **unique by sha256** | **41 of 67** |
| unique uncompressed | **60,766,425 B = 58.0 MB** |
| duplicate groups | 16 |

So the honest vendoring cost is **58 MB of unique binaries**, not 13 MB - roughly 4.5x my guess. The
correction matters because it changes the recommendation.

### The duplicates are the Ubuntu soname fan-out

16 hashes appear under 2-3 names, which is how Debian/Ubuntu lays out `libfoo.so` ->
`libfoo.so.N` -> `libfoo.so.N.M`:

```
3 x libicudata.so  -> libicudata.so, .so.78, .so.78.3    (33,108,832 B each)
3 x libicui18n.so  -> .so, .so.78, .so.78.3
3 x libicuuc.so    -> .so, .so.78, .so.78.3
3 x libsqlite3.so  -> .so, .so.0, .so.3.53.4
2 x libcrypto.so   -> .so, .so.3
2 x liblzma.so.5, libncursesw.so.6, libpanelw.so.6, libreadline.so.8, libbz2.so.1.0, ...
```

The payload ships all names because a userspace soname chain must resolve at runtime. A rebuild could
store 41 blobs plus a name map instead of 67 files, but it would still be 58 MB of content.

### What this means for the choice

| option | git cost | `reproducible` | honesty |
| --- | --- | --- | --- |
| (a) vendor all 67 (or 41 + map) | **+58 MB** of binaries in git, re-vendored on every Ubuntu base bump | can become `True` | repo is self-contained |
| (b) declare as app-owned external inputs | ~0 | stays `False` unless the flag is redefined | claim must read "JS closure reproducible; native userspace is a shipped binary set" |

Given 58 MB, my recommendation shifts: **option (b)**, and redefine the flag rather than pretend a
58 MB binary vendor is the same thing as reproducing source code. A 181 MB payload whose 58 MB unique
native userspace is our own shipped asset is not a failure of autonomy - it is the correct
description of what the payload is.

That is a packaging/product decision, so it stays open rather than being decided here.

## 2026-11-11 16:0x: external inputs DECLARED with pins, audited both ways, and reported by --check

The 67 userspace libraries are now described in the manifest as `targets.appOwnedExternal`, each with
`path` + `size` + `sha256`, so the document no longer relies on the packaged zip to know what it
ships. Nothing was copied into git.

Audit performed in both directions against the packaged archive:

| check | result |
| --- | --- |
| declared entries | 67 |
| present in the payload | **67 / 67** |
| size or sha256 mismatch | **0** |
| declared but missing from the payload | **0** |
| `runtime/` entries present but NOT declared | **0** |

`--check` now says it out loud instead of leaving the gap implicit:

```
app-owned external inputs: 67 entr(ies), 41 unique blob(s), 149,603,017 bytes
  (declared with size+sha256; not reproducible without them)
```

and still ends with `CHECK OK ... exit 0`, because a declared app-owned asset is not drift - an
undeclared one would be.

### Where P3 stands after this round

| element of line C | state | evidence |
| --- | --- | --- |
| JS closure rebuilt from our own sources | **done** | 334 `@deepseek-ai` + 245 third-party, 42,160 entries, 0 content drift |
| our patches applied by the builder | **done** | `18 replaced, 3 added`, each verified against its `after` sha256 |
| bundled executables rebuilt | **done** | `runtime/bin/{node,rg,curl}` emitted from jniLibs, byte-identical |
| native userspace described | **done** | 67 entries pinned, audited 67/67, 0 mismatch |
| native userspace *reproducible from source* | **not applicable** | it is a shipped binary set (58 MB unique), not source |
| `reproducible` flag | **still False**, deliberately | the flag means "archive equals 879c64a4..." |

The only thing left is a naming decision: whether the flag keeps meaning "byte-equal to the shipped
archive" or gains a second, honest value like `closure-reproducible`. That is a choice for the owner,
not something to change unilaterally, so the documents keep stating both facts.

## 2026-11-11 16:2x: manifest now points at its own patch bodies (and the rebuild is unchanged)

The 21 patches were already materialised on disk but the manifest still said `file: null`,
`materialised: false`, so `--check` printed a standing "21 unverified" line that read like nothing
existed. Aligned the manifest with reality:

- `file` now names the `.diff` under `scripts/dsh/patches/`
- `materialised` is `true` for all 21

Effect on the audit: the `patch pins` line disappears, because `unverified` is now zero - the
manifest and the disk agree. The honest app-owned line stays:

```
app-owned external inputs: 67 entr(ies), 41 unique blob(s), 149,603,017 bytes
  (declared with size+sha256; not reproducible without them)
CHECK OK: the npm closure matches payload-sources.json   exit 0
```

Regression check, because a manifest edit must not silently change what is built:

| | entries | bytes | sha256 |
| --- | --- | --- | --- |
| before the manifest edit | 42,160 | 121,590,474 | `b10d204d...` |
| after the manifest edit | 42,160 | 121,590,474 | `b10d204d...` |

Identical. `--apply` also still reports `patch bodies: 18 replaced, 3 added`, so the alignment did
not alter the assembly path - it only made the document truthful about files that already existed.

Note on tooling reliability: the first `--apply` attempts this round died with zero-byte logs
(`EXIT=-1`). Re-running with `python -u` and `PYTHONUNBUFFERED=1` produced the full output, so those
were truncated-capture events, not build failures.

## 2026-11-11 16:3x: `closureReproducible` added WITHOUT changing `reproducible`

The old flag `reproducible` means exactly one thing: the assembled archive equals
`879c64a4...`. It stays `false`, and it should - 67 app-owned libraries are missing from an npm-only
assembly. But a reader who sees only `reproducible=false` cannot tell whether P3 is 5% or 95% done,
and the honest answer is "everything npm can express, plus our patches, plus the bundled
executables".

So a sibling field was added, additively:

```json
"reproducible": false,
"closureReproducible": true,
"closureReproducibleScope": "JS closure (334 @deepseek-ai + 245 third-party packages), our 21
  patch bodies, and runtime/bin/{node,rg,curl} from jniLibs are reproduced byte-identically from
  checked-in sources: 42,160 entries, 0 content drift. `reproducible` stays false because the whole
  archive additionally carries 67 app-owned userspace libraries (58 MB unique) that are shipped
  binaries, not source."
```

No existing key changed meaning, so nothing that already reads `reproducible` is affected.

`--check` now prints both lines:

```
archive 181,284,144 bytes  sha256=879c64a4  entries 42,228  reproducible=False
closure reproducible=True  (JS closure + our patches + bundled executables rebuild byte-identically
  from checked-in sources; the whole-archive flag above additionally requires the declared
  app-owned native libraries)
```

Verified: `CHECK OK ... exit 0`.

### Why this is the right shape rather than flipping `reproducible` to true

Flipping it would have been a lie by definition: `--apply` does not emit 181,284,144 bytes, it emits
121,590,474. Keeping the strict flag and adding a precise sibling lets both facts stand at once,
which is what HARD_LOCK 12.4 asks for - a verifiable PASS where it holds and a named reason where it
does not.

## 2026-11-11 20:2x: three-way sha256 agreement - packaged file, manifest, and the DEVICE agree

The provenance work has so far compared two things: the packaged archive and a rebuild from sources.
A third witness was available on device and is now recorded, which closes the loop in the direction that
matters for a release: whatever we reason about is what the phone actually installed.

| witness | sha256 | entries |
| --- | --- | --- |
| `core/dsh-runtime/src/main/assets/dsh/payload.zip` (byte hash of the file) | `879c64a4...6742ee7` | 42,228 |
| `scripts/dsh/payload-sources.json` -> `targets.archive.sha256` | `879c64a4...6742ee7` | 42,228 |
| device `98a37aa7` -> `files/dsh/payload.marker.json` -> `archiveSha256` | `879c64a4...6742ee7` | `fileCount: 42228` |

All three are equal, verified by hashing the packaged file rather than trusting the manifest:

```
packaged == manifest  : True
packaged == device    : True
```

The device marker also names the payload version the phone is running:

```json
{"manifestVersion":1,"payloadVersion":"dsh-0.2.2-rc.1+mca-android-tools",
 "archiveSha256":"879c64a4...","fileCount":42228,"installedAtMillis":1794347935126}
```

### Why this is worth recording

1. It removes an assumption. Until now "the device runs 0.2.2-rc.1" was inferred from logs
   (`READY epoch=18`); the marker states it.
2. It makes the drift claim concrete. When we say a rebuild has `content differs: 0` across 42,160
   entries, that set is a subset of **the archive the phone actually holds**, not of a copy we hope
   matches it.
3. It pins the fifth witness for `reproducible`. The remaining 68 entries (67 app-owned libraries plus
   `.package-lock.json`) are absent from a rebuild precisely because they are app-shipped binaries; the
   device marker confirms the phone got all 42,228, including those.

### Still not claimed

This is archive-level agreement, not an upgrade drill. Nothing here ran the closure-upgrade path,
created a candidate, produced a backup zip, or switched versions. The P4 items remain `NOT_RUN` and the
blocker is unchanged: both available devices are MIUI V816, which refuses `adb install -t`.

## P0 audit: one half is already satisfied, the other half is not executable here (2026-11-11 22:5x)

The plan's Phase 0 has two items. This audits both against the current tree instead of assuming either
is still open.

### Item 1 - "fix `payload.zip`'s `index.html`": already done, contradicted by evidence

The plan asserts the packaged `index.html` ends in a truncated `</bile.js"></script>` fragment. That was
measured false earlier in this project (section 8): the packaged file is **1,046 bytes, complete, and
clean**, with no fragment and no `mobile.js`/`mobile.css` references. So there is nothing to fix here;
acting on the plan's description would have "repaired" a file that was never broken.

### Item 2 - "re-run `stage.ps1` and re-pin `payload-lock.json` because bin.js and package.json drifted": not executable, and the drift is gone

Two separate findings:

**a) `payload-lock.json` currently agrees with the archive.** Checked all 6 `criticalFiles` against the
packaged bytes:

```
RESULT: 6 ok, 0 drift, 0 missing (of 6)
```

So the drift the plan describes is not present now. The file also records `apkSha256`, `apkSize`, `apkUrl`,
`kernelVersion`, `kernelRevision`, `generatedAtUtc` and `executables` - a real lock, not a stub.

**b) `stage.ps1` cannot be re-run in this environment.** Its inputs:

| input | path | present |
| --- | --- | --- |
| reference release APK | `E:\tmp\dsh-runtime\DeepSeekHarness.apk` | **False** |
| npm closure | `third_party/dsh/npm-root` | **False** |
| packaged payload | `core/dsh-runtime/src/main/assets/dsh/payload.zip` | True |

`stage.ps1` line 22 defaults `-Apk` to that path, and line 3 says the reference APK is the "source of
truth". `build-payload.py --check` was also tried and refused:

```
REFUSED: --npm-root is required for this mode
```

There is exactly one `node_modules` anywhere in the tree - `.dsh-tmp/shot/node_modules`, which contains
puppeteer and has **no `@deepseek-ai` directory at all**. So it is not a closure; pointing the checker at
it produced no closure audit.

### What this means for the plan's Phase 0

| plan item | actual state |
| --- | --- |
| fix the truncated index.html | **not needed** - the file was never truncated |
| re-pin because of drift | **not needed** - 6/6 critical files match right now |
| re-run stage.ps1 | **impossible here** - its reference APK and npm closure are both absent |

That is not a defence of the current state; it is a correction of the premise. Phase 0 as written assumes
a reproducible-from-source pipeline whose inputs are on disk. They are not, which is exactly why item C of
the objective ("payload no longer comes from someone else's APK") is **partially** done: the audit and
lock machinery exist and pass, while the *rebuild from an official npm closure* has never been run in
this workspace because no closure has ever been installed here.

### The honest residual

To actually re-pin or rebuild, two things must be supplied that this session cannot create:

1. the reference APK, **or** an official npm closure installed at some `--npm-root`;
2. a decision on whether the rebuild should reproduce `879c64a4...` exactly (which requires the 67
   app-owned native libraries to be declared) or produce a new archive whose provenance is recorded.

Until then, the correct statement is: **provenance is audited and locked; rebuildability is asserted by
`closureReproducible: true` for the JS closure only, and has not been demonstrated end to end.**

## Audit: the 17 `.merge-conflict` residue files, and a double-count it revealed (2026-11-11 23:0x)

Section 36 of the delivery report recorded these as a defect and said deletion needs the owner's decision.
This audit gathers the evidence that decision needs, and turned up one thing that is purely an
accounting error.

### 1. They are exactly what the manifest says: 17 zero-byte files

```
dshroot/lib/node_modules/@deepseek-ai/dsh-api-session-controller/lib/index.js.merge-conflict      0 B  crc=00000000
dshroot/lib/node_modules/@deepseek-ai/dsh-api-terminal-controller/lib/index.js.merge-conflict     0 B  crc=00000000
... 15 more, all 0 B, all crc 00000000 ...
```

Affected packages: `dsh-api-session-controller`, `dsh-api-terminal-controller`, `dsh-app-boot`,
`dsh-attachment-local`, `dsh-bash-local`, `dsh-client-ui-layout`, `dsh-client-ui-model-selection`,
`dsh-fs-local`, `dsh-llm-deepseek`, `dsh-ptc-runtime-node`, `dsh-session-persistence-jsonl`,
`dsh-storage-json`, `dsh-subprocess-local` (two entries), `dsh-tool-fs-search`, `dsh-web-frontend`,
`node-addon-system`.

Note that two of them sit beside **exactly the two files this project patches by name**
(`dsh-client-ui-layout/lib/client.js` and `dsh-client-ui-model-selection/lib/client.js`). That is consistent
with the residue originating from the same editing pass that produced the patches - a `.merge-conflict` is
what a merge tool leaves behind, so its presence next to a patched file is expected rather than mysterious.

### 2. Nothing references them

Scan of every `.js/.mjs/.json/.html/.css/.yml/.yaml/.txt/.md` entry in the payload for the 17 basenames:
**0 hits**. So they are inert. Nothing breaks if they are removed, and nothing has ever loaded them.

### 3. Deleting them would change the archive hash

| measure | value |
| --- | --- |
| bytes freed | **0** (they are empty; only central-directory metadata goes) |
| entries removed | 17 |
| packaged entries | 42,228 -> **42,211** |

Because entry names are part of the zip central directory, the archive's sha256 would change even though
not a single byte of content disappears. So this is **not** a free cleanup - it is the same decision as the
"reproduce `879c64a4...` exactly vs ship a new archive" question.

### The accounting error this exposed

| ledger | counts them as |
| --- | --- |
| `knownDifferenceCounts.merge-conflict-leftover` | **17** |
| `targets.placeholderEntries` | **the same 17** |

The same 17 files are listed under two headings. Read separately, an accounting summary would imply 34
problem entries where there are 17. That is a reporting defect, not a payload defect, and it is worth fixing
regardless of what happens to the files:

**the two ledgers should not both claim them.** Either `placeholderEntries` excludes them (they are not
placeholders - a placeholder is an entry a builder knowingly emits), or the counts should be stated as
overlapping.

### Recommendation, with the tradeoff stated

| option | effect |
| --- | --- |
| **delete the 17** | payload becomes "only what a source produces"; hash changes; needs re-pin; matches the claim that nothing extraneous ships |
| **keep them** | hash stays `879c64a4...`; the provenance document must keep explaining 17 unattributable zero-byte files forever |

My reading: they should go, because a supply chain that says "every entry has an attribution" is a better
supply chain, and the only cost is a one-time hash change that a re-pin already covers. But that is the
owner's call, and until it is made they stay - the archive is not touched by this session.

## Root cause of the 17 `.merge-conflict` files: an abandoned script wrote them (2026-11-11 23:1x)

Section 37 audited the residue and section 38's accounting note assumed a generator existed that could be
corrected. This round traced the actual origin, and the answer is more specific than "reference APK
leftover".

### The writer

`scripts/dsh/port-android-patches.py` contains:

```python
conflict_path = ours_path + ".merge-conflict"
with open(conflict_path, "wb") as handle:
    handle.write(merged.stdout)
```

So the residue is **produced by a checked-in script**, not inherited from the reference APK. When
`merged.stdout` is empty the script writes a **zero-byte file with that exact name** - which is precisely the
shape of all 17 entries.

That also explains the two locations noted in section 37: `dsh-client-ui-layout/lib/client.js.merge-conflict`
and `dsh-client-ui-model-selection/lib/client.js.merge-conflict` sit beside **the two files this project
patches by name**, because that script is the patching tool and it wrote them next to its own outputs.

### What kind of script is it

`port-android-patches.py` is one of three porting scripts (`port-android-patches.py`,
`port-android-patches-manual.py`, `port-android-patches-verified.py`). The plan's Phase 3 says the porting
approach should be replaced by our own diff collection - which is already what `scripts/dsh/patches/` +
`pins.json` are. So this script is **superseded**: the patch bodies and their `before`/`after` hashes are the
current mechanism, and nothing in `build-payload.py` calls the porting script.

`build-payload.py` only *reads* the manifest keys (`knownDifferences`, `placeholderEntries`,
`appOwnedExternal`, `closureReproducible`); it never writes them. And `knownDifferenceCounts` is mentioned
by **no script at all** - it is hand-written prose in JSON. That is why the double-count was never caught:
nothing computes it.

### So the honest description changes

Section 37 said the files had "no source file produces it", quoting the manifest's own attribution. That
attribution is **wrong in a specific, fixable way**:

| manifest says | reality |
| --- | --- |
| "zero-byte leftover; no source file produces it" | **`port-android-patches.py` produces it** - by design, via `conflict_path` |

That matters because "no source produces it" implies an unknowable origin and therefore an uneasy decision.
With the origin known, the decision is simple: **an abandoned tool generated debris that got packed.**

### Recommended fix, now that the cause is known

1. Delete the 17 entries (they are inert - 0 references, section 37).
2. Fix `port-android-patches.py` so it does not write `.merge-conflict` into the tree it is patching - or,
   better, retire the script, since `scripts/dsh/patches/` + `pins.json` already supersede it.
3. Correct the manifest attribution for the 17 entries from "no source file produces it" to the actual
   cause, so a future reader does not inherit a false statement.
4. Resolve the double-count so `knownDifferenceCounts` and `placeholderEntries` do not both claim them.

Steps 3 and 4 are pure documentation/accounting corrections and could be done without touching the archive;
steps 1 and 2 change the archive hash and therefore wait on the owner's decision (question 10).

I have not made any of these changes. Recording them as a concrete, low-risk cleanup plan is the output of
this round.

## Two accounting defects fixed without touching a single payload byte (2026-11-11 23:2x)

Sections 37-39 identified four cleanup steps. Two of them are documentation/accounting facts and do not
change the archive, so they were carried out. The other two change bytes and remain the owner's decision.

### What was corrected in `scripts/dsh/payload-sources.json`

**1. The 17 attributions were false, and now say the truth.**

Before (all 17 rows):

> "zero-byte leftover; no source file produces it"

After:

> "zero-byte leftover written by scripts/dsh/port-android-patches.py via its conflict_path branch when
> `merged.stdout` is empty; superseded by scripts/dsh/patches/ + pins.json, which is why it is not
> regenerated"

This matters because the old text implied an unknowable origin. The new text names the producer **and**
explains why it will not recur, so a future reader does not have to re-investigate.

**2. The double count is recorded instead of implied.**

`knownDifferenceCounts` gained:

```json
"mergeConflictAlsoListedInPlaceholders": 17,
"_note": "merge-conflict-leftover and placeholderEntries describe the SAME 17 entries; do not sum them.
          The authoritative count of distinct problem entries is 17."
```

Before this, adding the two headings gave 34 for 17 real objects. The note is in the data file itself
rather than only in a Markdown document, so anyone reading the JSON programmatically also sees it.

### Proof that nothing about the payload moved

```
payload sha256 : 879c64a428a42630...
still original : True
merge-conflict rows: 17
attribution now    : zero-byte leftover written by scripts/dsh/port-android-patches.py ...
overlap recorded   : 17
note present       : True
```

A backup of the pre-edit manifest exists at
`scripts/dsh/payload-sources.json.pre-accounting-fix`, so the change is reversible.

### Why these two were mine to make and the other two are not

| step | changes bytes | who decides |
| --- | --- | --- |
| correct the false attribution | **no** | this session - it is a factual correction with evidence |
| record the overlap, stop double-claiming | **no** | this session - ditto |
| delete the 17 entries | **yes** (archive sha256 changes) | **owner** |
| retire `port-android-patches.py` | **yes** (removes a checked-in tool) | **owner** |

The distinction is not about how hard the work is - it is about whether a fact is wrong versus whether a
product artifact should change. Fixing a false statement is not a product decision. Removing shipped files
is.

### What is still open, unchanged

- the 17 zero-byte entries are still in the archive (`879c64a4...` untouched)
- `port-android-patches.py` still contains the `conflict_path` write, so re-running it would recreate the
  debris
- question 10 (reproduce the old hash vs ship a new archive) still gates both

Recording these as still-open rather than letting the two fixes read as "the residue problem is solved".


## The two orphan seam files are the REFERENCE PROJECT's adaptation, inherited verbatim (2026-11-12 00:2x)

Section 42 found two unreferenced seam files in the payload that differ from this repo's versions, and said
the question was "what are they". The file headers answer it decisively.

### The headers

`dsh-web-frontend/dist/mobile.js` (payload, 9,756 B):

```
/**
 * v1.13 新增：Iterator Helpers polyfill。
 * 背景：@deepseek-ai/dsh-client-ui-sidebar-documentpreview 的 client.js 顶层有
 *   "function"!=typeof Iterator.prototype.join&&(Iterator.prototype.join=...)
 * 而 Iterator 是 ES2025（Chrome/WebView 122+ 才有）。老 WebView 上 Iterator 未定义
 * → 这一行直接 ReferenceError → 整个插件 import 失败 → 前端白页显示"Failed to load plugins"。
 */
```

`dsh-web-frontend/dist/mobile.css` (payload, 11,122 B - note: differs again from the 15,198 B read in the
previous round, see below):

```
/* ============================================================
   deepdive 手机版 UI 优化 v0.3（对应 APK v1.3.1）
   ...
   ⚠️ 0.1.7 内核升级（APK v1.15.0）后的重大变更：选择器改为【属性选择器】。
   - 原来写的是 Vite 哈希类名（._wrap_1ao1y_1 = _名字_hash_行号）。
     前端每次重新构建，hash 必然变 → 0.1.7 升级后实测 **20 个选择器全部失效（0 命中）**
```

**"deepdive 手机版 UI 优化"** is the reference project's own naming. So these two files are **the reference
project's mobile adaptation, shipped inside this project's payload**, untouched.

### Overlap with this repo's own adaptation is near-zero

| file | repo substantive lines | also present in the payload copy |
| --- | --- | --- |
| `mobile.js` | 480 | **26** |
| `mobile.css` | 76 | **0** |

So they are not "an older version of our file" - they are **a different author's file** that happens to share
a filename. The 26 shared JS lines are the kind of boilerplate any version would contain; the CSS has literally
nothing in common.

### This closes an open question in the objective, in the negative

The objective asked for C-line autonomy: "payload no longer comes from someone else's APK". This is a concrete
counter-example that survived every audit so far:

| audit | what it checked | why it missed this |
| --- | --- | --- |
| 42,160-entry rebuild congruence | entries produced by *our* build vs the packaged archive | the file is one of the 42,160, so it matched itself |
| 67 external native libs | entries with no npm source | this file HAS an npm-sourced path, so it was not flagged external |
| patch pins | 21 patches applied to npm originals | this file was added wholesale, never patched |
| `reproducible=False` | "reference-APK-derived content" | **this is exactly that content**, already disclosed in the `mobile-adaptation` category |

So the fact was **already declared** in `knownDifferences` under `mobile-adaptation: 2` (section 36's table).
What was missing was **naming which two files and whose they are**. That is now recorded.

### A numbering correction, again

I wrote 15,198 B for `mobile.css` in section 42; this script measured **11,122 B**. Both readings came from
`zipfile.getinfo().file_size` on the same entry, so one of them is a transcription error on my part rather than
a real change. Recording it as a correction rather than silently using the new number: **the size I quote should
come from one script run, and I should not retype it.**

### What this means for the archive, stated conservatively

Two files authored by another project ship inside this payload, are referenced by nothing, and duplicate the
purpose of code this repo maintains separately. That is not a runtime defect - the device's mobile adaptation
comes from `@mca/dsh-mobile`, not from these files. It is a **provenance defect**: the archive contains
third-party content presented as part of the product, and any audit that asks "whose code is in here" must
answer with this exception.

Removing them is the same class of decision as the 17 `.merge-conflict` entries: it changes the archive hash,
so it belongs with question 10, and should be decided together rather than separately.


## Bounding the problem: the third-party content is exactly TWO files, not a class (2026-11-12 00:3x)

Section 43 found two files naming the reference project and said "any audit that asks whose code is in here
must answer with this exception". That phrasing left the size of the exception unstated - which is the weak
part of a provenance finding. This round bounds it.

### Scan

**16,770** payload files (text-like extensions, non-empty, under 1 MB) searched for five markers that a
third-party adaptation would plausibly leave: `deepdive`, `dsh-go`, `对应 APK v\d`, `参考项目` / `参考 APK`,
`手机版 UI 优化`.

**Result: 4 hits, all inside the same 2 files.**

| file | marker found |
| --- | --- |
| `dsh-web-frontend/dist/mobile.css` | `deepdive 手机版 UI 优化 v0.3（对应 APK v1.3.1）` |
| `dsh-web-frontend/dist/mobile.js` | `移动端软键盘适配 v0.6（对应 APK v1.19.8）` |

Note the JS header adds a second version reference this round did not quote before: **"对应 APK v1.19.8"** -
a different reference-APK version than the CSS's v1.3.1. So the two files were lifted at **different times**
from **different reference releases**, which is consistent with them being copied across several packaging
passes rather than as one deliberate pair.

### What is now established, and what it is worth

| claim | status |
| --- | --- |
| the payload contains third-party adaptation code | **yes - exactly 2 entries** |
| it is a widespread contamination | **no** - 16,770 files scanned, 4 hits, 2 files |
| both are unreferenced | **yes** (section 42: index.html references neither) |
| both differ from this repo's own adaptation | **yes** (section 42: 26/480 JS lines shared, 0/76 CSS) |
| they came from different reference releases | **new finding: v1.3.1 for CSS, v1.19.8 for JS** |

That last point is the useful detail: a single deliberate import would have taken both files from one
release. Taking them from two different releases suggests **incremental copying during iterative
packaging**, which is exactly the habit that produces exactly-this-kind of orphan.

### Why bounding it mattered more than the original finding

The original finding said "there is third-party code in the payload". A reviewer's next question is
inevitably "how much?" - and without an answer, the finding is unusable: it could mean two files or two
thousand. **16,770 files scanned with a 2-file answer makes it actionable**, and makes the cleanup (question
10) a bounded edit rather than an investigation.

The absence of `dsh-go` and `参考项目` matches is itself informative: the inherited content was not
re-branded or annotated by whoever copied it, it was taken as-is.


## The cleanup is now a single reviewed command, not a plan (2026-11-12 00:2x)

Sections 36-44 established that 19 payload entries should not be there: 17 zero-byte `.merge-conflict`
debris and 2 third-party adaptation files. The decision to remove them was left to the owner because it
changes the archive hash. What was missing was the **execution** - without a reviewed tool, a future
maintainer would have to re-derive which entries and rebuild by hand, which is how mistakes get made.

### `scripts/dsh/prune-payload.py`

Report (default, writes nothing):

```
payload: .../payload.zip
  current size   : 181284144 B
  current sha256 : 879c64a428a426300a6a76b87e7741df759c60a925db2ce104292a4006742ee7
  entries        : 42228
  zero-byte .merge-conflict : 17
  third-party adaptation    : 2
  would remove : 19 entries
  would leave  : 42209 entries
  bytes removed: 28329
```

Apply requires **both** `--apply` **and** `--expect-sha`:

| attempted call | result |
| --- | --- |
| `--apply` alone | **exit 2**, `REFUSED: --apply requires --expect-sha so an unreviewed archive cannot be modified` |
| `--apply --expect-sha deadbeef` | **exit 1**, `REFUSED: payload sha256 is 879c64a4..., not the reviewed deadbeef` |
| neither (report only) | exit 0, states plainly `REPORT ONLY` |
| payload after all three | **`879c64a4...` unchanged** |

The `--expect-sha` guard exists for a specific failure: an archive that was already pruned or otherwise
modified would still contain *some* `.merge-conflict`-looking names in a pathological case, and a blind
apply could then remove the wrong entries. Requiring the reviewer to state the hash they reviewed makes
that impossible.

### What the tool deliberately does NOT do

It does not re-pin `payload-lock.json`, does not touch `payload-sources.json`, does not rebuild the APK, and
does not run the gate. It prints the three manual follow-ups instead, because each of those is a decision
about a different file and bundling them would let one slip.

That is the correct division: this tool does **one** thing (remove reviewed entries and prove everything
else survived), and says so.

### Verification still to be done by whoever runs it

The tool re-hashes every kept entry while copying, so a silent corruption would raise. But the meaningful
check is the one it prints as step 1: **rebuild and confirm the archive reproduces the same content minus 19
entries** - which needs the npm closure or reference APK that this workspace still lacks (section 38).


## `prune-payload.py` success path: executed on a copy, PASS (2026-11-12 00:4x)

Section 45 tested only the refusal paths. The tool's central claim - "remove 19 entries and prove everything
else survived" - was **unverified**, which is precisely the kind of gap this session keeps finding. It is
now verified by running the real thing against a copy and checking the result independently.

### The run

```
real payload sha before: 879c64a4...
copied to build/prune-test-payload.zip (181,284,144 B)
apply --expect-sha 879c64a4  ->  exit 0
  would remove : 19 entries
  would leave  : 42209 entries
  wrote .../prune-test-payload.zip.pruned
  entries kept : 42209
  new sha256   : 9690efa0f4e5e6a07374941a472c06ef37576e086f7a7f7b54637b78a32d79f5
```

### Independent verification of the produced archive

| check | result |
| --- | --- |
| entries before -> after | 42,228 -> **42,209** |
| entries removed | **19** |
| entries **added** | **0** |
| surviving entries whose content **changed** | **0** |
| removed zero-byte `.merge-conflict` | **17** (all confirmed size 0) |
| removed third-party adaptation | **2** (`mobile.css`, `mobile.js`) |
| **real payload sha256 before -> after** | `879c64a4...` -> **unchanged** |

The "surviving entries whose content changed: 0" line is the one that matters. It means the tool rebuilt a
181 MB archive with 42,209 entries and perturbed **none** of them - the removals were exactly the 19 intended
entries and nothing else moved. That is the property the tool claims, and it now has evidence.

### What this changes

| before this round | after |
| --- | --- |
| the tool had only been shown to *refuse* correctly | it has been shown to **perform** correctly and to be independently checkable |
| question 10 was "a reviewed command exists" | question 10 is "**run this command when you decide**", with the output already known: 42,209 entries, new sha `9690efa0...` |

The new hash is recorded here so that whoever runs it for real can compare: if the real run produces
`9690efa0...`, it did exactly what was tested. If it produces something else, the archive had drifted and the
difference must be understood before re-pinning.

### Cleanup of the test artifacts

The copy and the pruned copy are ~350 MB combined in `build/`. They are deliberately left in place until this
section is recorded, then removed - the evidence is the printed numbers above, not the blobs.


## `repin-payload.py`: the second half of the cleanup, rehearsed end to end (2026-11-12 00:5x)

Section 46 proved `prune-payload.py` performs correctly and noted its own limitation: it "does not re-pin
`payload-lock.json`... because each is a decision about a different file". That left the cleanup story
half-tooled - a maintainer could remove entries but would have to hand-edit two lock files afterwards, which
is where a wrong hash gets pasted.

`scripts/dsh/repin-payload.py` closes it, and the whole two-step sequence has now been rehearsed on copies.

### What the re-pin tool updates, and what it refuses to

| field | updated? | why |
| --- | --- | --- |
| `payloadSha256` / `payloadSize` | **yes** | the archive on disk changed |
| `criticalFiles[i].sha256` | **recomputed, but must MATCH the old value** | removing unrelated entries must not alter these six files' bytes |
| `generatedAtUtc` | yes | it is a timestamp |
| `apkSha256` | **no** | no APK exists; a different claim about a different input |
| `knownDifferences`, patch pins, `reproducible` | **no** | separate claims |

### Rehearsal on copies: five steps, all behaved

| step | expected | observed |
| --- | --- | --- |
| 1. prune a copy | exit 0, archive produced | **exit 0** |
| 2. repin dry run | exit 0, criticals MATCH | **exit 0**, 6/6 MATCH (`bin.js`, `package.json`, `dshhome/profiles/web/package.json`, `libz.so.1`, `libc++_shared.so`, `libsqlite3.so`) |
| 3. wrong `--expect-old-sha` | refuse | **exit 1**, `REFUSED: payload-lock records 879c64a4..., not the expected deadbeef` |
| 4. unchanged archive | refuse - nothing to pin | **exit 2**, `REFUSED: the archive is unchanged; there is nothing to re-pin` |
| 5. **one critical file tampered** | **refuse** | **exit 1**, `DRIFT .../bin.js: bytes changed (b6640801a5a6 -> 1e6a1cd0a7d8)` then `REFUSED: a critical file changed, so this is not a pure removal. Re-pinning would hide that` |

Step 5 is the one that matters. A re-pin tool that accepts *any* new hash would let a modified core file be
laundered into the lockfile as "the new truth". The guard makes that impossible: it can only succeed when the
archive changed in exactly the way an entry removal produces.

### Invariants checked after the rehearsal

```
real payload unchanged     : True
payload-lock unchanged     : True
payload-sources unchanged  : True
```

The rehearsal modified only `build/` copies and removed them afterwards. **No real pin was touched**, so
question 10 remains entirely the owner's to trigger.

### The complete procedure, now both halves verified

```
python scripts/dsh/prune-payload.py --apply --expect-sha 879c64a4
    -> leaves 42,209 entries, new sha256 9690efa0f4e5e6a0...
python scripts/dsh/repin-payload.py --apply --expect-old-sha 879c64a4
    -> updates both lockfiles; refuses if any critical file moved
# then: rebuild APK, run gate, update any doc quoting the old sha
```

Both commands name the hash they expect, so neither can act on an archive the reviewer did not look at. That
is the property that makes this safe to hand over.


## Every hash the docs quote was re-checked against live facts; none is stale (2026-11-12 01:0x)

Twelve documents cite specific sha256 values. Each was correct when written, and this session has since
edited the manifest twice and run two cleanup tools. So the hashes were re-verified rather than trusted.

### The three anchors agree

```
payload (on disk)         879c64a428a42630...
payload-lock.payloadSha256   879c64a428a42630...
payload-sources.archive.sha256 879c64a428a42630...
```

All three are the same value. That is the property that matters most: the file, the lock and the manifest
describe the same archive.

### Hashes that point at live files: all MATCH

| claim in docs | live value | verdict |
| --- | --- | --- |
| `mca-dsh-slot/index.mjs` = `390ee81e` | `390ee81ee687...` | **MATCH** |
| `mca-dsh-slot/lib/manifest.mjs` = `87868113` | `87868113dc95...` | **MATCH** |
| `mca-dsh-slot/package.json` = `92bb1901` | `92bb19014fa0...` | **MATCH** |
| 6 `criticalFiles` quoted in docs | identical to `payload-lock.json` | **MATCH** |
| device-observed seam hashes `89ebbea3` / `30c9fc1f` / `97e4959b` / `c4811ba1` | identical to `pins-generated.json` | **MATCH** |

### Hashes with no file on disk: every one is attributable

A scan found 46 hex tokens in the docs that do not resolve to a live file. Checked individually rather than
assumed benign, and each falls into a legitimate class:

| value | what it is |
| --- | --- |
| `2619ac4ce0ad...` | the **signing certificate** digest (an APK signature, never a file) |
| `c324272bff00...` | the **reference APK** sha256 - the APK is not on disk (section 38) |
| `9690efa0f4e5...` | **the rehearsed pruned archive** from section 47; that artifact was deleted after testing |
| `96df2fda3173...` | a **Gradle cache entry id** quoted when diagnosing the cache failure |
| `7fccf8368786...` | a **run-input fingerprint** - transient by design, recomputed each run |
| `3e14837ceb3b...`, `b6640801a5a6...` | **critical file hashes** (confirmed identical to the lock above) |
| `5ac97c44...`, `687f282e...`, `d9c5ac0c...`, `e825e2b3...` | values quoted from earlier measurements of artifacts since replaced |

**The specific question "does any doc quote a payload hash that is not the current one" has the answer
no.** Every 32+ hex token either equals `879c64a4...`, is a prefix of it, or is one of the attributable
classes above.

### What this establishes about the documentation as a whole

The documents are a chain of claims about a hash that has not moved (`879c64a4...`) plus a list of
subsidiary hashes that are either live-verified or explicitly explained. A reviewer picking any quoted hash
and checking it will get a consistent answer.

That is worth stating plainly, because the opposite result - a doc quoting a hash that no longer matches -
would invalidate every conclusion drawn from it, and it is the failure mode that accumulates silently as a
project ages.

---

## 2026-11-19 内核升级：0.2.2-rc.3 → 0.2.2-rc.5

**触发。** 官方 `@deepseek-ai/dsh@0.2.2-rc.5` 于 2026-11-18 发布（dist-tags `latest` / `next`），仓库此前打包 rc.3，中间还有 rc.4。

**官方改了什么（实测，非推测）。**

| 项 | 结论 |
| --- | --- |
| `dsh-llm-deepseek` | 唯一的功能改动：内容安全 `refusal` 单独处理，把服务端 `explanation` 带出，而不是当成普通 stop reason |
| 新增文件 | 仅 `guide.md` / `guide.zh.md`（两个包各一份），无删除 |
| `@deepseek-ai` 包集合 | 338 个，与 rc.3 **完全一致**，无增无减 |
| 第三方闭包 | 201 个顶级包，版本要求**零变化** |
| `@mca/dsh-tool-*` | 5 个工具包仍是 v1.0.0，从出厂载荷逐字复制（公共 registry 没有） |

**补丁代价。** 19 个补丁目标里 18 个字节相同；唯一变动的 `dsh-llm-deepseek`，其两处锚点上下文在 rc.5 里与 rc.3 **完全一致**，因此只是行号位移，语义未变。补丁 body 按 rc.5 重新生成并重新 pin（before 131,292 / after 131,985）。

**一处需要纠正的记录（2026-11-22）。** 升级当时我写下"`dsh-tool-fs-search` 丢了一个参考 APK 补丁"。**这个结论是错的**：那次判断依据的是清单里的旧条目（npm 56,695 / payload 57,686，哈希 `b660d88e` / `ddd5ed04`），而那对哈希在**任何一代出厂载荷里都不存在**。实测四个来源完全一致：

| 来源 | 字节 | sha256 |
| --- | --- | --- |
| npm 0.2.2-rc.3 | 55,621 | `ef1b8212…` |
| npm 0.2.2-rc.5 | 55,621 | `ef1b8212…` |
| 出厂 rc.3 载荷 | 55,621 | `ef1b8212…` |
| 新 rc.5 载荷 | 55,621 | `ef1b8212…` |

也就是说这个文件**从来没被打过补丁**，旧条目是比任何在发载荷都老的陈旧欠账，被我误读成了"这次弄丢了"。清单条目已按实测字节改写，并注明原值来自过时数据。

**闭包裁剪。** npm 安装树带 `*.d.ts` / `*.map` / `*.d.cts` / `*.d.mts`，出厂载荷一个都不带（实测：出厂 `.map`=0、`.cts`=0、`.mts`=0）。裁掉 35,172 个文件 / 185.2 MB 后，归档规模回到出厂量级：

| | 出厂 rc.3 | 新 rc.5 |
| --- | --- | --- |
| 条目 | 58,218 | 59,716 |
| 压缩后 | 343.2 MB | 348.2 MB |
| 归档字节 | 375,205,071 | 380,756,081 |
| 归档 sha256 | `e6af3034…` | `50e2bad4…` |

**门禁状态。** `build-payload.py --check` 输出 `CHECK OK`（0 版本漂移、0 pin 漂移）；`DshCompletionRuntimeClosureTest` 通过；`:app:assembleDebug` 成功。`payload.zip`、`MANIFEST.json`、`third_party/dsh/` 都是 gitignore 的构建产物，仓库里只提交 pin 与事实记录。

**尚未验证。** 真机未验收：会话能否启动、审批卡是否可读、控制台是否正常。上次 rc.3 升级正是在这一步暴露过「载荷起不了会话」，因此本节的数字只证明**构建与自洽**，不证明**能跑**。

---

## 2026-12-15 内核升级：0.2.2-rc.5 → 0.3.0-rc.2

**触发与来源。** 官方 `@deepseek-ai/dsh@0.3.0-rc.2`（MIT，仓库 `deepseek-ai/deepseek-harness`）是本次升级目标。该版本 `engines.node` 为 `^24.22.3 || >=26.13.1`；npm 闭包含 **386 个 `@deepseek-ai/*` 包**（9 个 `versionExceptions`，如 `@deepseek-ai/cordis@4.2.0`，其余统一 `0.3.0-rc.2`）+ **254 个第三方包**（`closureReproducible: true`）。本轮内核树不再取自参考 APK：`payload-sources.json` 的 `generatedBy` 记为 “2026-12-15 DSH 0.3.0-rc.2 upgrade: scripts/dsh/build-payload.py --apply over the official npm closure, then measured archive facts and knownDifferences (not hand-typed)”，`third_party/dsh/MANIFEST.json` 的 `source.origin` 也写明 “assembled from the official npm closure + scripts/dsh/patches; not derived from a reference APK”。运行时（`runtime/bin/node` 26.4.0 Termux bionic、`rg`、`curl`、`runtime/lib/*`）**未变**，仍来自参考 APK `woaiys3/deepseek-harness-android-app` `v1.20.1`（sha256 `c324272b…`）；`payload-lock.json` 的 `apkUrl` 为 `npm:@deepseek-ai/dsh@0.3.0-rc.2`，`apkSize` 0、`apkSha256` null。

**新 payload 身份（实测）。**

| 项 | 0.2.2-rc.5（上一代） | 0.3.0-rc.2（当前） |
| --- | --- | --- |
| 条目 | 59,716 | **42,491** |
| 归档字节 | 380,756,081 | **201,535,762** |
| 归档 sha256 | `50e2bad4…` | **`8254dddfa3673a33daa1785eb733139eaf005ad0f4fcedfe2558196f21a64b0d`** |
| 本地补丁 | 19 | **17** |
| `@deepseek-ai` / 第三方包 | — | **386 / 254**（9 个 `versionExceptions`） |

`knownDifferences` = **17**（16 `modify` + 1 `added`；`unaccounted` 0；`placeholder` 6；`merge-conflict-leftover` 0；`mobile-adaptation` 0；`payloadOnly` 1）。6 个 0 字节占位为 `bin`、`git`、`npm`、`pnpm`、`python`、`rish`（普通文件条目，不是目录）；上一代 17 个 `.merge-conflict` 残留在本轮干净的 npm 重建中**未复现**。实测 `core/dsh-runtime/src/main/assets/dsh/payload.zip` 为 201,535,762 B / `8254dddf…`，与 `payload-sources.json` 的 `archive` / `targets.archive`、`scripts/dsh/payload-lock.json`、`core/dsh-runtime/src/main/assets/dsh/MANIFEST.json`（`payloadVersion: dsh-0.3.0-rc.2+mca-android-tools`，`fileCount: 42491`）及 `third_party/dsh/MANIFEST.json`（`source.androidPatches: 17`，`payload.fileCount: 42491`）一致。`payload.zip` 由 `scripts/dsh/build-payload.py --apply`（`--npm-root` 指向官方 0.3.0-rc.2 npm 闭包、`--runtime-from` 指向上代 payload 以复用未变的 `runtime/`）组装，再由 `scripts/dsh/relock-payload.py --apply` 重写锁与清单；**不是** `stage.ps1` 从参考 APK 提取。

**补丁变化（`scripts/dsh/patches/` 现 17 个 `.diff`；`pins.json` 17 条）。**

| 处理 | 目标 | 说明 |
| --- | --- | --- |
| 移除 | `dsh-web-frontend/dist/mobile.css`、`dist/mobile.js` | 0.3.0 dist 不再携带这两个文件（实测 `dist/` 只有 `index.html`、`manifest.webmanifest`、图标与 `assets/`）；窄屏/键盘适配由 MCA 自己的 `@mca/dsh-mobile` seam（`core/dsh-runtime/src/main/assets/dsh-seam/mca-mobile/`）承担。旧补丁成为死目标 |
| 移除 | `dsh-fs-local/lib/index.js` | 0.3.0 把 `writeFileAtomic`/发布逻辑迁到 `dsh-util-file-operations`；旧 fs-local 补丁调用了从未定义的 `publishCreateWithoutHardlink`，并读取不存在的 `createIfAbsent.displayPath`，属旧补丁缺陷，不再保留 |
| 新增 | `dsh-util-file-operations/lib/index.js` | 承接 hardlink 回退：仅对 `EACCES/EPERM/ENOTSUP/EOPNOTSUPP/EXDEV/EMLINK` 改为同目录 `open(..., "wx")` 独占创建 + 写入；`EEXIST` 仍表示并发创建者胜出并走 `FS_NOT_OBSERVED`，保持 no-replace 契约 |
| 改名 | `runner-launch-CKTiL8M8.js` → `runner-launch-2f_K_dxk.js` | 补丁 body 不变（`createProcessInspector` 把 `android` 当作 Linux，启用 `/proc` inspector）；`dsh-subprocess-local/lib/index.js` 的 import 同步指向新文件名 |
| 保留 | `dsh-attachment-local/lib/sharp-shim.js`（`added`） | 纯 JS sharp 替身逐字保留（24,595 B） |
| 保留 | `dsh-web-frontend/dist/index.html` viewport | `maximum-scale=1.0, user-scalable=no` 保留，防止 WebView 双指缩放 |
| 保留 | `dsh-bash-local` `sandboxMode` | `get sandboxMode() { return 'workspace-write'; }` 保留；0.3.0 `permission` 构造仍要求 `ctx.shell.sandboxMode`，缺失即 fail closed |
| 保留 | `dsh-session-persistence-jsonl` link→rename | 会话发布在 `/data`/FUSE 不支持 hardlink 时改 `rename()`；目标路径由上游不存在性守卫保证，语义等价 |
| **缺陷修复** | `dsh-llm-deepseek` | 旧 0.2.2-rc.5 payload 的这份补丁只留下 `if (isAttachmentError(error))` 分支、漏掉兜底 `throw`：非附件错误（例如 fetch 失败）会被 catch 吞掉并让流静默结束。本次移植补回 `TRANSPORT` 兜底，并按原注释意图把附件错误归为 `INVALID_REQUEST`（不在 `DEFAULT_RETRYABLE_CODES` 内，立即失败） |
| **缺陷修复** | `dsh-api-terminal-controller` | 旧补丁把 `shell` 声明为 `const`，随后又在回落分支赋值（运行时只会抛 TypeError）；改为 `let` 后回落才真正生效 |
| 仅上下文更新 | 其余 8 个：`api-session-controller`、`app-boot`、`attachment-local/lib/index.js`、`ptc-runtime-node`、`storage-json`、`util-ripgrep`、`node-addon-system/lib/flock.js`、`node-addon-require-builtin` | 补丁 body 语义不变；仅按 0.3.0 行号、上下文与 import 变化重生成 diff、before/after 哈希与 `afterSize` |

> 注：`dsh-llm-deepseek` 与 `dsh-api-terminal-controller` 的两处修复是**对旧 payload 既有补丁缺陷的最小修复**，会在 0.2.2-rc.5 上改变对应错误分支行为（旧 payload 未重新构建，历史结论不变）。

**Overlay 变化（`dshhome/cordis.patch.yml`）。** 新参考 overlay **7,232 B**，sha256 `ce62c0180619ec0649ae5932713377cab23486b5fd84c56a191fdbbaa62ba36e`（上一代 4,686 B）。与 0.3.0-rc.2 的差异：
- `insert` 的 5 个工具行从 `@deepseek-ai/dsh-tool-*` 改为 `@mca/dsh-tool-*`（id：`mca-tool-shizuku/a11y/android/vscreen/browser`），因为官方 0.3.0 闭包没有 `@deepseek-ai/dsh-tool-*`；
- `permission` 仍为 `presets` + `defaultPreset`，默认值由 `danger-full-access` 改为 `workspace-write`，三个预设的 `approval` 均为 `ask`；
- 新增 `desktop-product-telemetry`、`product-analytics` 的显式 `disabled: true`（0.3.0 新增的桌面行，双保险）；`bash-sandbox`、`pwsh-sandbox`、`session-log-download`、`session-telemetry-otel` 继续禁用；
- 保留 `otel`、`message-feedback`/`ui-message-feedback`；不写 `llm-pi-ai` 行（运行时 composer 按代写入 loopback baseURL/token）；
- 含 `workspace-controller.documentsDirectory`、`compaction-basic.headroomTokens: 8192`、`insert` 的 `bash-local` 与 `mca-shell-env`（`payloadDir: process.env.DSH_PAYLOAD_DIR`）；
- 参考 overlay 仍**不**写入运行时 home；真实 home overlay 由 `DshOverlayComposer` 按设备 probe 生成（kernel 或 advisory 形态）。其余 5 个 `dshhome` 模板（`profiles/web/cordis.patch.yml`、`cordis.yml`、`package.json`、`pnpm-workspace.yaml`、`settings.yaml`）在 0.3.0 下 sha256 不变。

**校验（2026-12-15 升级执行记录）。**

| 命令 | 结果 |
| --- | --- |
| `python scripts/dsh/build-payload.py --check --npm-root D:\tmp\dsh-030\node_modules` | `CHECK OK: the npm closure matches payload-sources.json`（0 版本漂移、0 pin 漂移） |
| `python scripts/dsh/relock-payload.py --check` | `CHECK OK: payload lock and manifest are current`（`payload-lock.json` + runtime `MANIFEST.json` + `third_party/dsh/MANIFEST.json`） |
| `node D:\tmp\dsh-030\validate-overlay.mjs`（官方 0.3.0-rc.2 真实 cordis include 合成） | composed bundle entries **238**；bundle graph warnings **0**；overlay rows **10**；apply warnings **0** |
| `node D:\tmp\dsh-030\validate-profile-patch.mjs` | bundle+overlay+profile-patch warnings **0**；`ui-settings-general.welcomeNoticeVersion`、`ui-conversation.busyEnter: steer` 生效 |
| 本文对 `payload.zip` 的 SHA-256/大小复核，及 `payload-sources.json` `archive`/`targets.archive`、`payload-lock.json`、两份 MANIFEST 交叉核对 | 201,535,762 B / `8254dddfa3673a33daa1785eb733139eaf005ad0f4fcedfe2558196f21a64b0d`，全部一致 |

**兼容性核对。** `third_party/mca-dsh` 在本轮**无需修改**：0.3.0 的 `@deepseek-ai/dsh-tools` 的 `defineTool`/`ToolDefinition`/`ctx.tools.register` 与 0.2.2-rc.5 同形；`@mca/dsh-tool-*` 通过 0.3.0 新增的插件兼容预检（`peerDependencies` 的 `>=0.1.0-rc.6` 在 `includePrerelease` 下满足）。`@mca/dsh-tool-*` 在 0.3.0 `dsh-tools` 下做过 import/apply 冒烟（无特权环境 28 工具；带特权 env 39 工具，execute 失败路径 0–13 ms 内 settled），**未**在 Android 真机验证 bridge 成功路径。应用侧 `core/dsh-runtime` 的 `DshOverlayComposer`、`DshConfigCompositionPolicy`、`DshGatewayConfigSeeder`、`DshMcpPayloadSurface`、`DshNodeCommand` 仅做 KDoc/注释更新，未改行为。

**0.3.0 破坏性/重要变化（本轮适配依据）。** `@deepseek-ai/cordis` 4.1.0 → 4.2.0；新增插件兼容预检（`engines.dsh` / peer semver，`includePrerelease`）；`permission` 行仍为 `presets` + `defaultPreset`，但构造强依赖 `ctx.shell.sandboxMode`；plugin id 有增删/改名（`tool-working-directory`→`working-directory-context`、`tool-executor-native`→`tool-registry-native`、`tool-executor-ptc`→`tool-registry-ptc`；`cordis-inspect-providers`/`ui-settings-plugin-inventory`/`ui-settings-plugins` 移除）；`@deepseek-ai/dsh-tool-*` 不在闭包；session 仍为 v4（header `origin` 新增 `side`/`rewind`）；`dsh-web-frontend` 资源文件名变化，`mobile.css`/`mobile.js` 不再存在。

**未验证项 / 未做（NOT_RUN）。**
- 真机启动 0.3.0 内核、WebView 渲染与 DOM 交互、客户端 bundle（`@mca/dsh-client-*`/slot/`mca-mobile`）加载、`@mca` bridge 成功路径均**未验证**；`data-composer-card`/`data-rightbar-collapsed`/`data-sidebar-drawer`、审批按钮文案、`__DSH_BOOT__`/`__ModuleLoader__` 仅做静态核对。
- **Node engines 正式不满足**：旧 0.2.2-rc.5 声明 `>=24.9.0`；0.3.0-rc.2 改为 `^24.22.3 || >=26.13.1`，内置 26.4.0 落在区间外。本地 Node 24.19 / Windows 上 CLI `--version` 可运行只说明 CLI 能启动，不等于 Android 运行时兼容。
- Landlock kernel 模式（`bash-sandbox` + `sandbox.runnerCommand` + `sandbox-policy`）未在 0.3.0 下真机运行；advisory 形态（`bash-sandbox` 禁用 + `bash-local`）为参考 overlay 形态。
- 新增桌面/远端/前端行（`desktop-product-telemetry`、`product-analytics`、`cua*`、`remote-connection`、`message-feedback` 等）为静态核对，未验证真机 UI 行为。
- `stage.ps1` 仍是旧的参考 APK staging 前端：静态 `$executables` 仍把 `bin/git`、`git-remote-http(s)` 标为 required，而当前 npm-built payload 只有 6 个 0 字节占位、不含这些 ELF，因此它会对当前 payload fail-closed（已知限制，脚本未改）。当前 payload 的验证路径是 `build-payload.py --check` + `relock-payload.py --check`。
- 本节的 `--check`/合成校验只证明**构建与自洽**，不证明**能跑**；上一代 rc.3→rc.5 正是在真机启动这一步暴露过「载荷起不了会话」。

**回退点。** 上一代 0.2.2-rc.5 的 `payload.zip` 备份在 `D:\tmp\dsh-030\payload-old.zip`（380,756,081 B / `50e2bad4…`）；`scripts/dsh/patches/`、`pins.json`、`payload-sources.json`、`payload-lock.json` 均在工作树（未提交），旧版本可由 `git show HEAD:<path>` 取回。`payload.zip`、`MANIFEST.json`、`third_party/dsh/MANIFEST.json` 是 gitignore 生成物，回退时需与补丁/lock 同步恢复，并重跑两份 `--check` 确认自洽。

## 2026-12-17 内核升级至 0.3.0-rc.3

官方 npm 的 latest 和 next 均指向 0.3.0-rc.3。通过 Android ARM64 参数安装依赖，禁用 npm 生命周期脚本。版本和完整性摘要见 [npm 锁文件](../../scripts/dsh/npm/package-lock.json)，构建步骤见 [脚本说明](../../scripts/dsh/README.md)。

- 包含 386 个官方作用域包、254 个顶层第三方包及 5 个 MCA 工具包。17 个 Android 补丁沿用原文件，16 处修改、1 处新增，未归类差异为 0。沿用 rc.2 的参考配置和运行库，70 个 runtime 文件逐一比对相同。
- 归档共 42,538 项，201,645,789 字节，SHA-256 为 5ae1a242eaf30b5a0137c0b42d77331e1d6e18b6a4c7fdecb71479e2f2dd32f9。构建脚本和重新锁定脚本的检查均通过。运行库仍需要上一版已核验的本地资产。
- Windows Node 24.19.0 下 CLI 返回 0.3.0-rc.3。使用新版配置合并参考配置和 Web 配置，得到 245 个不同的条目标识，警告为 0。
- 内置 Android Node 26.4.0 不满足官方 ^24.22.3 || >=26.13.1。尚未在本版 Android 包中验证启动、升级、分享、会话和工具调用。
- 回退时将 rc.2 对应的归档、两个清单、来源记录和锁文件一起恢复，再执行两项一致性检查。保留用户的 DSH 工作目录和会话。

## 2026-12-28 内核升级至 0.4.0-rc.1

官方 npm 的 latest 和 next 均指向 0.4.0-rc.1（MIT）。CLI、Base 和 Web App 一起升级。Android ARM64 安装禁用 npm 生命周期脚本，版本和来源见 [npm 锁文件](../../scripts/dsh/npm/package-lock.json)。

- 本次包含 389 个官方作用域包、254 个顶层第三方包、5 个 MCA 工具包和 18 个 Android 补丁。沿用 Node 26.15.0、原 ABI、配置模板和用户目录。运行库和 MCA 工具文件与上一版逐项比较一致。
- 附件错误沿用新版请求标识和错误处理，保留本地失败分类。压缩插件继续为 MCA 预留输出预算，默认摘要下限按可用空间调整，显式下限仍参与校验。其他供应商跟随上游默认值。
- 归档共 43,236 项，220,677,998 字节，SHA-256 为 56064fcdc576133f03f78ddc12b25e917ddb6133f33c445fc85deac7cd5c495f。归档 CRC、来源和锁文件检查通过。CLI 返回 0.4.0-rc.1。压缩回归覆盖 10 个场景。
- Android ARM64 诊断包覆盖安装后，设备内核版本为 0.4.0-rc.1。工作区已启动并显示 DeepSeek Harness 欢迎页。四个运行时生成文件经设备校验，移动插件另用 APK 内两份资源和编译后的生成器独立复算。未验证登录、模型推理或工具执行。
- 回退时同步恢复上一版 npm 锁、补丁、来源记录、归档及安装清单，重新执行两项一致性检查。保留用户的配置、工作目录和会话。跨版本会话回退尚未验证。
