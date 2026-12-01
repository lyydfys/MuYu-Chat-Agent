package com.muyuchat.mca

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 生图输入引用的准入前可用性判定。
 *
 * 目标：缺失/不可读的输入图在入队前被拦下并给出可操作原因（重新选图），而不是让任务失败后再以
 * 同一条失效引用重试，形成“必须新开聊天”的死循环。纯函数接收可读性探针，测试不需要 Context。
 */
class GenerationImageInputAvailabilityTest {

    @Test
    fun `missing unreadable inputs are reported per role and blank roles are ignored`() {
        val missing = missingGenerationImageInputRoles(
            references = listOf(
                GenerationInputReference(GenerationInputAssetRole.INPUT, "file:///images/gone.png"),
                GenerationInputReference(GenerationInputAssetRole.MASK, null),
                GenerationInputReference(GenerationInputAssetRole.CONTROL, "content://provider/control"),
                GenerationInputReference(GenerationInputAssetRole.INPUT, "   "),
            ),
            isReadable = { reference -> reference == "content://provider/control" },
        )
        assertEquals(listOf(GenerationInputAssetRole.INPUT), missing)
    }

    @Test
    fun `all readable inputs pass`() {
        val missing = missingGenerationImageInputRoles(
            references = listOf(
                GenerationInputReference(GenerationInputAssetRole.INPUT, "file:///images/input.png"),
                GenerationInputReference(GenerationInputAssetRole.CONTROL, "content://provider/control"),
            ),
            isReadable = { true },
        )
        assertTrue(missing.isEmpty())
    }

    @Test
    fun `message names every stale role and the next action`() {
        assertNull(generationImageInputMissingMessage(emptyList()))
        // 提示是「资源 id + 角色列表」的结构化结果：判据钉在资源 id 与角色枚举上，不再依赖
        // 某一种语言的句子，英文界面下同样成立。
        val message = generationImageInputMissingMessage(
            listOf(GenerationInputAssetRole.INPUT, GenerationInputAssetRole.MASK),
        )!!
        assertEquals(R.string.generation_image_input_availability_missing, message.messageRes)
        assertEquals(
            listOf(GenerationInputAssetRole.INPUT, GenerationInputAssetRole.MASK),
            message.roles,
        )
        // 三个角色各有独立文案：共用一条会让提示分不清是哪张输入图失效。
        assertEquals(
            listOf(
                R.string.generation_image_input_availability_role_input,
                R.string.generation_image_input_availability_role_mask,
                R.string.generation_image_input_availability_role_control,
            ),
            GenerationInputAssetRole.values().map { it.fieldLabelRes },
        )
    }
}
