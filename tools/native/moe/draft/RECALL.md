# W01 条件召回试采

W01 是独立实验包。原 Code v2 保留原图、16 个候选与现有概率验收。实验包仅添加对齐的 GGUF 字段，冻结全部草稿张量。命名、SHA-256 和每次运行的选择器日志共同标识实验。回退时重新打开原版 Code v2。不要覆盖推荐文件。

## 图与采样

一次前向保存每个提案位置的一元前 64 个短表 ID、64 个一元分数和 256 个 gate 值。锚点行保存版本标记及宽度。抽样时根据锚点或上一位刚抽出的全局 ID 查原始 Q8_0 前驱，乘以 gate 后，对 64 个后继打分。保留最高 16 个，同分优先小 ID。之后走原有按全局 ID 排序的抽样和实际 q 的拒绝重抽。R02 可在选完 16 个词后修正打分。

投机实例按 d2t 将 32,768 个后继的 272 字节量化行复制到连续缓冲，共 8,912,896 字节。初始化按最多 4,096 行分批读取。保留原始后继和全词表前驱，因此这份缓存增加内存。普通多序列、原始 logits 与无 d2t 路径保留原图。实验路径限单序列、跳过锚点输出、16 个终选词与匹配的模型格式。

## 构建和复现

使用 [现有 teacher 工程](CMakeLists.txt) 和独立构建目录，运行前备齐 [采集依赖](REJECTION.md)。该工程默认对 teacher、草稿选择器、投机采样器启用 `MCA_DRAFT_WIDE`。显式传入 `-DMCA_DRAFT_WIDE=OFF` 可构建仅支持旧格式的采集工具，此时 teacher 会拒绝 `--recall-5`。Android 的 W01 执行还需草稿模型携带匹配的元数据，普通 Code v2 沿用原选择器。

[新代码题](recall-fixtures.tsv) 按 HTML、JavaScript、数学、多轮轮转。索引 0–3 训练，4–7 开发，8–11 独立留出。每组题意不同。短输出用于检验接口和早段趋势，长代码尾段收益需另行验证。留出题不得反向调参。

下面假定 `$teacher` 为带 W01 的 teacher，`$target` 指向两片主模型的第一片，`$code` 指向原始 Code v2，`$work` 是新建的输出目录。各步成功后再执行下一步。

```powershell
$lab = 'tools/native/moe/draft'
$tasks = "$lab/recall-fixtures.tsv"
$wide = "$work/W01.gguf"
$student = "$work/W01-R02.gguf"
python "$lab/recall_model.py" $code $wide
& $teacher $target $code $tasks "$work/train-base.bin" 96 0 8 --rejection-5 > "$work/train-base.out" 2> "$work/train-base.err"
& $teacher $target $wide $tasks "$work/train-w01.bin" 96 0 8 --recall-5 > "$work/train-w01.out" 2> "$work/train-w01.err"
python "$lab/recall_trace.py" "$work/train-base.bin" "$work/train-w01.bin" "$work/train.json"
python "$lab/distill_recall.py" $code "$work/train-w01.bin" $teacher $wide $student
$cardSha = (Get-FileHash "$work/W01-R02.json").Hash
python "$lab/recall_projection.py" $code "$work/train-w01.bin" "$work/projection.json"
& $teacher $target $code $tasks "$work/base.bin" 128 8 12 --rejection-5 > "$work/base.out" 2> "$work/base.err"
& $teacher $target $wide $tasks "$work/wide.bin" 128 8 12 --recall-5 > "$work/wide.out" 2> "$work/wide.err"
& $teacher $target $student $tasks "$work/student.bin" 128 8 12 --recall-5 > "$work/student.out" 2> "$work/student.err"
python "$lab/recall_audit.py" $code $teacher $student $cardSha "$work/base.bin" "$work/wide.bin" "$work/student.bin" "$work/holdout.json" --diagnostic "$work/projection.json"
```

## 指标与限制

- `MCADF2V4` 保留每个真实到达位置的 V3 字段，并附加 64 个本地 ID、全局 ID、一元分数、条件分数和 256 维条件向量。每行 7,692 字节。拒绝后未到达的后缀不产生监督。原始 V1、V2、V3 仍使用各自的读取器。
- `total_per_verification` 是实际累计交付除以验证次数，包含每题第一个 token。`delivered_per_block` 只统计进入验证后新增的交付。主指标按实际验证块汇总，附按题平均和每题详情。CPU 采集有额外的独立复算和写盘，禁止用它估计手机吞吐。
- `w01_fixed_prefix` 只比较相同前缀的候选覆盖和概率重叠。32 维诊断以训练集的 gate 与前驱乘积做 SVD，用训练目标残差做岭回归。FP16 输出表为 32,768×32，投影为 256×32。64 名以外未记录的一元分数不超过第 64 名。把该分数与每个词的投影修正相加，若仍低于已知第 16 名，则该词不可能进入终选。报告给出已知集合和全表覆盖的保守上界。该上界不代表原生实际验收。
