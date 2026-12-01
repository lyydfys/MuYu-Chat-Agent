package com.muyuchat.feature.chat

import androidx.annotation.StringRes
import com.muyuchat.core.engine.RuntimeStats
import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 设备状态面板纯投影的契约。
 *
 * 每一行的 label / value / detail 是「资源 id + 参数」，温度分档是 [TemperatureBand] 枚举，所以
 * 下面断言的是资源 id、参数和档位，而不是某一种语言的成品句子：英文界面下同样成立，改文案也不会
 * 让契约变红，改阈值或改证据顺序才会。
 */
class ChatDeviceStatusTest {
    /** 资源片段：投影只给 id 与参数，措辞在资源里。 */
    private fun res(@StringRes resId: Int, vararg args: ChatDeviceStatusText): ChatDeviceStatusText =
        ChatDeviceStatusText.Res(resId, args.toList())

    /** 不需要翻译的数据：读数、后端 id、层数。 */
    private fun data(value: String): ChatDeviceStatusText = ChatDeviceStatusText.Data(value)

    /** 「实际：…」这一族证据片段，必须排在证据行最前面。 */
    private val actualExecutionResIds = setOf(
        R.string.chat_device_status_actual_cloud,
        R.string.chat_device_status_actual_native_proof,
        R.string.chat_device_status_actual_unconfirmed_execution,
        R.string.chat_device_status_actual_unconfirmed,
        R.string.chat_device_status_actual_cpu_native_proof
    )

    /** 「支持：…」这一族探测结论，必须排在执行证据之后。 */
    private val supportResIds = setOf(
        R.string.chat_device_status_support_available,
        R.string.chat_device_status_support_unavailable,
        R.string.chat_device_status_support_unknown
    )

    @Test
    fun exposesFiveStableRowsWhenRuntimeHasNoEvidence() {
        val rows = ChatUiState().deviceStatusItems()

        assertEquals(listOf("cpu", "gpu", "npu", "memory", "temperature"), rows.map { it.key })
        // 断言的是「用了哪条资源」，不是某一种语言的措辞：换成英文界面这些行同样成立。
        assertEquals(res(R.string.chat_device_status_value_online), rows.first { it.key == "cpu" }.value)
        assertEquals(res(R.string.chat_device_status_value_pending), rows.first { it.key == "gpu" }.value)
        assertEquals(res(R.string.chat_device_status_value_idle), rows.first { it.key == "npu" }.value)
        assertEquals(res(R.string.chat_device_status_value_pending), rows.first { it.key == "memory" }.value)
        assertEquals(
            res(R.string.chat_device_status_value_unavailable),
            rows.first { it.key == "temperature" }.value
        )
        assertFalse(rows.first { it.key == "gpu" }.active)
        assertFalse(rows.first { it.key == "temperature" }.known)
    }

    @Test
    fun verifiedGpuDoesNotClaimNpuWithoutNativeEvidence() {
        val stats = RuntimeStats(
            loaded = true,
            backend = "qnn_htp",
            gpuOffloadSupported = true,
            gpuOffloadActive = true,
            gpuOffloadAllocationObserved = true,
            gpuOffloadExecutionObserved = true,
            gpuOffloadLayers = 18,
            gpuOffloadLayersKnown = true,
            totalMemKb = 8L * 1024 * 1024,
            availMemKb = 2L * 1024 * 1024
        )

        val rows = ChatUiState(stats = stats).deviceStatusItems()
        val gpu = rows.first { it.key == "gpu" }
        val memory = rows.first { it.key == "memory" }

        assertEquals(res(R.string.chat_device_status_value_running), gpu.value)
        // 层数不是文案，但必须带着真实数字出现在证据行里。
        assertTrue(
            "the verified layer count must stay in the evidence line: ${gpu.detail}",
            gpu.detail.contains(
                res(R.string.chat_device_status_gpu_layers_verified, data("18"))
            )
        )
        assertEquals(res(R.string.chat_device_status_value_idle), rows.first { it.key == "npu" }.value)
        assertEquals(data("6.0 GB / 8.0 GB"), memory.value)
        assertEquals(
            listOf(res(R.string.chat_device_status_memory_available, data("2.0 GB"))),
            memory.detail
        )
    }

