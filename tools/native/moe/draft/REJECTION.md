# DFlash2 概率验收与 R02 试采

如需比较更换草稿后验证轮数的变化，可使用[全起点回放与评分头训练](RENEWAL.md)的 `--renewal-5` 采集格式。

此处工具仅使用合成题和本地模型。生产草稿、主模型与推荐配对保持原样。实验计划见 [03-draft](../../../../docs/proposals/qwen4-mobile-inference/03-draft.md)。

## 数据边界

- 使用本目录 CMake 目标 `mca_draft_teacher`。普通 CLI 缺少一元分数和 gate 的离线输出。主模型路径指向完整双分片 HEXQ2K 的第一片，第二片须同目录。草稿基线是原始 32K Code v2，按 SHA-256 校验。
- 安装 Python 3.11 以上、NumPy 与 SciPy。导出 GGUF 时将仓库内的 `third_party/llama.cpp/gguf-py` 加入 `PYTHONPATH`。在仓库根目录运行例子，使用新的输出目录。所有已有采集和模型文件都应保留。
- 独立验收方保管另一份盲题 CSV。它沿用试采 CSV 的题号、族、拆分、前文和提示列，使用独立题号、每族两题、拆分 `blind`。训练前只交付其 SHA-256。先审查题意和模板近重复，程序另检规范化文本完全重复。看过盲测结果再调参，需要新盲题。
- `prepare` 以每组六个主题轮转排列试采计划。区间 `0 12` 覆盖各族第一道训练题和第一道开发题。第二批可用 `12 24` 补齐同宽子集。所有区间均为左闭右开。选择训练参数前先确定用哪些批次。不同宽度和种子仍须按原题分组。

## 一次小样本对照

以下 PowerShell 示例假定已指定 `$teacher`、`$target`、`$code`、`$work` 和 `$blindSha`。每条命令成功后再继续。大模型两次采集串行运行。

```powershell
$lab = 'tools/native/moe/draft'
$plan = 'docs/proposals/qwen4-mobile-inference/data-plan.csv'
$new = "$work/R02.gguf"
python "$lab/rejection_trace.py" prepare $plan "$work/plan.txt"
python "$lab/rejection_trace.py" collect $teacher $target $code "$work/plan.txt" "$work/train.bin" 5 128 0 12
python "$lab/distill_rejection.py" $code "$work/plan.txt" $new "$work/train.bin"
python "$lab/score_rejection.py" freeze $new $teacher $blindSha "$work/frozen.json" --width 5 --limit 64
```

完成冻结后才取得 `$holdout` 对应的 CSV。两次盲测使用相同的可执行文件、推理种子 42、宽度及输出上限。

```powershell
python "$lab/rejection_trace.py" prepare $holdout "$work/blind.txt" --blind-hash $blindSha
python "$lab/rejection_trace.py" collect $teacher $target $code "$work/blind.txt" "$work/base.bin" 5 64 0 12
python "$lab/rejection_trace.py" collect $teacher $target $new "$work/blind.txt" "$work/r02.bin" 5 64 0 12
python "$lab/score_rejection.py" compare "$work/frozen.json" $new $holdout "$work/blind.txt" "$work/base.bin" "$work/r02.bin" "$work/results.json"
python -m unittest discover -s $lab -v
```

## 实验调度策略标记

`enable_policy.py` 只给新输出 GGUF 添加策略元数据，不改张量。默认 `window-v1` 保留已有窗口策略标记；只有显式指定 `--policy joint-v1` 才会写入 `mca.draft.policy=joint-v1`。该标记用于独立验证调度器候选，不能被解读为模型已经获得速度收益。原始 Code v2 与 R02 文件保持原样。

```powershell
python "$lab/enable_policy.py" $new "$work/R02-joint-v1.gguf" --policy joint-v1
```

此版本字符串必须与应用侧识别值保持一致。只有应用端明确处理 `joint-v1` 后，这个候选模型才会启用对应实验分支。

## 读数

`MCADF2V3` 每行含一个真正到达的提案位置，目标支持最多 20 词，草稿为 16 词。条件概率和前驱都在这一次抽样所见的前缀上验证。未到达位置没有标签。V1 和 V2 的独立抽样轨迹不能直接用于这份训练。每个任务包含第一个 pending 输出，后续每块按可交付的接受长度加补抽或奖励计数，EOG 不交付。剩余额度放不下整块时提前结束。

`distill_rejection.py` 固定草稿张量，拟合 288 个参数并在每轮 Q12 往返后选取检查点。评分为开发集按题平均重叠，扣除首位重叠的下降量。默认包含交叉熵权重 0.2 的原始方案和 0.08、0.02、0 的对照。模型旁的 JSON 保存所有候选曲线、选择索引、数据拆分和输入指纹。选中模型仍需独立验收。

`fixed_prefix` 在原版草稿所到达的前缀上替换评分，只评价重叠。`actual` 分别使用两套真实轨迹，包含连续接受直方图和每块产出。`native_check` 在两条轨迹输入一致的部分比较 NumPy 与原生实现。按题差值区间按主题分层、在每族内成对重抽，12 题只适合试采。CPU 采集额外克隆目标采样器，耗时不能用作生产速度。
