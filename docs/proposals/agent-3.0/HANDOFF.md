# 直接复制给执行 Agent 的任务书

> 在 MCA 仓库执行 docs/proposals/agent-3.0/README.md 第二版设计。只实施 3.0 的 work.csv，07-platform.md 为约束，08-roadmap.md 中 3.1～4.0 是未来设计。先完整阅读仓库要求与 docs/architecture/MCA_PROJECT_HARD_LOCK.md。按 work.csv 逐包执行，不把本文件当作开发完成证明。起点为当前未提交工作区，保护所有已有修改。允许按这里的写集安排并行研发，只有整合负责人改公共契约和装配，统一串行构建。未经另行要求不改变版本号、不提交推送、不发布、不安装外部参考 App、不使用付费 API，也不改变设备授权。
>
> 当前工作区已出现 3.0 首批修改。先复核已有接线，用 T05/T06/T10 及 adversarial.csv 的 X01～X08 复测，已通过的旧题保留为回归；不要人为改坏代码制造红灯。先实现 R01～R03，让“完成”有证据。再修选择、纠错、插话、审批和工作区编程，最后统一跑真实任务。Rattle 只用于离线受控验证，不能阻塞 Android 主线。不得把 Operit2 源码搬入项目。以原目标、真机证据和代码为准，不能通过新增题目捷径、替换场景、跳过构建或调整分母交差。执行所有已授权工作，确有外部阻塞时继续独立部分。最终给出可追溯的完成与失败清单。

## 第一次接手

从仓库根目录读取 [总纲](README.md) 及 01～08 技术文档。下列命令用于定位，不替代源码检查。

```powershell
git branch --show-current
git rev-parse HEAD
git status --short -uall
git submodule status --recursive
git submodule foreach --recursive 'git status --short'
rg --files app core feature | Select-String 'AgentL2Gui|AgentRunOwner|AgentLoopApprovalResume|AgentScreenTargetResolver|DshA11yTreeReader|WorkspaceEditTextTool|AgentV26'
python docs/proposals/agent-3.0/check_evidence.py
```

建独立本地证据目录。保存 HEAD、tracked diff 摘要、未跟踪源码清单和内容哈希、各子模块内部差异、工具链与依赖指纹。不归档隐私、凭据或模型原文。复核 2.6 证据目录 .verify/agent-v2.6/20261226-40349164-r1，优先看 evidence/v26r8_live/batch_novel_r10.json、batch_gui.json、batch_soak.json 和 13、17、18 号 CSV。历史目录不存在就用合成夹具复现并注明。

## 先决定每包从哪里继续

本次看到已有 .verify/agent-v3/20261227-40349164-r1/ 和未提交的新源码。若有其他人正在写同一文件，先协调写集，另开证据目录。不要复用旧目录中的空表或仅凭文件名判断进度。

| 工作包 | 起点 | 下一步 |
|---|---|---|
| R01～R03 | AgentGoalEvidence、AgentGoalCompletionJudge、AgentGoalEvidenceVerifier、AgentV3GoalEvidenceTest | 复核冲突值、空目标与最终提交。先 X01～X08 |
| R04～R05 | AgentV3ControlAndDispatchTest、AgentLoopApprovalResume、AgentOwnerInterjectionSupport | 复核编辑撤回 UI、审批后目标变化与在途作用 |
| G01～G02 | A11yModel、A11yWire、A11yG01FieldsTest、AgentScreenTargetResolver | 复用真实资源 ID，查跨层丢失，补原生状态分流 |
| C01～C03 | WorkspaceCodingV3Test 和三项辅助实现 | 通过真实工具入口验证读、差异、提交、恢复，不重复编写 helper |
| V01 | tools/rattle_research | 区分草稿、参考枚举、编译和证明四级状态 |

对每包分别填写未查、部分实现、已接生产、已验证和剩余工作，不改原始验收编号。首先做一条可审查的纵向交付：同一蓝牙问题从 MainActivity 到真实回执，正确状态、只有标题、过期引用三种输入，核对 run 事件、UI 和证据。若设备不可用，继续主机分支，真机项保留原状态。

## 分工与合并顺序