    @Test
    fun selectedLiteRtNpuIsNotPresentedAsRunningBeforeNativeProof() {
        val state = ChatUiState(
            selectedModelId = "litert",
            generationParams = com.muyuchat.core.engine.GenerationParams(
                advancedJson = "{\"backend\":\"npu\"}"
            ),
            localModels = listOf(
                ChatModelChoice(
                    id = "litert",
                    displayName = "LiteRT-LM",
                    selectedBackendId = "npu"
                )
            ),
            stats = RuntimeStats(
                loaded = true,
                backend = "litert_lm",
                requestedBackend = "npu",
                actualBackend = null,
                backendExecutionEvidence = "sdk_backend_telemetry_unavailable"
            )
        )

        val npu = state.deviceStatusItems().first { it.key == "npu" }

        assertEquals(res(R.string.chat_device_status_value_selected), npu.value)
        assertFalse(npu.active)
        assertTrue(npu.detail.contains(res(R.string.chat_device_status_actual_unconfirmed)))
    }

    @Test
    fun explicitNativeNpuExecutionEvidenceIsPresentedAsRunning() {
        val npu = ChatUiState(
            selectedModelId = "qnn",
            localModels = listOf(
                ChatModelChoice(
                    id = "qnn",
                    displayName = "QAIRT",
                    selectedBackendId = "npu"
                )
            ),
            stats = RuntimeStats(
                loaded = true,
                backend = "qairt",
                requestedBackend = "npu",
                actualBackend = "htp",
                backendExecutionObserved = true,
                npuExecutionObserved = true,
                backendExecutionEvidence = "worker_execution_metadata"
            )
        ).deviceStatusItems().first { it.key == "npu" }

        assertEquals(res(R.string.chat_device_status_value_running), npu.value)
        assertTrue(npu.active)
        // 原生证据片段必须点名真正执行的后端（htp），而不是只写一句「有证据」。
        assertTrue(
            npu.detail.contains(
                res(R.string.chat_device_status_actual_native_proof, data("htp"))
            )
        )
    }

    @Test
    fun cloudSelectionDoesNotClaimLocalAccelerators() {
        val rows = ChatUiState(
            selectedModelIsCloud = true,
            stats = RuntimeStats(
                loaded = true,
                backend = "gpu",
                gpuOffloadSupported = true,
                totalMemKb = 1024L * 1024,
                availMemKb = 512L * 1024
            )
        ).deviceStatusItems()

        assertEquals(res(R.string.chat_device_status_value_idle), rows.first { it.key == "gpu" }.value)
        assertEquals(res(R.string.chat_device_status_value_idle), rows.first { it.key == "npu" }.value)
        assertFalse(rows.first { it.key == "gpu" }.active)
        assertFalse(rows.first { it.key == "npu" }.active)
        assertTrue(
            rows.first { it.key == "gpu" }.detail.contains(
                res(R.string.chat_device_status_actual_cloud)
            )
        )
    }

    @Test
    fun temperatureEvidenceIsDisplayedAndHighTemperatureIsMarkedActive() {
        val row = ChatUiState().deviceStatusItems(
            temperatureSample = ChatDeviceTemperatureSample(42.5f, "cpu-thermal")
        ).first { it.key == "temperature" }
        assertEquals(data("42.5°C"), row.value)
        // 传感器名是数据、分档标签是资源；整句由界面解析，这里钉住模板、参数和档位。
        assertEquals(
            listOf(
                res(
                    R.string.chat_device_status_temperature_detail,
                    data("cpu-thermal"),
                    res(TemperatureBand.NORMAL.labelRes)
                )
            ),
            row.detail
        )
        assertTrue(row.known)
        assertFalse(row.active)
        assertEquals(ChatDeviceStatusTone.NEUTRAL, row.tone)

        val hot = ChatUiState().deviceStatusItems(
            temperatureSample = ChatDeviceTemperatureSample(45f, "soc")
        ).first { it.key == "temperature" }
        assertTrue(hot.active)
        assertEquals(ChatDeviceStatusTone.WARN, hot.tone)
        assertEquals(
            listOf(
                res(
                    R.string.chat_device_status_temperature_detail,
                    data("soc"),
                    res(TemperatureBand.WARM.labelRes)
                )
            ),
            hot.detail
        )
    }

