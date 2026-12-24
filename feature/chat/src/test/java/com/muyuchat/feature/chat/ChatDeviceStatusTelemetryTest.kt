package com.muyuchat.feature.chat

import com.muyuchat.core.engine.RuntimeStats
import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class ChatDeviceStatusTelemetryTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun busyRequiresValidUnitsAndDenominator() {
        assertEquals(25f, busyPercent("25\t100"))
        assertNull(busyPercent("0 0"))
        assertNull(busyPercent("NaN 2"))
        assertNull(busyPercent("101 100"))
        assertNull(deviceLoad(folder.root))
        folder.newFile("gpubusy").writeText("12 100")
        assertEquals(12f, deviceLoad(folder.root))
        folder.newFile("gpu_busy_percentage").writeText("42 %")
        assertEquals(42f, deviceLoad(folder.root))
    }

    @Test fun missingAndResetAreNotIdle() {
        val window = ActivityWindow()
        assertNull(window.observe(5))
        assertEquals(100f, window.observe(10))
        assertEquals(50f, window.observe(10))
        repeat(10) { window.observe(10) }
        assertEquals(0f, window.observe(10))
        assertNull(window.observe(1))
        assertNull(window.observe(null))
        assertNull(window.observe(99))
    }

    @Test fun cpuUsesDeltasAndProcessIsNormalized() {
        val system = CpuLoad()
        assertNull(system.read("cpu 10 10 10 10"))
        assertEquals(25f, system.read("cpu 15 10 10 25"))
        assertNull(system.read("cpu 1 1 1 1"))
        val process = ProcessCpuLoad()
        assertNull(process.read(0, 0, 4))
        assertEquals(25f, process.read(1000, 1000, 4))
    }

    @Test fun controlNodesCannotHideTheHottestCpuSensor() {
        fun zone(id: Int, name: String, raw: Int) {
            val dir = folder.newFolder("thermal_zone$id")
            dir.resolve("type").writeText(name)
            dir.resolve("temp").writeText(raw.toString())
        }
        zone(0, "socd", 3)
        zone(1, "soc_threshold", 90000)
        zone(2, "soc", 0)
        zone(3, "cpu-0-1-1", 36500)
        zone(4, "cpuss-1-0", 32300)
        zone(5, "cpu-limit", 99000)
        assertEquals(ChatDeviceTemperatureSample(36.5f, "cpu-0-1-1"), readChatDeviceTemperatureSample(folder.root))
        zone(6, "soc-thermal", 35100)
        assertEquals(ChatDeviceTemperatureSample(35.1f, "soc-thermal"), readChatDeviceTemperatureSample(folder.root))
    }

    @Test fun batteryNeverBecomesSoc() {
        val zone = folder.newFolder("thermal_zone1")
        zone.resolve("type").writeText("battery")
        zone.resolve("temp").writeText("35000")
        assertNull(readChatDeviceTemperatureSample(folder.root))
        val rows = ChatUiState().deviceStatusItems(
            temperatureSamples = ChatDeviceTemperatureSamples(null, batteryTemperatureSample(411))
        )
        assertFalse(rows.single { it.key == "temperature" }.known)
        assertEquals(ChatDeviceStatusTone.WARN, rows.single { it.key == "battery" }.tone)
    }

    @Test fun htpSuppressesGenericOffloadButAllowsIndependentGpuWork() {
        val stats = RuntimeStats(loaded = true, backend = "cpu", actualBackend = "gpu",
            gpuOffloadActive = true, gpuOffloadAllocationObserved = true, gpuOffloadExecutionObserved = true,
            htpCompletedBatches = 4)
        fun active(stats: RuntimeStats) = ChatUiState(stats = stats).deviceStatusItems().filter { it.active }.map { it.key }
        assertEquals(listOf("npu"), active(stats))
        assertEquals(listOf("gpu", "npu"), active(stats.copy(gpuCompletedKernels = 9)))
    }

    @Test fun switchingSelectionDoesNotBorrowTheLoadedModelsCounters() {
        val state = ChatUiState(
            selectedModelId = "next",
            localModels = listOf(ChatModelChoice(id = "old", displayName = "old", loaded = true)),
            stats = RuntimeStats(loaded = true, htpCompletedBatches = 40)
        )
        assertFalse(state.hasCurrentDeviceStats())
        assertFalse(state.deviceStatusItems().single { it.key == "npu" }.active)
    }
}
