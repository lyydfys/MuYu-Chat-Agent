# MCAQ-B1 混合量化实验

该目录提供离线专家量化器、独立读取器和小样本误差检查。B1 是绑定两片原始 HEXQ2K 的增量文件。原模型仍保留全部 40 层、10240 个路由专家、top-8、PLE、共享层和词表。Android 尚无此格式的运行图，不能作为 GGUF 导入或替换原模型。

## 重现流程

需要 Python 3.11+、NumPy、PyTorch、requests 和仓库对应的 gguf-py。首次获取只下载选中投影，需访问 Hugging Face。教师使用 [Qwen 官方 BF16](https://huggingface.co/Qwen/Qwen4-35B-A3B/tree/c93e56b88723044caa5fb44d752795e41f7a0cc8)，Apache 2.0。须保留使用和再分发许可。下载器检查固定版本、索引摘要、Range 边界、张量名称与维度。局部 SHA-256 用于检测缓存损坏，未验证上游完整分片摘要。

1. 由本机 llama.cpp CPU 后端分别运行 fixtures/cal.txt 和 fixtures/dev.txt。capture.cpp 使用 llama.h、ggml-backend.h 和对应的 llama、ggml、ggml-cpu、ggml-base 库编译。编译和测试通过仓库的构建锁执行。参数依次为首片路径、文本文件、未占用的输出路径。也可使用等价的 eval callback 采集。只使用自有校准语料，避免将用户会话、模型和激活提交到仓库。
2. 采集格式为重复的小端记录。每条为两个 int32（层号与 token 数），紧跟 [n,2048] float32 的路由器输入和 [n,256] float32 的路由 logits。所有位置都请求 logits。需检查各层行数和权重回算。校准和验收输入必须不同。以下命令从本目录执行，所有示例输出路径均应替换为仓库外或本地验证目录。
3. [CPU 对照适配器](cpu_overlay.py) 接收 ggml CPU 的可写浮点张量。对每个待评分会话建立 CPUOverlay，传入已核验的 Reader。基线传入 None。每个 ffn_moe_gate、ffn_moe_up、ffn_moe_down 的 MUL_MAT_ID 完成时，以层号、投影名、输入、实际专家 ID 和输出调用 project。全部位置输出 logits 后，用 finish 校验每层三个投影全部经过回调且命中数一致。使用独立的保留文本检查整模型未见语料的逐词损失。quality.py 对比同一运行库、同一输入的逐词损失记录。输入文件名采用 split-base.json 和 split-candidate.json，记录包含 split、tag、sha、tokens、hits、top、loss。top 是每个目标位置的首选词 ID，loss 是参考词负对数概率。基础模型的替换次数 hits 应为零，候选必须实际命中。
4. smoke.json 仅有八题，作为选项排序检查。答案质量验收还需独立的中文、推理、数学、代码执行、长文本与多轮任务，另测手机真实前端、API、热机、草稿接受率和生成速度。仅凭本目录的指标不能确认整体质量或批准发布。

~~~sh
python -B teacher.py --cal /work/cal.raw --out /work/teachers --count 2
python -B pilot.py --base /models/hexq2k --sources /work/teachers --cal /work/cal.raw --dev /work/dev.raw --count 2 --q4-fraction 0.25 --output /work/candidate.mcaq
python -B test_overlay.py
python -B quality.py /work candidate holdout code
~~~

## 分配策略与边界

- 每层用校准文本的 top-8 归一化权重平方和排序。默认每层 2 个专家，只覆盖全部专家的 0.78%。未命中的专家沿用原 Q2_K。不可使用鹈鹕题做校准。
- 候选从原始 BF16 的 gate_up_proj 先切 gate、再切 up。对 32 元素组分别拟合带符号 FP16 比例和 3、4 位整数，用输入激活二阶矩及均匀先验加权。Down 以教师 SwiGLU 激活标定。
- 以完整专家输出与 BF16 的路由加权平方差为目标，比较 333、334、443、444 四种组合。每组最多 80 个专家，动态规划按 128 KiB 为增量单位分配 Q4 投影。Gate 和 Up 同精度。预算下没有可改善的解时停止。该布局与 GGML 的 Q3_K、Q4_K 编码不兼容。
- 局部误差以固定 HEXQ2K 隐状态和路由计算。只比较变更专家，按专家分别累积误差，未计入多个专家的误差交叉项。没有实际路由时不报告路由误差。生成文件属于实验候选，即使 localGate 通过也保持 release=false。
- 不能把 B1 直接送入 HVX5 的 Q2_K 固定跨度内核。后续需增加按精度区分的缓存和算子并做字节、数值与真实图验证。增量方式额外占用固态存储，不具备整包压缩效果。

## 文件格式

整数为小端。头部为 8 字节魔数 MCAQB01 加结尾零、uint32 专家数、uint32 数据区起点、两个 32 字节 GGUF SHA-256、20 字节教师提交 ID、32 字节头部前缀及对齐后目录的 SHA-256。目录每项 48 字节，依次为 uint16 层号、uint8 专家 ID、三个 uint8 投影位宽、两字节保留、uint64 文件偏移和 32 字节专家内容 SHA-256。数据区按 4096 字节对齐。每条记录存放完整 Gate、Up、Down 三个矩阵。每个矩阵先写 32768 个 FP16 比例，再由低到高写每个位平面，平面内低位对应较早的权重。解码为 (无符号码值 − 2^(位宽−1)) × 比例。

校验失败时应拒绝整个增量并按原始模型重试，不能混用部分损坏的权重。索引缺项返回 None 表示保留原始专家。输出先写入临时文件，逐条回读后以硬链接无覆盖发布，需要目标目录支持硬链接。不同基底、校准或教师使用独立目录。

## 第二轮分层筛选与计算对照

第二轮沿用 MCAQB01 二进制格式。每十层组成一组。先在 search 文本上单独运行每组，其他层全部沿用基底。只保留平均负对数似然下降超过 0.001 且四段中至少三段下降的候选。各组独立选优，未入选的组沿用原精度。筛选后重新跑整图以测量组合效应。不会在重组时重新量化。

- 在空实验目录生成 search-base.json 及 search-balanced-0.json 至 search-balanced-3.json、search-routed-0.json 至 search-routed-3.json。记录格式同前，tag 分别为 base、balanced-0 等。传入的两份增量必须与运行记录一一对应，运行方另存源文件摘要供复核。没有合格层组时只写 selection.json。
- 单篇搜索易过拟合。新增的可重复参数 --extra-search 接收其他独立筛选文本的 split 名，需提供对应的每组实测记录。仅所有文本都通过的层组可选，以最差文本的平均损失变化排序。使用 --selection 比较时会排除这些文本的相同摘要。仍需人工核对不同文本的内容重叠。已经看过结果的文本不能再用于证明后续改版的泛化。
- 使用同一 CPU 图分别生成 base、control、selected。base 不修改投影，control 通过 BaseControl(reader, first_shard) 读取相同坐标的原 Q2_K 矩阵，selected 读取候选。后两者使用相同的 FP32 矩阵乘法。传给 CPUOverlay 前先独立核验两片基底与增量摘要。因后续隐藏状态和路由可变，实际命中数可能不同。比较 control 与 selected 可估计权重替换的影响。
- fixtures/quiz2.json 中的每个题目使用独立序列、独立位置编号。提示为“单选题，只回答字母。”换行、题目、换行、“答案：”。取答案冒号的下一词 logits 中 A、B、C、D 四项的最大值，四个标签均须为单个 token。右侧补齐内容不得计入评分。不要向输入拼入正确答案。

~~~sh
python -B ablate.py --runs /work --balanced /inputs/balanced.mcaq --routed /inputs/routed.mcaq
python -B quality.py /work selected geo algorithm arithmetic writing --selection /work/selection.json
python -B quality.py /work selected geo algorithm arithmetic writing --selection /work/selection.json --control
python -B -m unittest discover -s . -p 'test_*.py'
~~~

## 原生读取器核验

mcaq_reader.hpp 为离线 C++17 参考实现。传入两片基底摘要和教师提交 ID 的原始字节。Reader 每次 load 读取并校验一个专家，缺项清空输出并返回 false。遇到错误抛出异常，调用方需丢弃该会话。Expert.project 按位平面顺序直接执行单向量投影。每个会话独占 Reader，避免共享文件游标。该参考实现尚未接入生产图。

用同一版本 llama.cpp 的 vendor/hash/sha256/sha256.c 编译为 C 对象，包含路径为 vendor/hash。再以 C++17 编译 check_native.cpp，包含路径为 vendor，链接该 C 对象。Android 使用对应 NDK ARM64 工具链。两端程序接受增量文件及 168 字符的小写十六进制绑定串，顺序为 primary、secondary、教师 revision。每行输出层号、专家号、投影序号和解码后小端 FP32 矩阵的 SHA-256。程序同时对比直接投影与展开后逐行点积。保存 Android 标准输出后可执行以下检查，包含错误绑定、索引损坏、内容损坏、截断四类拒绝测试。

~~~sh
python -B verify_native.py /work/selected.mcaq /work/check --android-output /work/android.sha
~~~

## MCAQ-S1 定长比例校正实验

沿用 HEXQ2K 两片和原生 Q2_K 算子。每 256 个权重的 84 字节块保留前 80 字节，仅拟合末尾的两个 FP16 比例 d 和 dmin。refit.py 使用带约束的岭回归，联合估计 Gate 和 Up，再用校正后的 SwiGLU 激活拟合 Down。每个比例的相对变化最多 8%。需要与基底匹配的教师矩阵和三份不同的路由捕获，前两份用于拟合，三份都参与筛选，不能作为独立评测。

calibrate_scales.py 枚举各投影保留原值、应用一半、应用全部校正的组合。三组局部误差都须下降超过 1%，输出变化平方和相对原误差的比例都须不超过 0.06，按最差组的误差比加一半扰动比选优。整图仍须独立对照。请为每次实验选择新路径。

~~~sh
python -B calibrate_scales.py /inputs/hex /inputs/selected /inputs/fit1.raw /inputs/fit2.raw /inputs/dev.raw /work/robust.bin
python -B diagnostic/export.py /work/hybrid-source /work/isolated /work/robust.bin /work/robust.json
~~~

每条小端记录 16420 字节，前四字节依次是层、专家、投影、保留零，后接原投影 SHA-256 原始 32 字节和 4096 对比例。配套 JSON 记录两片基底、教师版本、捕获文件与增量摘要。CPU 离线评估使用私有写时复制映射，图同步后恢复并关闭映射。原 GGUF 不变，生效权重应同时以基底和增量摘要标识。

诊断导出器核验原始源码和补丁后的摘要，最多导出 240 条投影。须在导出目录的 third_party/llama.cpp/src 下汇编 patch.S 以解析 scales.bin。scale_bank.hpp 在载入时还原每条 344064 字节的完整矩阵，全部核验成功后供预排布与换入使用。未选投影仍走原矩阵。实验同时包含采样遍历和临时文件管理优化，不能从一次组合测量推断比例校正的独立提速。

S1 依赖完整基底。电脑端的 MCATQ2K1 专家预排布属于另一种派生缓存，单独用原片生成的缓存不含 S1。复用前需校验有效权重版本、布局与覆盖范围。诊断导出不会开启生产版自动导入。

## MCAQ-R1 稀疏通道补丁

只用于离线研究。沿用上面的两份原始基底、教师获取方式和激活格式。先采集不同的 cal.txt 和 fit41.txt，以 cal 选择每层两名专家，用这两组激活拟合。评估另用未参与选择或拟合的语料。命令从本目录运行，须使用新输出路径。

~~~sh
python -B residual_pilot.py --base /work/hex --sources /work/teachers --cal /work/cal.raw --fit /work/fit41.raw --device cuda --output /work/r1.bin
~~~

每个专家的候选项包括 Gate、Up 的行和 Down 的列。对 BF16 与 Q2_K 解码矩阵之差做 M4 量化，每 32 个值共用一个 FP16 比例。用解码后的残差计算每个通道单独加入时对专家最终输出的平方误差改善，保留至多 80 个正收益通道。选择时使用带均匀先验和上限的路由权重平方。各通道互相影响，联合效果须用独立数据另测。

文件使用小端序，魔数为 ASCII 的 MCAQR01 后接零字节。头部依次包含魔数、uint32 专家数、两片原始模型各 32 字节 SHA-256、教师 20 字节 revision。每条记录依次为 uint8 层号、uint8 专家号、uint16 通道数、升序 uint16 通道编号数组和对应的通道数据。编号为投影序号乘以 512 加上通道号。每个通道先写 64 个比例，再写四个从低到高的 256 字节位平面，每字节从最低位开始，解码整数减 8。整个文件末尾附前文的 32 字节 SHA-256。最多 80 个专家。读取前需核验实际基底，两片摘要和教师版本由调用方传给 residual.read。

离线回放保留原生 Q2_K 运算。对实际命中的专家，在非线性或聚合之前将修正量加到对应投影输出。Gate 和 Up 的修正量为输入乘以通道矩阵的转置，仅写入对应输出列。Down 只取选中输入通道，乘以通道矩阵后加到全部输出。未命中时沿用原值。检查三个投影各自的覆盖行数和命中数。文件只包含差值，不能用作独立模型、B1 替换矩阵或直接交给 HVX5。关闭离线回调即可恢复原始运算。
