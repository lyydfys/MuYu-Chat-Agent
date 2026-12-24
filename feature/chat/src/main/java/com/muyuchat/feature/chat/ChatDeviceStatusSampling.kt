package com.muyuchat.feature.chat

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.app.ActivityManager
import android.os.BatteryManager
import java.io.File

internal fun moveFloatingDeviceStatusFraction(current: Float, deltaPx: Float, travelPx: Float): Float =
    if (travelPx > 0f && travelPx.isFinite()) {
        (current.coerceIn(0f, 1f) + deltaPx / travelPx).coerceIn(0f, 1f)
    } else {
        0f
    }

internal fun Context.readChatDeviceMemorySample(): ChatDeviceMemorySample? = runCatching {
    val manager = getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager ?: return@runCatching null
    val info = ActivityManager.MemoryInfo()
    manager.getMemoryInfo(info)
    if (info.totalMem <= 0L) null else ChatDeviceMemorySample(
        totalKb = info.totalMem / 1024L,
        availableKb = info.availMem / 1024L,
        lowMemory = info.lowMemory
    )
}.getOrNull()

private fun File.sampleLine(): String? = try {
    bufferedReader().use { it.readLine()?.trim() }
} catch (_: java.io.IOException) {
    null
} catch (_: SecurityException) {
    null
}

// "socd" and state-of-charge thresholds are control values, not die temperatures.
private val dieSensor = Regex("""(?:soc|soc[._-]?(?:thermal|therm|temp|die)|tsens[._-]?tz)(?:[._-]?\d++)*""")
private val cpuSensor = Regex("""(?:cpu(?:ss)?|apc|cluster|big|little)(?:[._-]?(?:thermal|therm|temp|core|cluster|silver|gold|prime|\d++))*""")

internal fun readChatDeviceTemperatureSample(
    thermalRoot: File = File("/sys/class/thermal")
): ChatDeviceTemperatureSample? {
    val zones = try {
        thermalRoot.listFiles()
    } catch (_: SecurityException) {
        null
    } ?: return null
    return zones.asSequence().filter { it.name.startsWith("thermal_zone") }.mapNotNull { zone ->
        val type = zone.resolve("type").sampleLine() ?: return@mapNotNull null
        val name = type.lowercase()
        if (listOf("batt", "pmic", "skin", "charger", "usb", "limit", "trip").any(name::contains))
            return@mapNotNull null
        val rank = when {
            dieSensor.matches(name) && !name.startsWith("tsens") -> 0
            cpuSensor.matches(name) -> 1
            dieSensor.matches(name) -> 2
            else -> return@mapNotNull null
        }
        // Linux thermal_zone/temp uses millidegrees Celsius.
        val degrees = zone.resolve("temp").sampleLine()?.toFloatOrNull()?.div(1000f)
            ?.takeIf { it in 1f..150f } ?: return@mapNotNull null
        rank to ChatDeviceTemperatureSample(degrees, type)
    }.minWithOrNull(compareBy<Pair<Int, ChatDeviceTemperatureSample>> { it.first }
        .thenByDescending { it.second.celsius })?.second
}

internal fun batteryTemperatureSample(rawTenthsCelsius: Int): ChatDeviceTemperatureSample? {
    if (rawTenthsCelsius == Int.MIN_VALUE) return null
    val celsius = rawTenthsCelsius / 10f
    return celsius.takeIf { it.isFinite() && it in -40f..100f }
        ?.let { ChatDeviceTemperatureSample(it, "battery") }
}

internal fun readChatDeviceTemperatureSamples(context: Context): ChatDeviceTemperatureSamples {
    val battery = runCatching {
        val intent = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        batteryTemperatureSample(intent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE) ?: Int.MIN_VALUE)
    }.getOrNull()
    return ChatDeviceTemperatureSamples(readChatDeviceTemperatureSample(), battery)
}

