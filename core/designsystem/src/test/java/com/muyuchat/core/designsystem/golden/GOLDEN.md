# 视觉金样（screenshot golden）测试

本目录用 **Roborazzi + Robolectric** 在纯 JVM 上渲染 Compose 界面并生成 PNG 基线。
不模拟器、不连真机、不需要 `connectedAndroidTest`。

金样覆盖两个「无状态、无 Activity、无 store 依赖」的设计系统表面：

| 文件 | 覆盖内容 |
| --- | --- |
| `OnboardingGoldenTest.kt` | 引导四页 × 亮暗（8 张），加模型页「下载未接线」态 × 亮暗（2 张），共 10 张 |
| `AppearanceGoldenTest.kt` | 外观分区，选中「跟随系统」与选中「深色」× 亮暗，共 4 张 |

合计 **14 张**基线，文件位于 `core/designsystem/src/test/screenshots/`。

### 1.1 14 张清单

| # | 文件 | 含义 |
| --- | --- | --- |
| 1 | `onboarding-welcome-light.png` | 欢迎页，浅色 |
| 2 | `onboarding-welcome-dark.png` | 欢迎页，深色 |
| 3 | `onboarding-path-light.png` | 运行方式页，选中推荐项，浅色 |
| 4 | `onboarding-path-dark.png` | 运行方式页，选中推荐项，深色 |
| 5 | `onboarding-model-light.png` | 模型页，`downloadAvailable = true`（默认/有下载端口），浅色 |
| 6 | `onboarding-model-dark.png` | 同上，深色 |
| 7 | `onboarding-model-unavailable-light.png` | 模型页，**`downloadAvailable = false`（当前真实接线态）**，浅色 |
| 8 | `onboarding-model-unavailable-dark.png` | 同上，深色 |
| 9 | `onboarding-done-light.png` | 完成页，浅色 |
| 10 | `onboarding-done-dark.png` | 完成页，深色 |
| 11 | `appearance-section-system-light.png` | 外观分区，选中「跟随系统」，浅色 |
| 12 | `appearance-section-system-dark.png` | 外观分区，选中「跟随系统」，深色 |
| 13 | `appearance-section-dark-light.png` | 外观分区，选中「深色」，浅色 |
| 14 | `appearance-section-dark-dark.png` | 外观分区，选中「深色」，深色 |

### 1.2 为什么模型页有两套（重要）

`McaOnboardingModelPage(downloadAvailable)` 的两种取值是**两个不同的页面**，不是同一页的文案微调：

| | `true`（默认） | `false`（**本项目当前实际接线值**） |
| --- | --- | --- |
| 主按钮 | 下载推荐模型 | **稍后下载模型** |
| 第二动作 | 跳过，稍后再说 | **无（单按钮）** |
| 正文 | 跳过也能用：… | 先进入应用；稍后到「模型管理」里挑选并下载，聊天页会一直提示你。 |
| 附加行 | 推荐模型针对当前设备挑选，下载完成后会自动加载。 | **无** |
| 主按钮可用性 | `!downloading` | 恒可用 |

`downloadAvailable = false` 是**首启流程现在真正显示的那一态**，所以它是这组金样里最需要肉眼确认的一张：
单按钮、新正文、少一行。等真实下载端口接好后，这一态在生产里不再可达，
**届时必须重录这 2 张**（并删掉/改写对应测试），不要让它悄悄变成一张没人会看到的图。


---

## 1. 怎么跑

金样**不能**用 `testDebugUnitTest` 验证。Roborazzi 只有在下面这些任务里才会真正抓图；
普通单测任务里 `captureRoboImage` 是**空操作**，所以 `testDebugUnitTest` 变绿**不代表**金样一致。

