package com.muyuchat.mca.agent.projection

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * `AgentStepTitle` 的 token 口径。
 *
 * 这一层只回答"这是哪一类动作"，不产出任何用户可见文案——位置在 app 的 suspend 数据层里，
 * 拿不到 `Context`。所以这里钉三件事：已知工具给具体 token、未知工具给家族 token、
 * 连家族都不认识时**刻意**暴露原始 key（便于诊断，好过编一个动作）。
 */
class AgentStepTitleTest {

    @Test
    fun `known tools map to their concrete tokens`() {
        assertEquals("read_text", AgentStepTitle.of("workspace.read_text", "TOOL"))
        assertEquals("launch_app", AgentStepTitle.of("device.launch", "TOOL"))
        assertEquals("exec_command", AgentStepTitle.of("terminal.exec", "TOOL"))
    }

    @Test
    fun `an unregistered tool of a known family falls back to the family token`() {
        // 明天新增 device.foo 时没人会记得改映射表；至少要说清"在操作手机"，而不是显示裸 key。
        assertEquals("family:device", AgentStepTitle.of("device.foo", "TOOL"))
        assertEquals("family:workspace", AgentStepTitle.of("workspace.unknown_op", "TOOL"))
    }

    @Test
    fun `an unknown family exposes the raw key on purpose`() {
        // 连家族都不认识：暴露原始 key 是刻意的，因为编一个动作等于伪造信息。
        assertEquals("raw:weird.namespace", AgentStepTitle.of("weird.namespace", "TOOL"))
    }

    @Test
    fun `no tool key falls back to the step kind`() {
        assertEquals("kind:model", AgentStepTitle.of(null, "MODEL"))
        assertEquals("kind:user_question", AgentStepTitle.of("  ", "USER_QUESTION"))
        assertEquals("kind:approval", AgentStepTitle.of("", "APPROVAL"))
        assertEquals("kind:other", AgentStepTitle.of(null, "SOMETHING_NEW"))
    }

    @Test
    fun `tokens carry no user-facing copy`() {
        // 结构性断言：这一层不得再出现中文字面量（曾经的回归点）。
        listOf("读取文件", "启动应用", "执行命令", "思考中").forEach { copy ->
            assertFalse(
                "step title tokens must not carry copy '$copy'",
                AgentStepTitle.of("workspace.read_text", "TOOL") == copy
            )
        }
    }

    @Test
    fun `a step without a tool key still gets a kind token`() {
        // 真机实测（2026-11-12）：轨迹详情里出现 `model.attempt_started` 与 `run.terminal`
        // 这类原始事件码，因为 loader 当时写的是 `toolKey?.let { ... }.orEmpty()`，
        // 没有 toolKey 就直接给了空串，绕过了这里的种类兜底。
        assertEquals("kind:model", AgentStepTitle.of(null, "model.attempt_started"))
        assertEquals("kind:model", AgentStepTitle.of(null, "model.attempt_settled"))
        assertEquals("kind:run", AgentStepTitle.of(null, "run.terminal"))
        // 空串与纯空白同样应当兜底，而不是变成空标题。
        assertEquals("kind:model", AgentStepTitle.of("", "model.attempt_started"))
        assertEquals("kind:model", AgentStepTitle.of("   ", "model.attempt_started"))
    }
}
