# MCA 文档中心

[项目首页](../README.md) · [下载正式版](https://github.com/lyydfys/MuYu-Chat-Agent/releases/latest) · [v0.7.0 更新说明](releases/v0.7.0.md) · [当前实现与验收](../IMPLEMENTATION_STATUS.md)

## 第一次使用

1. 在 Android 8.0 及以上的 ARM64 设备上安装签名 APK。安装包不含模型权重。覆盖升级前保留重要资料，使用同一签名来源。
2. 进入 **模型管理 → 推荐**，先选一个能放入可用内存的小型文本包。下载后回到 **本地**，点「加载」。已有模型可通过导入入口选择。等状态显示「已就绪」再发送消息。
3. 想验证离线运行，可在模型下载完成后关闭联网检索和外部工具，切到本地模型，断网发送一道有明确答案的问题。云端模型、搜索和远程工具仍需网络。
4. 需要给其他应用调用时，先在 **本地 API** 开启「本机调用」，运行「测试聊天接口」。仅本机使用时无需开放局域网端口。

## 按问题查找

| 我要做什么 | 阅读顺序 |
|---|---|
| 选择量化和设备后端 | [模型选择](MODEL_OPTIMIZATION.md) → [格式与兼容性](MODEL_COMPATIBILITY.md) → [运行时](INFERENCE_ENGINE.md) |
| 看懂速度和质量差异 | [聊天统计](CHAT_GENERATION_METRICS.md) → [测速记录](BENCHMARKS.md) → [投机解码](SPECULATIVE_DECODING.md) |
| 配置 Agent 与联网 | [工具审批](AGENT_GUIDE.md) · [联网检索](WEB_SEARCH.md) · [云端协议](CLOUD_API.md) |
| 模型加载失败、温度异常或升级失败 | [排障](TROUBLESHOOTING.md) · [权限](PERMISSIONS.md) · [隐私](../PRIVACY.md) |
| 修改源码、运行测试 | [架构与调用链](ARCHITECTURE.md) · [构建](BUILD.md) · [贡献指南](../CONTRIBUTING.md) |
| 发布与核验 | [签名发布](RELEASE.md) · [历史版本](releases/) · [第三方声明](../THIRD_PARTY_NOTICES.md) |

## 如何使用历史资料

[架构决策](adr/)记录选择背后的原因。[技术提案](proposals/)记录目标和待验证的实验。[验证记录](verification/)只适用于各自注明的版本、设备、模型和配置。带日期的交接、诊断和修复报告保留原路径，便于追溯之前的提交。复现当前版本请从上表进入。

网站目录里的静态下载信息是构建快照。发布时按照[网站同步说明](website/deploy/README.md)核对线上数据，安装包版本与校验值以对应 GitHub Release 为准。


## 维护文档

发布时同步应用版本、更新说明、实现状态和受影响的运行时文档。运行 `python tools/verification/check_current_docs.py` 检查当前指南的相对链接、版本号、LiteRT-LM 依赖与关键构建说明。它不访问外部网站，不核验下载内容、Markdown 锚点或历史报告。签名 APK 的摘要另与 GitHub Release 资产核对。