```powershell
# 首次必须有基线：录制
.\gradlew.bat :core:designsystem:recordRoborazziDebug

# 之后校验像素：不一致会失败并给出差异图
.\gradlew.bat :core:designsystem:verifyRoborazziDebug

# 生成人工可看的差异图（不改基线）
.\gradlew.bat :core:designsystem:compareRoborazziDebug

# 清空全部基线（危险：需要重新录制并重新评审）
.\gradlew.bat :core:designsystem:clearRoborazziDebug

# 只跑一个测试类
.\gradlew.bat :core:designsystem:recordRoborazziDebug --tests '*OnboardingGoldenTest'
.\gradlew.bat :core:designsystem:verifyRoborazziDebug --tests '*AppearanceGoldenTest'
```

只作用于 `:core:designsystem`。其它模块没有这些任务，构建图和耗时不变。

### 失败产物

校验失败时，`_actual`（实际截图）与 `_compare`（并排/差异图）会写到
`core/designsystem/build/outputs/roborazzi/`。**不要**把这些目录里的图当成基线提交。

---

## 2. 改了 UI 之后的正确流程

1. 先跑 `verifyRoborazziDebug`，确认它因为**你预期的那些**页面而失败。
2. 跑 `recordRoborazziDebug` 重新生成基线。
3. **逐张打开 `src/test/screenshots/` 下的 PNG 用眼睛看**，对照本次改动确认：
   布局没有意外位移、文字没有被截断或换行错位、选中态仍然有非颜色信号、亮暗两套都成立。
4. 只有在第 3 步确认之后，才把「UI 改动 + 新 PNG」放在**同一个提交**里。

第 3 步是纪律，不是建议：

- **禁止**为了让 `verify` 通过而手工修改 PNG，也禁止把 `_actual` 直接拷贝覆盖基线。
- **禁止**「先 record 一把让它绿」而不看图的盲刷；这正是金样最容易失效的方式。
- 任何基线变化都必须在 PR/交付说明里解释清楚：改了哪个像素区域、为什么。
- `verify` 失败时先判断是**回归**还是**预期变化**。判断不了就停下来问，不要刷基线。

---

## 3. 环境固定与「为什么」

`GoldenHarness.kt` 每次抓图前都会固定下面三项，它们是截图不稳的三个主因：

| 固定项 | 值 | 不固定会怎样 |
| --- | --- | --- |
| 字体缩放 `fontScale` | `1.0` | 每个文字行盒高度都变，正文重排，下方所有元素跟着位移；同一台机器上被人放大过字体就会假失败 |
| 屏幕密度 `dpi` | `420`（411dp × 891dp 竖屏） | 1dp 折合的像素数变，图**尺寸**都不同，等于换了基线 |
| 动画进度 | `ANIMATOR_DURATION_SCALE` / `TRANSITION_ANIMATION_SCALE` / `WINDOW_ANIMATION_SCALE` 全置 `0` | 抓到的是动画中途的某一帧：快机器 30%、慢机器 80%，两张都「正确」，diff 永远抖 |

补充说明：

- 动画**不是**通过 `LocalMotionDurationScale` 固定的——Compose 1.11 已移除该
  CompositionLocal，改由 `MotionDurationScaleImpl` 读取系统动画缩放。所以这里直接改
  `Settings.Global`，这是该版本唯一有效的开关。
- 抓图前 Roborazzi 会 `ShadowLooper.shadowMainLooper().idle()`，所以组合、测量、布局一定
  已经完成，不会产出空白图。
- 金样只钉 **Compose 表面**。状态栏/导航栏的颜色不在位图里，由
  `McaThemeSystemBarContractTest` 单独钉住。
- 金样通过 `MaterialTheme(colorScheme = mcaColorScheme(dark))` 渲染，与 `McaTheme` 注入的是
  同一个 `mcaColorScheme`，所以像素与生产一致。**如果将来 `McaTheme` 增加了 typography 或
  shape 覆盖，必须同步 `GoldenHarness`**，否则金样会漏掉那部分变化。

---

## 4. 当前局限（如实记录）

- 只覆盖一个设备档位（411dp × 891dp / 420dpi / fontScale 1.0）、亮暗两套配色。
  未覆盖：大字体、横屏、RTL、多语言、尺寸极端的窄屏。
