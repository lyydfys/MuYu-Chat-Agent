# MCA 架构与源码导航

MCA 在 Android 上提供多个请求入口。排查一次本地聊天时，先沿请求进入执行层，再沿回调检查请求身份、终态和资源释放。

```mermaid
flowchart TD
    UI[Compose 页面] --> Route[页面意图与状态]
    Route --> Chat[聊天业务入口]
    API[本地 HTTP 与 AIDL] --> Contract[认证、协议适配与共享契约]
    Contract --> Chat
    Chat --> Owner[ChatExecutionOwner]
    Owner --> Runtime[BackendRuntimeOwner]
    Runtime --> Runner[GGUF / MNN / LiteRT-LM / GenieX]
    Hub[模型管理] --> Download[下载与校验]
    Download --> Store[模型仓储]
    Store --> Profile[模型身份与运行参数]
    Profile --> Runtime
```

图中箭头表示业务数据流。模块编译依赖以 Gradle 文件为准。云端协议、媒体任务和 DSH 有各自的执行路径。

## 沿一次请求查源码

| 问题 | 首先查看 | 核对内容 |
|---|---|---|
| 谁提供全局资源 | [McaAppContainer](../app/src/main/java/com/muyuchat/mca/composition/McaAppContainer.kt) 和 [MainRuntimeAssembly](../app/src/main/java/com/muyuchat/mca/composition/MainRuntimeAssembly.kt) | 作用域、装配、关闭时机 |
| 消息如何进入执行层 | [ChatRoute](../feature/chat/src/main/java/com/muyuchat/feature/chat/ChatRoute.kt)、[ChatExecutionFacade](../app/src/main/java/com/muyuchat/mca/facade/ChatExecutionFacade.kt) | 页面意图、请求上下文、执行入口 |
| 为什么第二次发送被拒绝 | [ChatExecutionOwner](../core/engine/src/main/java/com/muyuchat/core/engine/ChatExecutionOwner.kt) | 请求身份、繁忙状态、取消和终态 |
| 模型由谁加载和释放 | [BackendRuntimeOwner](../core/engine/src/main/java/com/muyuchat/core/engine/runtime/BackendRuntimeOwner.kt) | 后端生命周期、资源竞争、故障恢复 |
| 为什么设置与实际参数不同 | [GGUF 参数适配器](../core/engine/src/main/java/com/muyuchat/core/engine/LlamaCppRuntimeParameterAdapter.kt) | 加载参数、热参数、运行时支持和回退 |
| API 与页面表现不同 | [本地 API](../api/local/) 和 [推理契约](../core/inference-contract/) | 认证、模型标识、流式终止帧与错误映射 |

## 启动与模型变更

[启动状态](../app/src/main/java/com/muyuchat/mca/AppStartupViewModel.kt)区分同进程重入与上次启动中断。[启动后任务](../app/src/main/java/com/muyuchat/mca/MainPostStartupCoordinator.kt)安排模型核验。界面就绪、模型可用、摘要核验完成是三个独立事件。

[模型仓储](../core/modelstore/src/main/java/com/muyuchat/core/modelstore/ModelStoreRepository.kt)负责清单和核验提交。[审计缓存](../core/modelstore/src/main/java/com/muyuchat/core/modelstore/ModelIdentityAudit.kt)最多保留 128 项，仅在同一进程重复启动且符合条件的单文件标识、大小、修改时间和摘要记录均一致时复用。显式核验仍计算完整摘要。提交前检查文件变化，避免把旧结果写到新文件上。

## 修改前的回归检查

- 页面与 API 通过共享执行入口调度推理。测试并发发送、停止、断连、重载和旧回调到达，确认不会把旧结果写进新会话。
- 变更下载和导入时，检查分片缺失、中断恢复、哈希不符、目标文件被替换和已有模型引用迁移。
- 后端加载失败可能直接返回错误。只有存在明确的兼容路径时才记录回退。请保留最初失败原因。

[维护合同](architecture/MCA_PROJECT_HARD_LOCK.md) · [实际后端](INFERENCE_ENGINE.md) · [构建](BUILD.md)
