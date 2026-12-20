# Qwen4 移动端性能基线 38

这是 MCA 的单请求诊断基线。V3 在加载时按层临时预排布专家，首批全位置 logits 触发一次排空，此后 V1 解码按 gate/up 和 down 的就绪时机分段发布。v79 HVX5 在紧凑 Q2_K 单行点积中拆分奇偶整数累加链，保留缩放顺序。HTP 协议仍为 0x48563502。临时文件由读取器管理，无法建立时沿用原始权重读取路径。

## 还原源码

需有完整 MCA 历史和已初始化的 llama.cpp 子模块。使用 Python 3.10+ 和 Git，在仓库根目录运行以下命令。省略 --export 仅校验。导出目录必须尚不存在。

~~~sh
python tools/native/moe/baselines/qwen4-hybrid/replay.py --export .verify/qwen4-hybrid-src
~~~

[清单](source.json) 固定 MCA 与 llama.cpp 的 Git 基点。重放仅使用临时索引和对象目录。先对 MCA 应用 [头文件和测试补丁](mca.patch)，再按 stq1_0、kleidiai-kquant-fallback、hexagon-prebuilt、mobile-moe 的顺序使用基点内的 vendor 补丁，最后应用 [引擎补丁](llama.patch)。逐个检查 MCA 输入的 SHA-256 和完整 llama.cpp 树 ID。llama.cpp 使用其仓库自带的 MIT 许可。删除独立导出目录即可撤销导出。

导出内容为引擎和对应测试源码。应用生产构建不自动加载这组补丁。原实验复用了历史诊断前端、测试 APK 和基础运行库，本目录不包含这些二进制、模型或签名材料，无法单独重建同一签名包。

- ARM64 Android API 26，NDK 29.0.13113456。沿用诊断编译开关 MCA_Q4_LAB、MCA_Q4_VERIFY_SKELS 和 MCA_Q4_PROJECTION_PIPELINE，对 llama-moe-cache.cpp 另启用 MCA_MOBILE_MOE。MCA 头文件目录为 core/native/src/main/cpp/mca/llm。
- Hexagon SDK 6.7.0.0，工具链 21.0.04。按项目构建锁约定，在导出目录下使用 tools/native/moe/build-htp.sh v79 和 tools/native/moe/hvx-mmid-sim.sh v79，产物路径应指向独立目录。
- [整层测试](wave_test.cpp) 使用 Linux、C++17、pthread 及导出的 MCA 头文件和 third_party/llama.cpp/vendor 包含目录。保留断言，传入有充足空间的临时目录。覆盖 256 个专家、损坏回退和描述符释放。

## 已测范围

12 GB 骁龙 8 至尊版，离线 MainActivity 完整鹈鹕 SVG 测试。双片 Qwen4-35B-A3B HEXQ2K 配 RadixArk DFlash2 Q8_0。宽度 7，cap 32，专家缓存上限 3072 MiB，features 168，hvx 5，experts 53。上下文 16384，输出上限 8192，seed 42，温度 0.6，top-k 20，top-p 0.9，重复惩罚 1.05，关闭思考和前缀复用。

| 每组一次 | V1 | V3 | 本组合 |
|---|---:|---:|---:|
| 发送到回答稳定两帧 token/s | 17.6273 | 17.6914 | 18.2339 |
| 解码 token/s | 18.1808 | 18.0009 | 18.5531 |
| 正文可见 s | 12.700 | 7.969 | 7.769 |
| 加载 s | 26.582 | 54.971 | 49.983 |
| 加载与回答用时合计 s | 385.797 | 412.885 | 397.248 |
| 发送时电池温度 ℃ | 26.0 | 27.6 | 23.4 |

- PASS　原实验输出 6332 token，耗时 347.265 s。三组正文和 HTML 逐字节相同。预览回放有五个不同画面，头顶裁切和车轮悬空仍在。相同加载的本地 API 鉴权 200，匿名 401。原实验通过 268 项 HVX 精确检查、4 项分区测试、整层校验及 6 项相关原生回归。
- PASS　原实验生成约 8.72 GB 临时预排布数据，覆盖 33 层，耗时 23.181 s。切换前后预排布读取累计值均为 6357270528 字节，分段发布 40829 次，紧凑节点 103042 个。没有单独统计单行分支指令。直接读计数包含额外一次启动探测，原实验使用单独的原始计数核验。
- NOT_RUN　同温重复采样、跨设备验证和生产版整包验收。加载后只切换一次，多轮请求不会重新进入 V3。主模型和采样相同，但起温及预排布覆盖有差异，单次结果不能证明稳定增益。改变生产默认前应重做多轮切换和空间压力测试。

实测文件的 SHA-256 见 [指纹记录](measured.json)。
