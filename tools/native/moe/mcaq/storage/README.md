# MCAQ-T1 实验格式

按专家连续存放三个投影的第二版见 [MCAQ-T2](T2.md)。两种格式各自拥有独立的头部版本和诊断构建。

适用于本仓库 [Qwen4 高性能基线](../../baselines/qwen4-hybrid/README.md) 和 pack_t1.py 固定的 HEXQ2K 双片。保留全部非专家权重、共享专家、路由和 MTP 头。主干专家按 HTP 原生分块存放，每个投影只存一份。没有二次量化，不能叠加 S1 或已有预排布缓存。尚未连接生产导入流程。

## 离线打包

以 x64 MSVC 开发者 PowerShell、Python 3.11+、兼容的 ggml-base 动态库和导入库为例。使用新输出目录。codec.dll 需要在其所在目录或受信任的 DLL 搜索目录里找到对应 ggml-base.dll。转换器源码由仓库维护，HTP 和 GGUF 依赖来自 llama.cpp，沿用其 MIT 许可。模型有独立许可，转换不赋予额外分发权利。

~~~powershell
$folder = 'tools/native/moe/mcaq/storage'
& "$folder/build-codec.ps1" -GgmlBaseLib $importLibrary -OutDir $newBuild
Copy-Item -LiteralPath $matchingGgmlBaseDll -Destination $newBuild
python -B "$folder/pack_t1.py" $firstShard $pleShard "$newBuild/codec.dll" $newMcaqPath
python -B -m unittest discover -s $folder -p 'test_*.py' -v
~~~

目标名以 .mcaq 结尾。打包输出同名 .ple 硬链接，两个卷可复制到另一台设备独立存放。打包位置与原 PLE 必须支持同卷硬链接。两份原片在转换前核验，转换中检查所有投影的逆变换、原片回读摘要和长度。关闭输出并回读验证后才发布。相同位置再次运行不会覆盖既有主卷。磁盘不足或写入失败时保留原片。进程被强制结束时，确认无写入者后才可清理对应的 .mcaq- 暂存目录。未完成主卷发布时可以复用同源 .ple。任何一方均不可原地写入共享卷。

## 卷格式

使用小端无填充字段，版本 1 的固定规格如下。

|起始字节|长度|内容|
|---:|---:|---|
|0|8|MCAQT001|
|8|32|八个 u32，依次为头长 15264、布局版本 1、层数 40、专家数 256、投影数 3、单专家投影跨度 344064、分块字节 336、量化块权重数 256|
|40|32|四个 u64，主卷总长、PLE 卷长、专家区绝对起点、专家区长度|
|72|64|转换前主片、PLE 的 SHA-256 原始摘要各 32 字节|
|136|960|按逻辑层号和 Gate、Up、Down 排列的 120 个 u64 投影绝对偏移|
|1096|14168|保留零|
|15264|12922970208|沿用 GGUF v3 元数据编码和张量跨度。120 个主干投影已替换为 HTP 分块字节|

主卷共 12922985472 字节。投影分组起点 359874560，专家区长 10569646080。层 8 和 9 物理上在层 15 之后。层内专家 e 的起点为投影绝对偏移加 e × 344064。所有起点都按 16 KiB 对齐。配套 .ple 共 11520258240 字节，字节与原单张量卷完全相同。不要删除主卷头并直接交给普通 GGUF 执行器，专家的内存布局不同。

## 运行和验证边界

~~~powershell
python tools/native/moe/baselines/qwen4-hybrid/replay.py --export $hybrid
python tools/native/moe/mcaq/storage/export_t1.py "$hybrid/third_party/llama.cpp/src" $newSource
~~~

隔离导出器只修改模型读取、上下文与专家缓存三份源码。编译时保留原基线源目录和 moe_tile_layout.hpp 的 include 路径，替换对应三个对象。check_t1.cpp 验证两卷、目录和词表。check_tiles.cpp 与 codec.cpp 组合构建，分别链接 x64 和 ARM64 的 HTP 实现，二进制标准输出应完全一致。HTP 原始转换由 htp_pack_expert_tiles 实现。

只接受已核验且不可由外部改写的实验卷。主卷头记录来源摘要，不能用于自证转换后文件完整。导入时从可信清单获取转换后主卷 SHA-256，调用 pack_t1.verify_pair，验证通过后再开放读取。t1.hpp 校验卷长、完整头、目录、形状和数据偏移。新格式只在全部主干投影映射为主机权重且 DSP 实际支持缓存图时使用。源映射是只读的，遇到 CPU 回退或不匹配的计算图时不能把 T1 分块数据解释为普通 Q2_K。诊断入口使用 MCAQ_T1_FRONTEND_TRIAL 编译开关，沿用旧测试的模型登记与预检，底层切换到已校验的私有主卷。独立原生入口可直接传入同名两卷中的 .mcaq 文件。完整限制及后续接入条件见 [ADR 0017](../../../../../docs/adr/0017-mcaq-t1-storage.md)。