| 方向 | 独占改动范围 | 首次交付 |
|---|---|---|
| 整合负责人 | 公共契约、AgentRunOwner、AgentRuntimeAssembly、跨层接线和数据兼容 | 目标字段、终态和回退合同 |
| 执行 | gui 下执行引擎、提取与验证，DirectExecutionGuiPlan、配套单测 | 先复测三个误报，保留失败与修复证据 |
| 感知 | DSH 采集、节点映射、区域和候选解析 | 旧新快照往返、双栏与角色测试 |
| 控制 | 运行控制、插话、审批和命令处理 | 取消、恢复、竞争、最终输出 |
| 编程与工具 | 工作区、浏览器、文件工具、受控执行及技能 | 双文件实改、检查和撤销 |
| 验证与性能 | 独立 Rattle 规格、Rust 算子、采样与测量 | 先报告环境和真实调用图 |
| 独立验收 | 验收数据、自动化、设备证据，禁止改业务代码 | 先冻结 H01～H12 再开测 |

共享文件由负责人代为合并，资源不足允许一人分时执行。第一批 S00 后并发 R01、G01、C01 和盲题准备。第二批 R02 后并发 R03、R04、R05、G02、V01。第三批按依赖执行 G03～G05、C02～C04、V02。最终 Q01、Q02。UI 新布局需要另行授权，先做可独立测试的逻辑。

## 每包完成定义

1. 阅读工作包涉及的生产入口、失败/取消、目标测试和构建脚本。复用或编写一个能复现原问题的反例和一个旧功能不变的正例。新增功能先验证原路径缺失。
2. 只修改所属文件。写明调用者、状态写入者、资源关闭及恢复位置。每个新组件必须有真实生产调用。避免扩大 AgentL2GuiEngine、DshA11yController 等大文件，分离纯决策，保留一个 owner。
3. 跑相关测试，记录匹配测试名、执行数量、失败和跳过数。不能用构建成功替代测试。每包在证据目录写 id、改动、观察、复现、结果、遗留风险和回退。
4. 若下一步依赖未完成，推进独立工作。真实权限拒绝或没有设备时保留 BLOCKED。确认运行指纹后才合并测量。
5. 对话压缩或切换执行者时，从最后一个有证据的包继续。保留失败样本，禁止改写旧证据。

## 建议验证入口

```powershell
python tools/architecture/check_architecture_rules.py
.\scripts\verify-code.ps1 -Tests '*AgentV26AllFixesTest' -Rerun
.\scripts\verify-code.ps1 -AgentTests -Rerun
.\scripts\verify-code.ps1 -DshTests -Rerun
.\scripts\verify-code.ps1 -FeatureTests
git diff --check
Push-Location native/agent-kernel
try {
    cargo fmt --all -- --check
    cargo clippy --workspace --all-targets --locked -- -D warnings
    cargo test --workspace --locked
    cargo test --workspace --release --locked
} finally { Pop-Location }
```

按影响另跑新增测试、发布变体、AgentV26MultiTaskStopTest、AgentV26RuntimeFixesTest、AgentV26DispatchSafetyTest、AgentL2GuiAutonomousReplanTest、WorkspaceEditTextToolTest、AgentBrowserToolTest 和真实 Android 插桩。逐条复核退出码。先读 scripts/build.ps1 参数和当前打包合同，使用仓库构建锁串行生成候选。JDK 21 为项目主工具链，LiteRT 测试按当前构建脚本核对所需的单独 JVM。未运行的真实后端和 R8 单列。

## 交付目录最少包含

```text
.verify/agent-v3/<date>-<baseline>-<round>/
  baseline.md / packages.csv / production-paths.md
  regressions.csv / cases.csv / blind-manifest.sha256
  local/<cohort>/results.jsonl + runs/
  cloud/<cohort>/results.jsonl + runs/     仅已授权对照
  tests/ / device/ / coding/ / rust/ / rattle/
  benchmark.md / issues.md / rollback.md / FINAL.md
```

FINAL 首页只放最新候选数据。先列目标是否达成与失败，不合并不同后端。回答“蓝牙终态能否证明”“人工接管后是否还会动作”“两个文件能否恢复”“离线独立任务完成多少”“哪些 Rust 算子实际开启”“Rattle 到底证明了哪条规格”“还有哪些 Operit2 能力没有对照证据”。
