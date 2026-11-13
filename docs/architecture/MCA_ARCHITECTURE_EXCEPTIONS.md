# 架构例外登记

本文件按 `MCA_PROJECT_HARD_LOCK.md` §15.2 的模板登记有理由的工程例外。每条例外必须写明范围、现有证据、风险与补偿测试、责任角色、生效 revision 与**退出条件**。没有退出条件的「临时先这样」不允许登记（§15.2）。

---

## EX-001 · MainActivity.kt 越过 800 行审查线 —— **已关闭**

**状态**：关闭于本轮。`MainActivity.kt` 现为 **787 行**，低于 800 行上限。

**对应规则 / 债务**
`MCA_PROJECT_HARD_LOCK.md` §8「文件与职责预算」：`MainActivity.kt` 建议约 500 行以内，**800 行**为必须停止扩张并审查的上限。相关债务基线见 §14 D06。

**行数口径**：`len(open(path, encoding='utf-8').read().splitlines())`。不要用 PowerShell 的 `Measure-Object -Line`，它对尾行处理不准（本仓库已因此出现过 871 与 872 的口径分歧）。

| 阶段 | 行数 | 说明 |
|---|---|---|
| v0.4.3 发布基线（`69d8eb65`） | 859 | 已超限 59 行 |
| 首启引导 + 外观切片收尾 | 871 | |
| 首启引导接线 + i18n 切片后 | 913 | 实测复核（此前记录写 871，已修正） |
| 抽出系统选择器与设置 overlay 后 | 775 | |
| 并发任务新增 `AGENT_SETTINGS` overlay 后 | 812 | 别人新增一个 tab 就顶回超限 |
| **抽出 Agent 设置 overlay 后（当前）** | **787** | **低于 800，本例外关闭** |

**退出条件当初写错了，这一点值得记录**

原记录把超限归因于「`McaApp` 的 20+ 参数」，并把退出方式定为「收敛参数对象」。实测复核推翻了这个判断：

- `McaApp` 的形参是 **18 个**，只占 **17 行**（多数参数同行书写）——收敛参数最多省十几行，**解释不了超限的 113 行**
- 真实体积来源是 `McaApp` 的**函数体**（当时约 539 行，占全文件 59%）
- 所以真正的解法是**按职责切分函数体**，不是收敛参数列表

**实际做法：把三类整体职责搬出 `MainActivity`**

| 新文件 | 行数 | 搬走的内容 |
|---|---|---|
| `McaActivityIntents.kt` | 391 | 13 个 `registerForActivityResult` launcher + 8 个 pending 意图字段 + 屏幕捕获同意流程（约 130 行） |
| `McaSettingsTab.kt` | 145 | 设置 Tab 的 overlay（57 行，含 ~40 个回调） |
| `McaAgentSettingsTab.kt` | 65 | Agent 设置 overlay（33 行） |

这些 launcher **必须**注册在 Activity 的 registry 上、且要在 `STARTED` 之前，所以不能进 composable；它们改由 `McaActivityIntents` 通过 `activityResultRegistry` 注册。这是行为等价的重排，不是行为改变。

**由此确立的规则**：**新增 overlay tab 一律放独立文件**。这条规则的必要性有证据——中途另一个并发任务新增 `AGENT_SETTINGS`，直接把文件从 775 顶到 812，说明「靠人自觉控制体积」不可靠。

**风险**

- 这些文件是 `internal` 的壳层附属文件，改动它们等同于改动壳层，评审时不能因为「不是 MainActivity」而放松
- 门控已搬离 `MainActivity`，因此「主界面不会在引导下面被组合」这条保证由 `FirstRunContent` 的结构承担；契约测试必须始终覆盖 `FirstRunHost.kt`，只盯 `MainActivity.kt` 会漏掉真正的门控

**补偿测试**

结构性契约测试随代码迁移到新文件，判据未放宽，且多数变强：

- `AppearanceWiringContractTest`：改为同时读 `MainActivity`（根状态转发）与 `McaSettingsTab`（hub 调用参数），比原来只读一个文件更严——现在能抓「壳层不再转发根状态」这类断裂
- `MainShellMotionContractTest`：overlay 契约改成**按 tab 名合并判断**（shell 里的 + 独立文件里的），不再写死数字。原因是写死 8 会因并发新增 tab 而假红；现在的判据是「每个 flag 都必须有同名 wrapper」，真正要防的「某个 tab 绕过 wrapper」仍会被抓到
- `BatchImportContractTest`：改为同时读 intents 文件（launcher）与 `MainActivity`（wiring 名）
- `DshScreenCaptureConsentWiringContractTest`、`RichBlocksSettingWiringTest`、`SettingsAsyncOperationContractTest`、`PersistentPrefixCacheSettingsContractTest/IntegrationTest`：随之改读 `McaSettingsTab.kt` / `McaActivityIntents.kt`

另有一批 `McaOnboarding*` 契约测试保证引导侧不受影响。

**当前验证**

- `:app` 5613 tests / 3 failures（**全部在 `AgentBrowserToolTest`，来自未跟踪的在建代码**，`tool key` 用 `browser` 而非点分标识符；与本例外无关）
- `:feature:settings` 116 / 0，`:core:designsystem` 151 / 0，`:feature:chat` 624 / 0
- `check_architecture_rules.py` 19/19 PASS
- `verifyRoborazziDebug` PASS

