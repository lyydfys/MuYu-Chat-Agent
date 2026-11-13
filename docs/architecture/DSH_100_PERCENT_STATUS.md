# DSH 100% 补齐 — 当前状态与剩余工作

> 本文件在 2026-11-11 被重建：原文件的中文部分因一次编码事故变成 mojibake（字节不可逆恢复），
> 英文结构尚存，事实经本会话重新核对后写入。凡标「实测」的条目都在当日重新验证过。

## 已完成并有真机/门禁证据

| 组 | 内容 | 证据 |
| --- | --- | --- |
| ① 装机 | 内置 Ubuntu 24.04.5 rootfs + proot + proot-loader，六步安装流水线 | **实测**：`app/src/main/assets/offline/container/rootfs.img` = 28.5 MB；`core/dsh-runtime/src/main/jniLibs/arm64-v8a/{libproot.so,libproot_loader.so}` 都在仓库内。真机 `step 1..6 ok` + `Installed(...)` |
| ② 运行时 | proot 以假 `.so` 方式从 nativeLibraryDir 执行，`PROOT_LOADER` 指向随包的 loader | 真机 `PRETTY_NAME="Ubuntu 24.04.5 ..."` |
| ③ DSH 内核 | 官方 `@deepseek-ai/dsh@0.2.2-rc.1` 载荷 + `libdshnode.so`，NATIVE_LIBRARY 执行策略 | 真机 logcat `node exec strategy=NATIVE_LIBRARY version=v26.4.0`，六个启动阶段全绿至 `FIRST_FRAME_RENDERED` |
| ④ 移动适配 | `@mca/dsh-mobile` 客户端插件经 home 安装 + overlay insert 行注入 index | **实测**：`mobile=active sha=89ebbea308d8`，`indexBytes=73196`（原始 index 仅 1,069）。三项真机验证见 `DSH_MOBILE_PARITY.md` §2.2c-2.2e |
| ⑤ 终端 | 原生终端页：多标签、扩展键行（Ctrl/Alt 粘性）、双指缩放、ANSI 兜底 | 22 个 JVM 测试；`:feature:dsh-workspace` 全绿 |
| ⑥ Web UI | GeckoView 第二内核 + 控制台切换 + 不可用时回落系统 WebView | `DshWebKernelPolicy` 6 个测试 |
| ⑦ 插件 | 控制台安装/删除，由随包 pnpm CLI 在官方 `profiles/web` 内执行 | 13 个测试；插件名/版本校验 + 输出脱敏 |
| ⑨ 安全 | `ApiKeyVault`：Android Keystore AES-256-GCM，`v1:` 自描述格式，旧明文迁移 | 既有测试全绿 |
| ⑩ 控制台 | 单一几何契约（`DshConsoleMetrics`）+ 共享行组件，dark/1.3x 两轮判读 | 14+1 个 JVM 测试；真机截图见 `artifacts/dsh-verify/20261111-0400-console/` |

## ⑧ 可靠性：已完成与未完成

已完成：

- 安装修复页（运行自检 / 修复托管文件）
- 安全启动 profile（进入/退出安全模式）
- 导出诊断
- 应急恢复**决策层**（`DshEmergencyRecovery`，9 个测试）：按失败码给出有序修复计划
- 应急恢复**执行器**（`DshEmergencyRecoveryRunner`，7 个测试）

**2026-11-11 实测修正**：此前本文件写「`DshEmergencyRecoveryRunner` 尚未接入 app 组合根」，
该说法已过时。实际接线链路为：

```
DshHostAssembly.kt:246  val emergencyRecovery: DshEmergencyRecoveryAdapter by lazy { ... }
      -> MainActivity.kt:487  emergencyRecovery = viewModel.dshEmergencyRecovery
      -> DshEmergencyRecoveryAdapter.kt  (DshEmergencyRecoveryPort)
```

`DshEmergencyRecoveryAdapter` 负责把纯决策层与排序执行器接到端口；四个真实效果
（`stopHost` / `resetHome` / `reinstallPayload` / `fallBackToPackagedPayload`）由适配器注入。

未完成：**该链路尚无真机端到端演练**（计划生成 → 用户二次确认 → 执行 → 结果汇总）。
这是 NOT_RUN，不是已完成。

## 设计决定（待用户确认）

- 脚本验签：当前**没有** Ed25519 之类的独立签名。完整性来自 **SHA-256 清单**
  （`archiveSha256` + `criticalFiles` 逐文件哈希），而清单随**已签名的 APK** 分发。
- 若要「脚本增量热更新 + 独立验签」，需要引入密钥体系，这是**新增信任链**，超出当前范围，需产品决策。

## 载荷供应链现状（实测）

| 项 | 实测 |
| --- | --- |
| 载荷来源 | `scripts/dsh/stage.ps1` 从 pinned reference release APK 抽取；`third_party/dsh/MANIFEST.json` 记 `referenceApkSha256=c324272b…` |
| 参考 APK 是否在盘 | 否（`E:\tmp\dsh-runtime\DeepSeekHarness.apk` = False） |
| 可从 npm 逐字节重建 | **否**：`scripts/dsh/build-payload.py` 判定 `reproducible: false`，38 条 knownDifferences（19 android-patch、2 mobile-adaptation、17 merge-conflict-leftover、0 unaccounted） |
| 载荷身份 | 181,284,144 字节，sha256 `879c64a4…`，42,228 条目，`payloadVersion=dsh-0.2.2-rc.1+mca-android-tools` |

因此「完全自主」（方案 C 线）**尚未达成**：载荷仍来自参考 APK，P3 未开始。

## 发布

- 已存在的 arm64-v8a 构建：`MCA-v0.4.2` 与 `MCA-v0.4.3`，各 612.7 MB
- **尚未** `git tag` / `push` / `gh release create` —— 等用户确认（对外不可逆动作）。
- 门禁：`scripts/verify-code.ps1 -DshTests -Rerun` 在无并发写入的窗口内为 `VERIFY OK`
  （最近实测 `tests=2107 / 0 failed / 0 errors / 5 skipped`）。

## 迭代效率（已改进）

```powershell
.\gradlew.bat :app:assembleRelease -PmcaIteration=true   # 跳过 R8/资源压缩/符号/lintVital，保留 release 签名
adb install -r app\build\outputs\apk\release\app-release.apk
adb shell am broadcast --include-stopped-packages -a com.muyuchat.mca.RUN_CONTAINER_INSTALL -p com.muyuchat.mca
adb logcat -s MCA-CONTAINER
```

- 迭代打包：40 分钟 → **3~8 分钟**（增量）
- 容器安装验证：6 步手动点击 → **1 条广播命令**
- 广播入口在正式包内恒关闭（`BuildConfig.MCA_ITERATION == false`）

## 已知小问题（不影响功能）

- 探针 stderr 曾有一行 `proot warning: can't canonicalize …/tmp`，已通过安装前 `mkdirs()` 消除（`b13e6f34`）。
- 平板 `/data` 曾达 99% 导致 `INSTALL_FAILED_INSUFFICIENT_STORAGE`，已清理 5 个遗留测试包（空出 37 GB）。
  后续验证前应检查 `df -h /data`。
- **新增（2026-11-11）**：载荷内有 7 个 `client.js` `require("@deepseek-ai/dsh-client-ui-slots")`，
  而该包在归档中 **0 条目**。当前没有代码路径触发它，所以页面正常启动；任何将来走到
  `renderSlot`/`renderSlotChain` 的功能会在设备上抛 `MODULE_NOT_FOUND`。详见
  `DSH_SLOT_MOUNT_POINTS.md` §4。
