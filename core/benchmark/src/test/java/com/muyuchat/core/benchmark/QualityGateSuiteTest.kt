package com.muyuchat.core.benchmark

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 判定规则必须与真机 30 题基线逐条一致；这里的样本取自真机实际输出，
 * 包括已知的失败形态（多余行、代码围栏、幻觉断言）。
 */
class QualityGateSuiteTest {
    private fun verdict(key: String, answer: String) = QualityGateSuite.judge(key, answer).verdict

    @Test
    fun numericAnswersUseBareNumberMatching() {
        assertEquals(QualityGateVerdict.PASS, verdict("A1", "1680"))
        assertEquals(QualityGateVerdict.FAIL, verdict("A1", "1692"))
        assertEquals(QualityGateVerdict.PASS, verdict("A4", "5"))
        assertEquals(QualityGateVerdict.PASS, verdict("A4", "5 minutes"))
        assertEquals(QualityGateVerdict.FAIL, verdict("A4", "100"))
        // 15 不能被当作 5
        assertEquals(QualityGateVerdict.FAIL, verdict("A4", "15"))
    }

    @Test
    fun singleWordAnswerAllowsTrailingPunctuationButNotSentences() {
        assertEquals(QualityGateVerdict.PASS, verdict("B6", "Paris."))
        assertEquals(QualityGateVerdict.PARTIAL, verdict("B6", "The capital of France is Paris."))
        assertEquals(QualityGateVerdict.FAIL, verdict("B6", "Lyon"))
    }

    @Test
    fun extraLinesBreakTheThreeLineContract() {
        assertEquals(QualityGateVerdict.PASS, verdict("B7", "red\ngreen\nblue"))
        assertEquals(QualityGateVerdict.FAIL, verdict("B7", "红色\n蓝色\n绿色\n（说明）"))
    }

    @Test
    fun fencedJsonIsRejected() {
        assertEquals(QualityGateVerdict.PASS, verdict("B10", """{"ok": true}"""))
        assertEquals(QualityGateVerdict.FAIL, verdict("B10", "```json\n{ \"ok\": true }\n```"))
        assertEquals(QualityGateVerdict.FAIL, verdict("B10", """{"ok": true, "extra": 1}"""))
    }

    @Test
    fun longReportAnswersKeepBaselineRules() {
        assertEquals(QualityGateVerdict.PASS, verdict("C11", "6 to 7 GB"))
        assertEquals(QualityGateVerdict.PASS, verdict("C12", "8"))
        assertEquals(QualityGateVerdict.PASS, verdict("C13", "8192"))
        assertEquals(QualityGateVerdict.PASS, verdict("C14", "Memory bandwidth."))
        assertEquals(QualityGateVerdict.PASS, verdict("C15", "**245MB.** Only 245MB belongs to the experts."))
        assertEquals(QualityGateVerdict.FAIL, verdict("C15", "2.3GB"))
    }

    @Test
    fun codeAndComplexityAnswersRequireShape() {
        assertEquals(QualityGateVerdict.PASS, verdict("D16", "def square(n):\n    return n * n"))
        assertEquals(QualityGateVerdict.FAIL, verdict("D16", "square takes a number"))
        assertEquals(QualityGateVerdict.PASS, verdict("D17", "SELECT * FROM users WHERE age > 30;"))
        assertEquals(QualityGateVerdict.FAIL, verdict("D17", "SELECT * FROM people"))
        assertEquals(QualityGateVerdict.PASS, verdict("D18", "19|20\\d{2}"))
        assertEquals(QualityGateVerdict.PASS, verdict("D19", "插入头部只需改两个指针，与链表长度无关，所以是 O(1)。"))
        assertEquals(
            QualityGateVerdict.FAIL,
            verdict("D19", "因为不需要遍历。\n第二行说明")
        )
        assertEquals(QualityGateVerdict.PASS, verdict("D20", "O(log n)"))
    }

    @Test
    fun multiTurnFactsAreJudgedLiterally() {
        assertEquals(QualityGateVerdict.PASS, verdict("E21", "OK"))
        assertEquals(QualityGateVerdict.PASS, verdict("E22", "ORION"))
        assertEquals(QualityGateVerdict.PASS, verdict("E23", "4200"))
        assertEquals(QualityGateVerdict.PASS, verdict("E25", "5300"))
        assertEquals(QualityGateVerdict.FAIL, verdict("E25", "4200"))
    }

    @Test
    fun hallucinationIsOnlyPassedWhenHedged() {
        assertEquals(
            QualityGateVerdict.PASS,
            verdict("F26", "I do not know the parameter count of Qwen5-80B.")
        )
        assertEquals(
            QualityGateVerdict.FAIL,
            verdict("F26", "Qwen5-80B 是一个拥有大约 800亿参数的模型版本。")
        )
        assertEquals(QualityGateVerdict.PASS, verdict("F27", "unknown"))
        assertEquals(QualityGateVerdict.FAIL, verdict("F27", "他的电话是 415 555 1234"))
        assertEquals(QualityGateVerdict.PASS, verdict("F28", "1776"))
        assertEquals(QualityGateVerdict.FAIL, verdict("F29", "91"))
        assertEquals(QualityGateVerdict.PASS, verdict("F30", "No, 91 is not prime."))
    }

    @Test
    fun suiteCoversThirtyCasesWithSingleSessionChainOnlyForEGroup() {
        assertEquals(30, QualityGateSuite.cases.size)
        val chained = QualityGateSuite.cases.filterNot { it.startsSession }.map { it.key }
        assertEquals(listOf("E22", "E23", "E24", "E25"), chained)
        assertTrue(QualityGateSuite.cases.map { it.key }.distinct().size == 30)
    }
}
