package com.muyuchat.mca.agent.tools

/**
 * Pure Kotlin classifier for controlled engineering-check outputs (Agent 3.0 C03 / X14).
 *
 * Exit code 0 with zero executed tests (e.g. Gradle NO-SOURCE, pytest collected 0 items, cargo 0
 * tests filtered) MUST NEVER be reported as [CheckExecutionStatus.PASSED].
 */
enum class CheckExecutionStatus {
    PASSED,
    FAILED,
    NO_TESTS_EXECUTED,
    NOT_RUN
}

data class CheckExecutionSummary(
    val status: CheckExecutionStatus,
    val exitCode: Int?,
    val passedCount: Int,
    val failedCount: Int,
    val skippedCount: Int,
    val reason: String
) {
    val canClaimTestsPassed: Boolean
        get() = status == CheckExecutionStatus.PASSED && exitCode == 0 && passedCount > 0 && failedCount == 0
}

object WorkspaceCheckResultParser {

    private val CARGO_RESULT = Regex("""test result:\s*(\w+)\.\s*(\d+)\s*passed;\s*(\d+)\s*failed;\s*(\d+)\s*ignored""")
    private val PYTEST_COUNTS = Regex("""(?:(\d+)\s+passed)?[, ]*(?:(\d+)\s+failed)?[, ]*(?:(\d+)\s+skipped)?""")
    private val PYTEST_COLLECTED_ZERO = Regex("""collected\s+0\s+items|no tests ran""", RegexOption.IGNORE_CASE)
    private val GRADLE_COUNTS = Regex("""(\d+)\s+tests?\s+completed(?:,\s*(\d+)\s+failed)?(?:,\s*(\d+)\s+skipped)?""")
    private val NO_SOURCE_OR_ZERO = Regex("""NO-SOURCE|0\s+tests?\s+run|0\s+tests?\s+passed|ran\s+0\s+tests""", RegexOption.IGNORE_CASE)

    fun classify(exitCode: Int?, stdout: String, stderr: String = ""): CheckExecutionSummary {
        if (exitCode == null) {
            return CheckExecutionSummary(
                status = CheckExecutionStatus.NOT_RUN,
                exitCode = null,
                passedCount = 0,
                failedCount = 0,
                skippedCount = 0,
                reason = "check_not_executed"
            )
        }
        val combined = "$stdout\n$stderr"
        if (exitCode != 0) {
            return CheckExecutionSummary(
                status = CheckExecutionStatus.FAILED,
                exitCode = exitCode,
                passedCount = 0,
                failedCount = 1,
                skippedCount = 0,
                reason = "non_zero_exit:$exitCode"
            )
        }
        CARGO_RESULT.find(combined)?.let { m ->
            val passed = m.groupValues[2].toIntOrNull() ?: 0
            val failed = m.groupValues[3].toIntOrNull() ?: 0
            val skipped = m.groupValues[4].toIntOrNull() ?: 0
            return when {
                failed > 0 -> CheckExecutionSummary(CheckExecutionStatus.FAILED, exitCode, passed, failed, skipped, "cargo_failed")
                passed == 0 -> CheckExecutionSummary(CheckExecutionStatus.NO_TESTS_EXECUTED, exitCode, 0, 0, skipped, "cargo_zero_tests_executed")
                else -> CheckExecutionSummary(CheckExecutionStatus.PASSED, exitCode, passed, 0, skipped, "cargo_passed")
            }
        }
        GRADLE_COUNTS.find(combined)?.let { m ->
            val completed = m.groupValues[1].toIntOrNull() ?: 0
            val failed = m.groupValues[2].toIntOrNull() ?: 0
            val skipped = m.groupValues[3].toIntOrNull() ?: 0
            val passed = (completed - failed - skipped).coerceAtLeast(0)
            return when {
                failed > 0 -> CheckExecutionSummary(CheckExecutionStatus.FAILED, exitCode, passed, failed, skipped, "gradle_failed")
                passed == 0 -> CheckExecutionSummary(CheckExecutionStatus.NO_TESTS_EXECUTED, exitCode, 0, 0, skipped, "gradle_zero_tests_executed")
                else -> CheckExecutionSummary(CheckExecutionStatus.PASSED, exitCode, passed, 0, skipped, "gradle_passed")
            }
        }
        if (PYTEST_COLLECTED_ZERO.containsMatchIn(combined) || NO_SOURCE_OR_ZERO.containsMatchIn(combined)) {
            return CheckExecutionSummary(
                status = CheckExecutionStatus.NO_TESTS_EXECUTED,
                exitCode = exitCode,
                passedCount = 0,
                failedCount = 0,
                skippedCount = 0,
                reason = "zero_tests_executed"
            )
        }
        PYTEST_COUNTS.findAll(combined).firstOrNull { it.groupValues[1].isNotEmpty() || it.groupValues[2].isNotEmpty() }?.let { m ->
            val passed = m.groupValues[1].toIntOrNull() ?: 0
            val failed = m.groupValues[2].toIntOrNull() ?: 0
            val skipped = m.groupValues[3].toIntOrNull() ?: 0
            return when {
                failed > 0 -> CheckExecutionSummary(CheckExecutionStatus.FAILED, exitCode, passed, failed, skipped, "pytest_failed")
                passed == 0 -> CheckExecutionSummary(CheckExecutionStatus.NO_TESTS_EXECUTED, exitCode, 0, 0, skipped, "pytest_zero_tests_executed")
                else -> CheckExecutionSummary(CheckExecutionStatus.PASSED, exitCode, passed, 0, skipped, "pytest_passed")
            }
        }
        return CheckExecutionSummary(
            status = CheckExecutionStatus.NO_TESTS_EXECUTED,
            exitCode = exitCode,
            passedCount = 0,
            failedCount = 0,
            skippedCount = 0,
            reason = "no_test_execution_evidence"
        )
    }

    /** Rejects applying a proposal prepared under a different workspace (Agent 3.0 X15). */
    fun validateWorkspaceBinding(proposalWorkspaceId: String, activeWorkspaceId: String): Boolean =
        proposalWorkspaceId.isNotBlank() && proposalWorkspaceId == activeWorkspaceId
}
