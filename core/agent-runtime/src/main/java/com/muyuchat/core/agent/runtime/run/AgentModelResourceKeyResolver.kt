package com.muyuchat.core.agent.runtime.run

import com.muyuchat.core.agent.contract.AgentModelBinding

/**
 * 从一条 run 的**冻结模型绑定**推导它要独占的模型资源键。
 *
 * ## 为什么需要它
 *
 * ADR 0013 §7.2 记录了一个实测事实：本地模型适配器在模型忙时只能让后来的 run 等，
 * 等到 `RESOURCE_WAIT_TIMEOUT_MILLIS`（120 秒）就返回 `RESOURCE_BUSY` 并暂停。
 * 也就是说，把并发上限从 1 提到 2 之后，**本地模型用户会看到两个任务互相把对方挤停** ——
 * 比串行更糟。§7.3 因此建议「先明确并发面向哪类模型」。
 *
 * 这里给出那条建议的落地方式：本地模型是有争用的资源，云端模型不是。
 * 用资源键把它表达出来，交给 [AgentAdmissionPlanner] 决定能不能并行 ——
 * 于是「两条本地 run」自动串行，「本地 + 云端」照常并行。
 *
 * ## 云端与本地怎么区分
 *
 * 看绑定的 `runtime` 前缀：云端适配器的 runtime 一律以 `CLOUD_` 开头
 * （见 `AgentRoutingModelPort.AGENT_CLOUD_RUNTIME_PREFIX`）。这个约定是可注入的，
 * 运行时模块不硬编码任何具体引擎名。
 *
 * ## 键的粒度
 *
 * 用 `assetFingerprint`（同一份权重才是同一份资源），退化为 `modelId`。
 * **不是** runId：两条 run 用同一个模型时正该互斥。
 */
class AgentModelResourceKeyResolver(
    /**
     * 该 runtime 是否**在本机**执行模型。
     *
     * 默认：非空且不以 [CLOUD_RUNTIME_PREFIX] 开头即为本地。调用方可以换成精确判定。
     */
    private val isLocalRuntime: (String) -> Boolean = { runtime ->
        runtime.isNotBlank() && !runtime.startsWith(CLOUD_RUNTIME_PREFIX)
    }
) {

    /** 这次推理要独占的模型资源键，或 `null`（云端，不争用本机模型）。 */
    fun resolve(binding: AgentModelBinding): AgentDeviceResourceLock.ResourceKey? {
        if (!isLocalRuntime(binding.runtime)) return null
        // 契约保证 runtime/assetFingerprint 非空（AgentModelBinding.init），所以这里不需要兜底。
        val target = binding.assetFingerprint
        return AgentDeviceResourceLock.ResourceKey(RESOURCE_KIND_MODEL, target)
    }

    companion object {
        /** 模型资源类别；同一台设备上同一份本地权重只有一个。 */
        const val RESOURCE_KIND_MODEL = "model"

        /** 云端运行时的前缀约定，与 app 层 `AgentRoutingModelPort` 保持一致。 */
        const val CLOUD_RUNTIME_PREFIX = "CLOUD_"
    }
}
