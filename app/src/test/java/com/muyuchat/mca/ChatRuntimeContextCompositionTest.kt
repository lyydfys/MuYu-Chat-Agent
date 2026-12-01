package com.muyuchat.mca

import org.junit.Assert.assertEquals
import org.junit.Test

class ChatRuntimeContextCompositionTest {

    @Test
    fun authorNoteEntriesSurroundTheLongTermMemoryBlock() {
        val plan = ChatRuntimeContextPlan(
            runtimeSystemContext = "通用世界书",
            beforeAuthorNoteContext = "作者注前",
            afterAuthorNoteContext = "作者注后"
        )

        val context = buildRuntimeSystemContext(
            plan = plan,
            characterMemory = "长期记忆",
            webSearch = "搜索证据",
            toolInstruction = "工具说明"
        )

        assertEquals(
            "作者注前\n\n通用世界书\n\n长期记忆\n\n作者注后\n\n搜索证据\n\n工具说明",
            context
        )
    }

    @Test
    fun blankPartsAreDroppedAndExactDuplicatesAreSentOnce() {
        val plan = ChatRuntimeContextPlan(
            runtimeSystemContext = "同一段",
            beforeAuthorNoteContext = "同一段",
            afterAuthorNoteContext = ""
        )

        assertEquals(
            "同一段\n\n长期记忆",
            buildRuntimeSystemContext(plan, characterMemory = "长期记忆")
        )
    }
}