    @Test
    fun freshSystemMemoryReplacesStaleRuntimeMemoryAndClampsAvailableBytes() {
        val state = ChatUiState(stats = RuntimeStats(
            totalMemKb = 8L * 1024 * 1024,
            availMemKb = 2L * 1024 * 1024
        ))
        val current = state.deviceStatusItems(ChatDeviceMemorySample(
            totalKb = 12L * 1024 * 1024,
            availableKb = 5L * 1024 * 1024,
            lowMemory = false
        )).first { it.key == "memory" }

        assertEquals(data("7.0 GB / 12.0 GB"), current.value)
        assertEquals(
            listOf(res(R.string.chat_device_status_memory_available, data("5.0 GB"))),
            current.detail
        )
        assertEquals(0f, memoryUsedFraction(12, 20)!!, 0.001f)
        assertEquals(1f, memoryUsedFraction(12, -3)!!, 0.001f)
    }

    @Test
    fun absoluteBallPresetsSurviveEveryHostSizeWithoutADeadZone() {
        // The old screen-fraction model clamped the first eighth of its range to a constant
        // 18dp on a 360dp phone, so dragging produced no visible change.  An absolute preset
        // must resolve to the same size on every host that can hold it.
        FloatingDeviceStatusSize.entries.forEach { preset ->
            assertEquals(preset.dp, floatingDeviceStatusBallSize(preset.dp, 360f).value, 0.001f)
            assertEquals(preset.dp, floatingDeviceStatusBallSize(preset.dp, 412f).value, 0.001f)
            assertEquals(preset.dp, floatingDeviceStatusBallSize(preset.dp, 448f).value, 0.001f)
        }
        // Neighbouring presets are far enough apart that no step is a visual no-op.
        FloatingDeviceStatusSize.entries.map { it.dp }.zipWithNext().forEach { (small, large) ->
            assertTrue("$small -> $large must be a visible step", large - small >= 8f)
        }
    }

    @Test
    fun ballShrinksOnlyWhenTheHostCannotHoldTheChosenPreset() {
        assertEquals(28f, floatingDeviceStatusBallSize(28f, 320f).value, 0.001f)
        assertEquals(36f, floatingDeviceStatusBallSize(36f, 320f).value, 0.001f)
        assertEquals(44f, floatingDeviceStatusBallSize(44f, 320f).value, 0.001f)
        // 320dp * 0.16 = 51.2dp, so only the largest preset is trimmed on a tiny host.
        assertTrue(floatingDeviceStatusBallSize(52f, 320f).value <= 51.2f)
        // A degenerate host still yields a usable ball rather than a zero-sized one.
        assertTrue(floatingDeviceStatusBallSize(44f, 0f).value >= 16f)
    }

    @Test
    fun ballContentTiersProgressWithThePresetInsteadOfJumpingMidRange() {
        assertEquals(FloatingDeviceStatusBallTier.COMPACT, floatingDeviceStatusBallTier(28f))
        assertEquals(FloatingDeviceStatusBallTier.COMPACT, floatingDeviceStatusBallTier(36f))
        assertEquals(FloatingDeviceStatusBallTier.STANDARD, floatingDeviceStatusBallTier(44f))
        assertEquals(FloatingDeviceStatusBallTier.FULL, floatingDeviceStatusBallTier(52f))
    }

    @Test
    fun compactMemoryLabelFitsTheSmallPresets() {
        assertEquals("4.7G", compactMemoryLabel("4.7 GB"))
        assertEquals("512M", compactMemoryLabel("512 MB"))
        assertEquals("--", compactMemoryLabel("--"))
    }

    @Test
    fun ringStrokeScalesWithTheBall() {
        assertEquals(2.5f, floatingDeviceStatusRingStrokeDp(28f), 0.001f)
        assertEquals(3.74f, floatingDeviceStatusRingStrokeDp(44f), 0.001f)
        assertEquals(4.42f, floatingDeviceStatusRingStrokeDp(52f), 0.001f)
        assertTrue(floatingDeviceStatusRingStrokeDp(52f) > floatingDeviceStatusRingStrokeDp(28f))
    }

