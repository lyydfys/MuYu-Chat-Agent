package com.muyuchat.mca.priv

import com.muyuchat.core.dsh.android.DshAndroidActionLimits

/**
 * 内置通道的「shell 传输」适配器。
 *
 * 上层传的是整条命令字符串，这里拆成 argv（[SimpleShellCommandParser]）后交给内置通道执行；
 * 含 shell 元字符的命令直接以失败返回，而不是偷偷降级成 `sh -c`。
 *
 * 用函数注入执行器而不是直接持有 socket：单测可以在 JVM 上覆盖「命令拆分 → 结果映射」这条链路。
 */
internal class EmbeddedPrivShellTransport(
    private val executeArgv: suspend (List<String>) -> PrivExecOutcome,
    private val stdoutLimit: Int = DshAndroidActionLimits.MAX_SHELL_STDOUT_CHARS,
    private val stderrLimit: Int = DshAndroidActionLimits.MAX_SHELL_STDERR_CHARS
) {

    data class Outcome(
        val exitCode: Int,
        val stdout: String,
        val stderr: String,
        val stdoutTruncated: Boolean,
        val stderrTruncated: Boolean,
        val failureReason: String?
    ) {
        val ok: Boolean get() = failureReason == null && exitCode == 0
    }

    suspend fun run(command: String): Outcome {
        val argv = SimpleShellCommandParser.split(command)
            ?: return Outcome(
                exitCode = -1, stdout = "", stderr = "",
                stdoutTruncated = false, stderrTruncated = false,
                failureReason = "UNSUPPORTED_SHELL_SYNTAX"
            )
        return when (val outcome = executeArgv(argv)) {
            is PrivExecOutcome.Ok -> Outcome(
                exitCode = outcome.code,
                stdout = outcome.stdout.take(stdoutLimit),
                stderr = outcome.stderr.take(stderrLimit),
                stdoutTruncated = outcome.stdout.length > stdoutLimit,
                stderrTruncated = outcome.stderr.length > stderrLimit,
                failureReason = null
            )
            is PrivExecOutcome.Unavailable -> Outcome(
                exitCode = -1, stdout = "", stderr = "",
                stdoutTruncated = false, stderrTruncated = false,
                failureReason = outcome.reason
            )
            is PrivExecOutcome.Rejected -> Outcome(
                exitCode = -1, stdout = "", stderr = "",
                stdoutTruncated = false, stderrTruncated = false,
                failureReason = outcome.reason
            )
        }
    }
}