internal fun busyPercent(line: String?): Float? {
    val fields = line?.split(Regex("[\\s,]+")) ?: return null
    if (fields.size != 2) return null
    val busy = fields[0].toDoubleOrNull() ?: return null
    val total = fields[1].toDoubleOrNull() ?: return null
    if (!total.isFinite() || total <= 0 || busy !in 0.0..total) return null
    return (busy / total * 100).toFloat()
}

internal fun deviceLoad(root: File): Float? {
    for (path in listOf("gpu_busy_percentage", "busy_percentage", "busy_percent", "utilization")) {
        val value = root.resolve(path).sampleLine()?.removeSuffix("%")?.trim()?.toFloatOrNull()
        if (value != null && value in 0f..100f) return value
    }
    return busyPercent(root.resolve("gpubusy").sampleLine())
}

internal class CpuLoad {
    private var previous: List<Long>? = null

    fun read(line: String? = File("/proc/stat").sampleLine()): Float? {
        val fields = line?.split(Regex(" +")) ?: return null
        if (fields.first() != "cpu" || fields.size < 5) return null
        val ticks = fields.drop(1).take(8).map { it.toLongOrNull() ?: return null }
        val last = previous
        previous = ticks
        if (last == null || last.size != ticks.size) return null
        val delta = ticks.zip(last) { a, b -> a - b }
        if (delta.any { it < 0 } || delta.sum() <= 0) return null
        return 100f * (1f - (delta[3] + delta.getOrElse(4) { 0L }).toFloat() / delta.sum())
    }
}

/** Fraction of recent sampling intervals with completed work, never a hardware busy counter. */
internal class ActivityWindow {
    private var last: Long? = null
    private val intervals = ArrayDeque<Boolean>()

    fun observe(counter: Long?): Float? {
        val old = last
        last = counter
        if (counter == null || old == null || counter < old) {
            intervals.clear()
            return null
        }
        intervals.addLast(counter > old)
        if (intervals.size > 10) intervals.removeFirst()
        return 100f * intervals.count { it } / intervals.size
    }
}

internal class ProcessCpuLoad {
    private var lastTime = -1L
    private var lastCpu = 0L

    fun read(now: Long, cpu: Long, cores: Int): Float? {
        val elapsed = now - lastTime
        val busy = cpu - lastCpu
        val valid = lastTime >= 0 && elapsed > 0 && busy >= 0 && cores > 0
        lastTime = now
        lastCpu = cpu
        return if (valid) (100f * busy / elapsed / cores).coerceAtMost(100f) else null
    }
}

internal class DeviceUsageReader {
    private val process = ProcessCpuLoad()
    private val cpu = CpuLoad()
    private val gpu = ActivityWindow()
    private val npu = ActivityWindow()

    fun sample(memory: ChatDeviceMemorySample?, state: ChatUiState): ChatDeviceUsageSample {
        val stats = state.stats.takeIf { state.isGenerating && state.hasCurrentDeviceStats() }
        val gpuActivity = gpu.observe(stats?.gpuCompletedKernels)
        val npuActivity = npu.observe(stats?.htpCompletedBatches)
        val gpuBusy = deviceLoad(File("/sys/class/kgsl/kgsl-3d0"))
        val npuBusy = deviceLoad(File("/sys/class/npu/npu0"))
        val systemCpu = cpu.read()
        val processCpu = process.read(
            android.os.SystemClock.elapsedRealtime(), android.os.Process.getElapsedCpuTime(),
            Runtime.getRuntime().availableProcessors()
        )
        return ChatDeviceUsageSample(
            systemCpu ?: processCpu, memory?.let { memoryUsedFraction(it.totalKb, it.availableKb)?.times(100f) },
            gpuBusy ?: gpuActivity, npuBusy ?: npuActivity,
            gpuBusy == null && gpuActivity != null, npuBusy == null && npuActivity != null,
            processCpu = systemCpu == null && processCpu != null
        )
    }
}
