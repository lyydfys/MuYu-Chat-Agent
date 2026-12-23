# MCAQ-Speed 专家权重实验

以 Qwen4-35B-A3B HEXQ2K 的双片 GGUF 为基底，目标是在量化后继续使用移动端的 V1 验证流水线、HVX5 点积和 [T3 预填充](storage/T3.md)。Speed 是研发目标，实际速度须按模型摘要分别验证。

## 配方

- 完整保留 40 层、10240 个路由专家、Top-8、共享专家和所有非主干专家权重。主干的每个投影均为标准 Q2_K，每 256 个权重含量化码和比例共 84 字节，折算 2.625 bit/weight。每个投影 344064 字节。非专家部分沿用原文件的精度。标准推理图无需额外残差计算，权重读入量也没有随此配方减少。
- 参考 [White-Wolf13 的 APEX-I-NANO](https://huggingface.co/White-Wolf13/Qwen4-35B-A3B-APEX-GGUF/tree/29a0e6a97c964c9628b90ae183aca8fb8f550f31) 的投影分配。历史抽查的 Gate 用 IQ2_S，Up 在第 24 层起改用 IQ3_XXS，Down 用 IQ4_NL。Speed 只借用优先保护 Down 和后段 Up 的思路。所有变更均来自[官方 BF16](https://huggingface.co/Qwen/Qwen4-35B-A3B/tree/c93e56b88723044caa5fb44d752795e41f7a0cc8) 的量化结果与自有校准，未导入 APEX 权重或其编码。遵守上游模型许可和声明。
- Full 用[常规 Q2V2](Q2V2.md) 的全部 Down 和第 24 至 39 层的 Up 替换原值，仅动 14336 个投影。其余保留 HEXQ2K。Q2V2 的 Gate 和 Up 用逐通道激活均方值校准，Down 用 BF16 专家的 SwiGLU 均方值校准。
- 对 cal 上各层按 Top-8 路由权重平方和排在前两位的专家，额外计算实际量化 Gate、Up 形成的 SwiGLU。首次尝试用均匀和路由加权的激活能量各半，重新量化 BF16 Down。若未通过，尝试以实际隐藏状态和 BF16 完整专家响应为目标，对 Q2V2 的 Down 分块比例做有正则项的最小二乘拟合，更新相对幅度上限 4%，再按 FP16 舍入。两份捕获的全输入和按路由加权的输出平方误差均须严格下降。两份捕获均属于开发数据。
- Hot 仅采用通过上述检查的专家。使用对应的 Down，并对第 24 层及以后同一专家使用 Q2V2 的 Up。未通过的专家完全保留原值。未以鹈鹕题、历史测验或真实对话拟合。选取策略参考了先前实验，因此历史结果仅作回归，不能证明泛化。
- Route 是第三种策略。对每层合并两份校准捕获，逐专家累计实际 Top-8 归一化概率平方。按累计值降序选取覆盖该层总值四分之一的最短前缀，平局按专家编号升序。前缀内沿用基底的三投影，其他专家直接使用常规 Q2V2 的完整三投影。此策略不使用 Full 或 Hot 的额外比例拟合。阈值只用于离线分配，运行时路由仍从全部专家中选择。

## 从本地输入重建

在仓库根目录运行。使用 Python 3.11+、NumPy、PyTorch、requests、与仓库相符的 gguf-py。BF16 缓存用 [teacher.py](teacher.py) 生成，每层两名。需要可信且与固定配方一致的 cal 和 fit41 捕获、BF16 缓存、Q2V2 常规版主片以及 ggml-base。按 [T1 工具](storage/README.md) 构建并核验 HTP 编解码器和运行库。动态库必须来自可信目录。文件校验不代替供应链审查。

~~~sh
m=tools/native/moe/mcaq
python -B "$m/speed_fit.py" --base "$base" --calibrated "$q2v2" --cal "$cal" --fit "$fit41" --sources "$teachers" --library "$ggml" --out "$fitdir"
python -B "$m/speed_pack.py" --base "$base" --calibrated "$q2v2" --ple "$ple" --fit "$fitdir" --codec "$codec" --audit "$fullManifest"
python -B "$m/speed_pack.py" --base "$base" --calibrated "$q2v2" --ple "$ple" --fit "$fitdir" --codec "$codec" --hot --audit "$hotManifest"
python -B "$m/speed_delta.py" extract --calibrated "$q2v2" --fit "$fitdir" --delta "$patch"
python -B "$m/speed_route.py" --cal "$cal" --fit "$fit41" --out "$route"
python -B "$m/speed_pack.py" --base "$base" --calibrated "$q2v2" --ple "$ple" --route "$route" --codec "$codec" --audit "$routeManifest"
python -B -m unittest discover -v -s "$m" -p 'test_*.py'
python -B -m unittest discover -v -s "$m/storage" -p 'test_*.py'
~~~

--audit 完整流式构造并核验 120 组张量、所有投影的 HTP 分块逆变换和整片摘要，仅写清单。需要落盘时用 --out 加全新的目录名代替 --audit。目标目录应与 PLE 在支持硬链接的同一卷上，有约 13 GB 以上余量。保留 PLE 共享硬链接，严禁原地改写。

## Hot 离线增量

增量文件须先在电脑端还原。手机运行的是还原后的标准双片 GGUF，不能将增量直接当作 GGUF 导入。只使用可信来源的摘要。还原器仅用 Python 标准库及本仓库的 storage/pack_t1.py，不涉及 Android 自动导入。使用独立提供的有效主片摘要及补丁摘要，防止把不同候选混为一组。

~~~sh
python -B "$m/speed_delta.py" apply --base "$base" --ple "$ple" --delta "$patch" --patch-sha "$patchSha" --primary-sha "$effectiveSha" --out "$newDir"
~~~

文件按小端编码。76 字节头部依次包含 MCASPD01、32 位条目数、主片及 PLE 的各 32 字节 SHA-256。每项为层号、专家号、投影号、保留零四个单字节，然后是完整的标准 Q2_K 投影。按物理偏移严格递增，每层最多两个专家，层 24 起 Up 和 Down 必须成对。应用时核对增量摘要、两个原卷、输出长度和有效主片完整摘要，落盘后再回读发布至新目录。输入卷保持原样。传输中断时丢弃本次未发布输出即可重做。

## 版本与边界

候选均未发布，不改变生产推荐、模型发现、下载、模型身份、界面、推理服务或 API。实验时应单独登记新的权重身份，不能复用原片哈希。手机验证须对齐实际运行库、主模型和草稿摘要、上下文、采样、冷暖机和计时范围。回退选择原始双片。