- 只覆盖两个设计系统表面，不覆盖 `:app` / `:feature:*` 的整页组合。
- 未覆盖交互态（按下、涟漪、键盘、焦点）；这些需要测试里驱动状态后才能截图。
- 金样是**像素回归网**，不替代真机视觉验收，也不证明动效正确。

---

## 5. 依赖与首次运行

- 版本集中在 `gradle/libs.versions.toml`：`roborazzi = "1.77.0"`、`robolectric = "4.17"`、
  `testCore = "1.7.0"`；插件 `io.github.takahirom.roborazzi` 只被 `:core:designsystem` 应用。
- 2026-11-08 已在 JDK 21.0.12 + Gradle 8.14.3 + AGP 8.13.2 上完整跑通：`record` / `verify` /
  `testDebugUnitTest` 全部成功，基线入库（当前 14 张）。**首次搭建时踩过两个坑，已修复，记录在下节。**

### 5.1 坑一：Robolectric 的 API 36 运行时镜像要能解析到

Robolectric 不在 POM 里声明它要用的 `android-all` 镜像，而是在**运行测试时**按 `@Config(sdk = [36])`
去解析 `org.robolectric:android-all-instrumented:16-robolectric-13921718-i7`
（约 **203.5 MB**）。解析不到就会在测试初始化阶段报：

```
Failed to fetch maven artifact org.robolectric:android-all-instrumented:16-robolectric-13921718-i7
```

处理：让这个坐标可从 Maven Central / 本地 `~/.m2` 解析。本机已预置到
`%USERPROFILE%\.m2\repository\org\robolectric\android-all-instrumented\16-robolectric-13921718-i7\`
（`.pom` + `.jar`）。**离线机器必须预置这一步**，否则任何金样测试都起不来。

### 5.2 坑二（关键）：JDK 21 下必须 `--add-exports java.base/jdk.internal.access`

`core/designsystem/build.gradle.kts` 里对测试 JVM 加了两个参数。它们**不是可选项，也不能互相替代**：

```kotlin
tasks.withType<Test>().configureEach {
    jvmArgs(
        "--add-exports=java.base/jdk.internal.access=ALL-UNNAMED",
        "--add-opens=java.base/java.io=ALL-UNNAMED"
    )
}
```

真实报错（12 个金样全崩，且发生在测试体执行之前）：

```
java.lang.RuntimeException: Failed to interact with raw FileDescriptor internals; perhaps JRE has changed?
	at org.robolectric.interceptors.AndroidInterceptors$FileDescriptorInterceptor.setInt(AndroidInterceptors.java:88)
	at com.android.internal.os.ApplicationSharedMemory.create(ApplicationSharedMemory.java:94)
	at org.robolectric.android.internal.AndroidTestEnvironment.setUpApplicationState(AndroidTestEnvironment.java:245)
Caused by: java.lang.IllegalAccessException: class ...FileDescriptorInterceptor cannot access
  class jdk.internal.access.SharedSecrets (in module java.base) because module java.base
  does not export jdk.internal.access to unnamed module