    @Test
    fun storedSizeResolvesToTheNearestPreset() {
        assertEquals(FloatingDeviceStatusSize.LARGE, FloatingDeviceStatusSize.nearest(44f))
        assertEquals(FloatingDeviceStatusSize.SMALL, FloatingDeviceStatusSize.nearest(10f))
        assertEquals(FloatingDeviceStatusSize.EXTRA_LARGE, FloatingDeviceStatusSize.nearest(999f))
    }

    @Test
    fun unprovenAcceleratorsAreTonedUnknownRatherThanHealthy() {
        // No probe and no execution proof: the tone has to say "not known", not "fine".
        val rows = ChatUiState().deviceStatusItems()
        assertEquals(ChatDeviceStatusTone.UNKNOWN, rows.first { it.key == "gpu" }.tone)
        assertEquals(ChatDeviceStatusTone.UNKNOWN, rows.first { it.key == "npu" }.tone)
        assertEquals(ChatDeviceStatusTone.UNKNOWN, rows.first { it.key == "memory" }.tone)
        assertEquals(ChatDeviceStatusTone.UNKNOWN, rows.first { it.key == "temperature" }.tone)
        // CPU has no probe to miss, so it reports the weaker but honest neutral tone.
        assertEquals(ChatDeviceStatusTone.NEUTRAL, rows.first { it.key == "cpu" }.tone)
    }

    @Test
    fun verifiedExecutionIsTonedActiveAndConfiguredOnlyStaysNeutral() {
        val running = ChatUiState(
            selectedModelId = "qnn",
            localModels = listOf(
                ChatModelChoice(id = "qnn", displayName = "QAIRT", selectedBackendId = "npu")
            ),
            stats = RuntimeStats(
                loaded = true,
                backend = "qairt",
                requestedBackend = "npu",
                actualBackend = "htp",
                backendExecutionObserved = true,
                npuExecutionObserved = true
            )
        ).deviceStatusItems().first { it.key == "npu" }
        assertEquals(ChatDeviceStatusTone.ACTIVE, running.tone)

        val configured = ChatUiState(
            selectedModelId = "litert",
            generationParams = com.muyuchat.core.engine.GenerationParams(
                advancedJson = "{\"backend\":\"npu\"}"
            ),
            localModels = listOf(
                ChatModelChoice(id = "litert", displayName = "LiteRT-LM", selectedBackendId = "npu")
            ),
            stats = RuntimeStats(
                loaded = true,
                backend = "litert_lm",
                requestedBackend = "npu",
                actualBackend = null
            )
        ).deviceStatusItems().first { it.key == "npu" }
        assertEquals(res(R.string.chat_device_status_value_selected), configured.value)
        assertFalse(configured.active)
        // A configured delegate must not be painted like a running one.
        assertEquals(ChatDeviceStatusTone.NEUTRAL, configured.tone)
    }

    @Test
    fun proofIsTheFirstFragmentOfTheEvidenceLineSoTruncationCannotHideIt() {
        val npu = ChatUiState(
            selectedModelId = "litert",
            generationParams = com.muyuchat.core.engine.GenerationParams(
                advancedJson = "{\"backend\":\"npu\"}"
            ),
            localModels = listOf(
                ChatModelChoice(id = "litert", displayName = "LiteRT-LM", selectedBackendId = "npu")
            ),
            stats = RuntimeStats(
                loaded = true,
                backend = "litert_lm",
                requestedBackend = "npu",
                actualBackend = null
            )
        ).deviceStatusItems().first { it.key == "npu" }
        // 证据行是片段列表，顺序就是显示顺序：proof 必须是第一段，支持/已选排在它后面。
        val proof = npu.detail.first() as ChatDeviceStatusText.Res
        assertTrue(
            "the execution proof must be the first fragment: ${npu.detail}",
            proof.resId in actualExecutionResIds
        )
        val support = npu.detail[1] as ChatDeviceStatusText.Res
        assertTrue(
            "support must follow the execution proof: ${npu.detail}",
            support.resId in supportResIds
        )
    }

