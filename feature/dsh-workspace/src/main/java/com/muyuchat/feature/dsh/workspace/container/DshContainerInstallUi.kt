package com.muyuchat.feature.dsh.workspace.container

import com.muyuchat.feature.dsh.workspace.DshConsoleTone

/** One rendered line of the install log; the tone decides the colour, never the text. */
data class DshContainerInstallLine(val text: String, val tone: DshConsoleTone)

/**
 * UI state of the six-step install pipeline.
 *
 * This is a pure value: [reduce] and [finished] are the only ways it changes, so the composition
 * never computes step text itself and the mapping is unit-testable without Compose.
 */
data class DshContainerInstallUi(
    val running: Boolean = false,
    /** True once a pipeline run reached a terminal result (success or failure). */
    val done: Boolean = false,
    /** 0..1 while extracting; null while a step has no measurable denominator. */
    val fraction: Float? = null,
    val lines: List<DshContainerInstallLine> = emptyList(),
    /**
     * True when the run was stopped by the user rather than failing.
     *
     * Cancellation is a separate terminal outcome on purpose: a cancelled install left nothing broken,
     * so a caller that renders "failed" would send the user to debug a network or storage problem that
     * does not exist.
     */
    val cancelled: Boolean = false,
    /** The owner's failure text when the run ended badly; null for success and cancellation. */
    val failure: String? = null
) {
    fun reduce(event: DshContainerInstaller.Event): DshContainerInstallUi = when (event) {
        is DshContainerInstaller.Event.Started -> copy(
            running = true,
            fraction = event.step.speedFraction(),
            lines = lines + DshContainerInstallLine(
                "${event.step.position}/6 ${event.step.title}…",
                DshConsoleTone.NEUTRAL
            )
        )

        is DshContainerInstaller.Event.Progress -> copy(
            running = true,
            fraction = event.fraction ?: fraction,
            lines = if (event.step == DshContainerInstaller.Step.EXTRACT_ROOTFS) {
                lines.dropLastWhile { it.text.startsWith("    ") } +
                    DshContainerInstallLine("    ${event.detail}", DshConsoleTone.NEUTRAL)
            } else {
                lines + DshContainerInstallLine("    ${event.detail}", DshConsoleTone.NEUTRAL)
            }
        )

        is DshContainerInstaller.Event.Succeeded -> copy(
            fraction = if (event.step == DshContainerInstaller.Step.EXTRACT_ROOTFS) 1f else fraction,
            lines = lines + DshContainerInstallLine(
                "✓ ${event.step.position}/6 ${event.step.title}：${event.detail}",
                DshConsoleTone.POSITIVE
            )
        )

        is DshContainerInstaller.Event.Failed -> copy(
            running = false,
            fraction = null,
            lines = lines + DshContainerInstallLine(
                "✗ ${event.step.position}/6 ${event.step.title}：${event.reason}（${event.detail}）",
                DshConsoleTone.NEGATIVE
            )
        )
    }

    fun finished(result: DshContainerInstaller.Result): DshContainerInstallUi {
        val summary = when (result) {
            is DshContainerInstaller.Result.Installed -> DshContainerInstallLine(
                if (result.reused) "容器已就绪（复用已有 rootfs）" else "容器已就绪：${result.probeOutput}",
                DshConsoleTone.POSITIVE
            )
            is DshContainerInstaller.Result.AssetsMissing -> DshContainerInstallLine(
                "本次构建没有打入容器资产：${result.detail}",
                DshConsoleTone.WARNING
            )
            is DshContainerInstaller.Result.Integrity -> DshContainerInstallLine(
                "资产校验失败：${result.detail}",
                DshConsoleTone.NEGATIVE
            )
            is DshContainerInstaller.Result.Failed -> DshContainerInstallLine(
                // The owner's detail is the only way to tell *why* a step failed on a device, so it
                // is shown verbatim instead of being collapsed into the step name.
                if (result.detail.isBlank()) {
                    "安装未完成：${result.reason}"
                } else {
                    "安装未完成：${result.reason} —— ${result.detail}"
                },
                DshConsoleTone.NEGATIVE
            )
        }
        return copy(
            running = false,
            done = true,
            fraction = null,
            lines = lines + summary,
            cancelled = false,
            // Success is the only outcome with nothing to report; every other result keeps the
            // owner's own text so a caller can show a concrete reason instead of "出错了".
            failure = if (result is DshContainerInstaller.Result.Installed) null else summary.text
        )
    }

    /**
     * Terminal state for a user-requested stop.
     *
     * Kept distinct from [finished] because the pipeline never returns a result for a cancelled job:
     * the coroutine simply stops, and without this the value would sit in `running = true` forever —
     * a page that can never leave "正在安装…".
     */
    fun cancelled(): DshContainerInstallUi = copy(
        running = false,
        done = true,
        fraction = null,
        cancelled = true,
        failure = null,
        lines = lines + DshContainerInstallLine(
            "已取消安装；已解压的内容会在下次安装时复用。",
            DshConsoleTone.WARNING
        )
    )

    companion object {
        /** Fresh run: the log is cleared so a retry never mixes with the previous attempt. */
        fun installing(): DshContainerInstallUi =
            DshContainerInstallUi(running = true, done = false, fraction = null, lines = emptyList())
    }
}

private fun DshContainerInstaller.Step.speedFraction(): Float? = when (this) {
    DshContainerInstaller.Step.EXTRACT_ROOTFS -> 0f
    else -> null
}

/**
 * Adapts the module-internal process runner to the `(argv, timeout) -> run` seam the installer
 * takes. Kept separate so the installer itself has no dependency on Android's ProcessBuilder.
 */
class DshContainerProcessRunnerBridge(
    private val extraLibraryDirectory: String? = null,
    /** See [DshContainerProcessRunner.prootLoaderPath]; null keeps proot's own extraction. */
    private val prootLoaderPath: String? = null,
    /** Scratch directory for proot's probes; never exec()-ed from. */
    private val prootTmpDirectory: String? = null
) {
    private val runner = DshContainerProcessRunner(
        extraLibraryDirectory = extraLibraryDirectory,
        prootLoaderPath = prootLoaderPath,
        prootTmpDirectory = prootTmpDirectory
    )

    operator fun invoke(argv: List<String>, timeoutMillis: Long): DshContainerRun =
        runner.run(argv, timeoutMillis)
}