```

要点（**这是最容易走弯路的地方**）：

- Robolectric 的 `FileDescriptorInterceptor` 用**反射调用**
  `jdk.internal.access.SharedSecrets.getJavaIOFileDescriptorAccess()` 来实现 Android 隐藏的
  `FileDescriptor.setInt$`。JDK 只把 `jdk.internal.access` 定向导出给少数模块，从无名测试模块
  访问就会被拒 → 需要 **`--add-exports`**。
- 触发点在 **API 36（Android 16）的应用启动阶段**：`ApplicationSharedMemory.create()`。
  所以是**该模块所有 Robolectric 测试**一起崩，不是只有截图的那几个；报错信息也完全不提
  “export”，很容易误判成需要 `--add-opens java.io`。
- **只加 `--add-opens=java.base/java.io` 修不好**（实测无效）：缺的是**另一个包的 export**。
  `--add-opens java.io` 服务的是同一个拦截器的另一条路径——`release$`/字段搬迁用
  `getDeclaredField` + `setAccessible` 读写 `fd`/`closed`/`parent`/`otherParents`/`handle`，
  这才需要 deep reflection。两条都要。
- 参数只加在本模块的 `tasks.withType<Test>` 上，不写进 `org.gradle.jvmargs`，其它模块不受影响。

### 5.3 已知环境噪音：Gradle 构建缓存锁

本机 `org.gradle.caching=true`。若同时有别的 Gradle 实例在跑，可能遇到：

```
Could not load from local cache: Timeout waiting to lock Build cache (...build-cache-1.lock)
```

这**不是测试失败**。加 `--no-build-cache` 即可完全绕开（不读也不写本地构建缓存），
不要为此去杀别人的 java 进程。


---

## 6. 常见故障排查

| 现象 | 原因 / 处理 |
| --- | --- |
| `Failed to interact with raw FileDescriptor internals` | 缺 `--add-exports=java.base/jdk.internal.access=ALL-UNNAMED`。见 §5.2：加 `--add-opens java.io` **无效**。 |
| `Failed to fetch maven artifact ...android-all-instrumented:16-robolectric-...` | Robolectric 运行时镜像不可解析。见 §5.1，预置到 `~/.m2` 或保证能联网。 |
| `Timeout waiting to lock Build cache` | 并发 Gradle 的缓存锁，非测试失败。加 `--no-build-cache`。见 §5.3。 |
| `verify` 报找不到基线 | 基线还没录制。先跑 `recordRoborazziDebug`，再看图，再提交。 |
| `testDebugUnitTest` 绿但金样没更新 | 正常：普通单测里 capture 是空操作（见第 1 节）。必须用 roborazzi 任务。 |
| 只有个别金样失败、其余通过 | 说明门禁工作正常，失败那张就是本次 UI 改动的真实差异。先判断是回归还是预期变化。 |
| `ClassNotFoundException: androidx.compose.ui.test.*` | Roborazzi 的 Compose 规则 API 需要 `androidx.compose.ui:ui-test-junit4`。本目录用「无规则」捕获方式不需要它；若确实报这个错，把它加到 `testImplementation` 即可。 |
| 首次运行长时间无输出 | 正在下载 Robolectric 的 API 36 运行时镜像（203.5 MB）。等它下完，之后走缓存。 |
| 图片尺寸和别人不一样 | 说明设备档位没固定住：确认跑的是本目录的 `golden()`，且没人在测试里改 `RuntimeEnvironment.setQualifiers`。 |
| 差异图里文字全都位移了一点 | 优先怀疑字体缩放或密度被改动，而不是「UI 真的错位」；查 `GoldenDevice` 是否被改过。 |

---

## 7. 这个门禁是真的吗？（空校验自查）

`verify` 的失败可能被误判为“看起来绿”。2026-11-08 做过一次负向验证，结论是**校验真实且能定位**：

1. 备份 12 张基线并记录 SHA-256。
2. 用 Pillow 在 `onboarding-done-light.png` 左上角画一块红色矩形（改内容，不改文件名）。
3. `:core:designsystem:verifyRoborazziDebug` → **失败**，且只失败 1 个：
   `144 tests completed, 1 failed`，失败用例正是「引导完成页在浅色主题下的外观」，其余 11 张仍匹配。
4. 用备份按字节还原，SHA-256 与备份逐张一致（0 mismatch），再跑 `verify` → **通过**。

复现要点：任何“故意改一张基线 → verify 必须红”的检查都能用同样方法做；这也说明
**只有真正关心的那几张图变了**时，报错是精确的，不会是“全量红”。

当前基线的确认事实（同一环境）：

- 14 张，均为 `1078x2338` RGBA（= 411dp × 891dp @ 420dpi），内部 alpha 全 255（不透明）。
- 唯一色数 774–1725，文件 58–102 KB，**不是空白图**。
- 重录一次后，既有 12 张的 SHA-256 **逐张不变**（changed=0）——说明出图是确定性的；
  只有新增的 2 张是新增文件。以后若重录使既有图发生任何字节变化，说明环境或 harness
  引入了非确定性，应先查明再提交。
- 亮色均值 RGBA ≈ (245,247,249)，深色 ≈ (21,24,30) —— 亮暗主题确实生效。