    @Test
    fun cpuRowCarriesAProofStatementLikeTheOtherAccelerators() {
        val cpu = ChatUiState(
            stats = RuntimeStats(loaded = true, backend = "mnn_cpu")
        ).deviceStatusItems().first { it.key == "cpu" }
        assertEquals(res(R.string.chat_device_status_value_running), cpu.value)
        assertEquals(
            listOf(
                res(R.string.chat_device_status_actual_cpu_native_proof),
                res(R.string.chat_device_status_support_available)
            ),
            cpu.detail
        )
        assertEquals(ChatDeviceStatusTone.ACTIVE, cpu.tone)
    }

    @Test
    fun temperatureToneEscalatesAcrossTheBands() {
        assertEquals(ChatDeviceStatusTone.NEUTRAL, chatTemperatureTone(41.1f))
        assertEquals(ChatDeviceStatusTone.WARN, chatTemperatureTone(54.8f))
        assertEquals(ChatDeviceStatusTone.CRITICAL, chatTemperatureTone(74.9f))
        // 分档是枚举：断言档位而不是某一种语言的标签。改文案不会让这条变红，改阈值会。
        assertEquals(TemperatureBand.NORMAL, chatTemperatureBand(41.1f))
        assertEquals(TemperatureBand.WARM, chatTemperatureBand(54.8f))
        assertEquals(TemperatureBand.HOT, chatTemperatureBand(74.9f))
        // 阈值边界必须与 tone 完全一致，否则同一读数会一边「正常」一边告警。
        assertEquals(TemperatureBand.NORMAL, chatTemperatureBand(44.9f))
        assertEquals(TemperatureBand.WARM, chatTemperatureBand(45f))
        assertEquals(TemperatureBand.WARM, chatTemperatureBand(64.9f))
        assertEquals(TemperatureBand.HOT, chatTemperatureBand(65f))
        // 三个档位必须各有一条标签资源；复制粘贴同一个 id 会让三档显示同一句话。
        assertEquals(3, TemperatureBand.entries.map { it.labelRes }.toSet().size)
    }

    @Test
    fun floatingStatusDragIsClampedToItsAvailableArea() {
        assertEquals(1f, moveFloatingDeviceStatusFraction(0.8f, 50f, 100f), 0.001f)
        assertEquals(0f, moveFloatingDeviceStatusFraction(0.2f, -50f, 100f), 0.001f)
        assertEquals(0f, moveFloatingDeviceStatusFraction(0.8f, 50f, 0f), 0.001f)
    }

    @Test
    fun temperatureReaderUsesAnyReadableZoneAndConvertsMilliCelsius() {
        val root = Files.createTempDirectory("mca-thermal").toFile()
        try {
            val preferred = File(root, "thermal_zone9").apply { mkdirs() }
            File(preferred, "type").writeText("cpu-thermal")
            File(preferred, "temp").writeText("42000")
            val ignored = File(root, "thermal_zone0").apply { mkdirs() }
            File(ignored, "type").writeText("invalid")
            File(ignored, "temp").writeText("not-a-number")

            val sample = readChatDeviceTemperatureSample(root)

            assertTrue(sample != null)
            assertEquals(42f, sample!!.celsius, 0.001f)
            assertEquals("cpu-thermal", sample.source)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun temperatureReaderRejectsOutOfRangeOrMissingThermalData() {
        val root = Files.createTempDirectory("mca-thermal-invalid").toFile()
        try {
            val invalid = File(root, "thermal_zone7").apply { mkdirs() }
            File(invalid, "type").writeText("soc")
            File(invalid, "temp").writeText("200000")
            assertEquals(null, readChatDeviceTemperatureSample(root))
            assertEquals(null, readChatDeviceTemperatureSample(File(root, "does-not-exist")))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun batteryTemperatureFallbackConvertsTenthsCelsiusAndRejectsInvalidValues() {
        val sample = batteryTemperatureSample(386)
        assertEquals(38.6f, sample!!.celsius, 0.001f)
        assertEquals("battery", sample.source)
        assertEquals(null, batteryTemperatureSample(Int.MIN_VALUE))
        assertEquals(null, batteryTemperatureSample(1500))
    }
}
