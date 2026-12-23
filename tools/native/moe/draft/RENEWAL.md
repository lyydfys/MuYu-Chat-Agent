# DFlash2 全起点回放与评分头训练

当一次拒绝改变下一轮起点时，仅比较原有起点上的接受率容易高估收益。这里在一段已生成的短文本上，给每个词重新构造一次宽 5 草稿，再计算生成这段文字平均要验证多少轮。该方法用于筛选候选，最终速度仍须通过真实 App 测量。

## 一次采集

使用本目录的 [CMake 目标](CMakeLists.txt) `mca_draft_teacher`，主模型为同一目录中的完整双片 Qwen4 HEXQ2K，草稿为未修改的 32K Code v2。使用合成题，不读取用户历史。按 [概率验收](REJECTION.md) 准备环境，浮点重建另需 PyTorch。本轮使用 2.6 与 CUDA，CPU 可用于小样本检查。在项目根目录执行，先指定可执行文件、第一片、原版草稿和新输出目录。

```powershell
$lab = "tools/native/moe/draft"
$env:PYTHONPATH = (Resolve-Path "third_party/llama.cpp/gguf-py").Path
$trace = Join-Path $work "example.bin"
& $teacher $target $code "$lab/recall-fixtures.tsv" $trace 96 0 1 --renewal-5
if ($LASTEXITCODE) {throw "teacher failed"}
python -B "$lab/renewal_replay.py" $trace $target $code "$work/replay.json" --wide --device cuda
if ($LASTEXITCODE) {throw "replay failed"}
python -B -m unittest discover -v -s $lab -p "test*renewal*.py"
```

`--renewal-5` 同时生成 `MCABON01` 和后缀为 `.features` 的 `MCABK001`。前者保留每个实际到达位置的 V3 记录，五次全接受后追加一行 256 字节的额外目标分布，草稿概率槽全零。后者包含已提交的上下文、锚点及噪声、归一化草稿输出。模型推理使用原生拒绝采样，附加标签取自独立的采样器副本。用 [renewal_trace.py](renewal_trace.py) 检查整块的记录顺序、词表、概率、上一轮末词及额外标签，旧版格式继续由各自读取器处理。

## 回放的统计含义

对固定文本中下一个实际输出的词 x，令 p 是目标链完成重复惩罚、截断与温度处理后的概率，q 是抽样时草稿真实分布。在输出已知为 x 的条件下，本次通过的概率等于 `min(p(x),q(x))/p(x)`，因为通过和拒绝重抽分别贡献 `min(p,q)` 和 `max(p-q,0)`。分母是 p(x)。在线验证仍使用 `min(1,p(x)/q(x))`。

[回放计算](draft_renewal.py)用连乘得到每轮推进 1 至 6 个词的条件概率。向前传播每个起点被访问的概率，逆序求剩余成本，分别求和并核对。到达设定的文本长度即停止，初始锚点不计入产出。可传入每个位置的成本。返回的梯度允许某个位置提前拒绝反而减少后续验证轮数。单测枚举二词词表长度 4 的全部输出，另查不等成本、零概率及梯度边界。

[重建工具](renewal_replay.py)读取第一片的词嵌入，逐项核对原锚点。每个起点只读取前面已提交的目标状态，候选转移只用已经匹配的前驱。目标概率及后文仅用于监督和计算条件期望。当前限制为无 EOG 的短样本，上下文加 6 不超过 2,048。浮点激活与原生量化结果存在误差，分块改变也可能带来数值差异。用 `--wide` 比较候选表大小，完整表直接归一，区别于先将 64 个压缩到 16 个的 W01。

## 训练与独立评估

[训练程序](distill_renewal.py)复用 288 参数 R02，在目标中加入相对验证轮数、前向 KL 和可选交叉熵。用训练批次拟合，独立开发批次按题等权选择，再冻结 Q12 文本。一次实验使用种子 17、29，与 (KL, CE) 的 (0.15, 0)、(0.75, 0.2)、(1.5, 0.5) 交叉，共六组，每组 60 步，每十步保留一个检查点。选取两个开发分组中较小增益最大的模型，要求各组最大总变差不超过 0.30。保留未校准基准，训练集和开发集任务及模板不能与评估集重叠。

```python
from pathlib import Path
from distill_renewal import Batch, train
from renewal_replay import examples
from reranker import decode

def batch(paths, target, draft):
    return Batch([seq for path in paths for seq, _ in examples(path, target, draft)])

def fit(training, validation):
    for seed in (17, 29):
        for kl, ce in ((.15, 0.), (.75, .2), (1.5, .5)):
            for step, encoded in train(training, seed, kl, ce):
                weights = decode(encoded, version="R02")
                stats = [group.measure(weights) for group in validation]
                if all(s["worst_tv"] <= .30 for s in stats):
                    yield min(s["gain"] for s in stats), encoded
```

把所选编码单独保存为 ASCII 文本后，通过 `--weights` 传给回放程序。候选需要在新题上用完整目标重新生成，再按同模型、采样、设备、回答长度及热状态比较真实总时长。候选覆盖、已知后文的理想最短步数、固定输出下的预计交付和真实生成分别报告。训练数据、权重与采集文件仅保留在本地实验目录。
