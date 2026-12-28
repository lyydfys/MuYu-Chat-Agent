# MCA 实现状态

当前源码基线为 **v0.8.0 / versionCode 29**。历史验证报告保留用于追溯，不替代当前版本证据。

## 当前能力

- Android 多模块 Compose 应用，包含聊天、模型管理、图片、Agent、DSH、视频、设置和 Local API。
- 本地聊天运行时包括 MNN、GGUF/llama.cpp、LiteRT-LM 和 GenieX/QAIRT。
- 模型下载支持 ModelScope、Hugging Face 镜像优先、断点续传、SHA-256、分片和原子安装。
- 本地 API 提供认证的 OpenAI 兼容模型列表、聊天 JSON 和 SSE 流式接口。

## v0.6.1 验证

- 12GB Snapdragon 8 Elite 真机覆盖升级成功，UID、首次安装时间和 11 个模型文件的路径及大小保持不变。
- 正式包覆盖后一次内部就绪日志为 367 ms。后台完整核验可持续更久，但不阻塞主界面。
- 推荐页修正扩展内存导致的容量高估。
- Nanbeige4.3-3B Q4_K_M + HTP + DFlash2 已接入。草稿缺失时回退主模型。
- 签名候选包的七道代码题输出哈希一致，单步约 12.59 token/s，动态调度约 14.24 token/s。该数据是原生解码对照，不是端到端承诺。
- 悬浮状态显示 SoC 热区和电池温度，图表默认收起。
- 候选阶段 App 单测 6,614 项中 6,601 项通过、13 项跳过，零失败。后续设备状态定向测试 33 项通过，架构规则 20 项通过。未在最终提交重跑全量矩阵。

最终签名包的 IQ4_NL 在应用中成功加载，本地流式自检 HTTP 200，界面显示约 12.2 token/s。[测试记录](docs/BENCHMARKS.md)区分了候选包、正式包及对应的模型。尚未在正式包完成 Q4_K_M 从下载到完整回答的端到端复测。

## 运行与恢复

模型加载参数、每次生成的采样参数和会话绑定分别管理。调优配置与模型、设备和后端身份关联。对比两次运行时先检查实际生效参数、是否重载和回退原因。请求停止后检查执行结束与资源释放，不能只依据页面按钮状态判断。

此前 MNN 视觉和 Qwen3.6 的历史验收保存在[旧版实现记录](https://github.com/lyydfys/MuYu-Chat-Agent/blob/v0.6.1/IMPLEMENTATION_STATUS.md)，不代表这次重测。

## 兼容性边界

硬件信息只用于推荐排序和运行时选择，不得形成下载、导入或加载门禁。完整性检查、原生加载和真实图执行决定模型是否可运行。

未宣称任意 Snapdragon 设备都通过 HTP/NPU 验证，也未把 14.24 token/s 扩展为所有设备或端到端页面保证。图片、视频和部分 QAIRT/LiteRT-LM 包仍需按设备、固件、温度和资产逐项验证。

## 入口

- [构建](docs/BUILD.md)
- [发布](docs/RELEASE.md)
- [模型兼容性](docs/MODEL_COMPATIBILITY.md)
- [架构合同](docs/architecture/MCA_PROJECT_HARD_LOCK.md)
- [v0.8.0 发布说明](docs/releases/v0.8.0.md)
- [v0.7.0 发布说明](docs/releases/v0.7.0.md)
- [v0.6.1 发布说明](docs/releases/v0.6.1.md)
