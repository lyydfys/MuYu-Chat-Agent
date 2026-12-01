package com.muyuchat.mca.agent.workflow

import com.muyuchat.core.agent.runtime.workflow.WorkflowSchedule
import java.io.File
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * 门控与既有调度链的接线测试（真实文件存储 + 真实触发循环，不 mock 存储）。
 *
 * 为什么用真实存储：门控基准要跨进程保存，只测内存对象无法证明"落盘后还能比较"；
 * 同时这里锁住三条不能退化的语义：
 * 1. 没有观测源时阈值门控必须明确不可触发（绝不静默放行）；
 * 2. 被门控拦下的时段**不认领**，下次 tick 还能再判断；已认领时段不会被基准回写破坏；
 * 3. 未配置门控的老计划行为与升级前完全一致（兼容性回归）。
 */
class WorkflowScheduleGateWiringTest {

    @get:Rule
    val folder = TemporaryFolder()

    private var now = 0L
    private val clock: () -> Long = { now }
    private val requests = ArrayList<WorkflowExecutionRequest>()

    private fun store() = FileWorkflowScheduleStore(folder.root, clock)

    private fun trigger(
        store: WorkflowScheduleStore,
        observations: WorkflowScheduleObservationSource? = null
    ) = WorkflowScheduleTrigger(
        store = store,
        executor = { request, _ ->
            requests += request
            WorkflowExecutionResult.Completed(request.runId ?: "run", emptyMap(), emptyList())
        },
        clock = clock,
        observations = observations,
        // 固定时区，避免"每天最多一次"的判定随测试机器时区漂移。
        zoneProvider = { ZoneId.of("UTC") }
    )

    private fun source(value: () -> Double?) = object : WorkflowScheduleObservationSource {
        override suspend fun observedValue(record: WorkflowScheduleRecord): Double? = value()
    }

    private fun minute(n: Long): Long = n * 60_000L

    private fun record(
        gate: WorkflowScheduleGate? = null,
        schedule: WorkflowSchedule = WorkflowSchedule.Interval(60)
    ) = WorkflowScheduleRecord(
        definitionId = "wf-1",
        version = 3L,
        schedule = schedule,
        gate = gate
    )

    // ------------------------------------------------------------------ storage compatibility

    @Test
    fun `the gate and its baseline round-trip through the durable store`() = runBlocking {
        val store = store()
        val gate = WorkflowScheduleGate(deltaThreshold = 2.5, atMostOncePerDay = true)
        store.put(record(gate = gate).copy(lastGateObserved = 10.5))

        val loaded = store().load().single()
        assertEquals(gate, loaded.gate)
        assertEquals(10.5, loaded.lastGateObserved!!, 0.0)
    }

    @Test
    fun `a file written before gating existed still decodes with no gate`() = runBlocking {
        val directory = File(folder.root, "workflow-schedules").also { it.mkdirs() }
        File(directory, "schedules.json").writeText(
            """{"schema":1,"records":[{"definitionId":"wf-old","version":2,"enabled":true,""" +
                """"schedule":{"kind":"interval","everyMinutes":60}}]}""",
            Charsets.UTF_8
        )

        val record = store().load().single()
        assertNull(record.gate)
        assertNull(record.lastGateObserved)
    }

    @Test
    fun `a persisted gate that is switched fully off decodes as no gate`() = runBlocking {
        val directory = File(folder.root, "workflow-schedules").also { it.mkdirs() }
        File(directory, "schedules.json").writeText(
            """{"schema":1,"records":[{"definitionId":"wf-1","version":3,"enabled":true,""" +
                """"schedule":{"kind":"interval","everyMinutes":60},""" +
                """"gate":{"atMostOncePerDay":false},"lastGateObserved":4.0}]}""",
            Charsets.UTF_8
        )

        val record = store().load().single()
        assertNull(record.gate)
        assertEquals(4.0, record.lastGateObserved!!, 0.0)
    }

    // ------------------------------------------------------------------ trigger gating

    @Test
    fun `a threshold plan without an observation source never fires and says why`() = runBlocking {
        val store = store()
        store.put(record(gate = WorkflowScheduleGate(deltaThreshold = 2.0)))
        now = minute(10)
        trigger(store).runDue()

        now = minute(71)
        val outcome = trigger(store).runDue().single()
        assertEquals(
            "gate:" + WorkflowScheduleGateReason.NO_OBSERVATION.code,
            (outcome as WorkflowTriggerOutcome.Skipped).reason
        )
        assertTrue(requests.isEmpty())
        // 被门控拦下时不认领时段：已交付时间仍停在播种点。
        assertEquals(minute(10), store().load().single().lastDeliveredMillis)
    }

    @Test
    fun `the first fire records the baseline and later fires compare against it`() = runBlocking {
        val store = store()
        store.put(record(gate = WorkflowScheduleGate(deltaThreshold = 2.0)))
        var observed = 10.0
        val gated = trigger(store, source { observed })
        now = minute(10)
        gated.runDue()

        // 首次：没有基准 → 放行并建立基准。
        now = minute(71)
        assertTrue(gated.runDue().single() is WorkflowTriggerOutcome.Executed)
        assertEquals(10.0, store().load().single().lastGateObserved!!, 0.0)
        assertEquals(1, requests.size)

        // 变化量 1.5 < 2.0：拦下，且不消耗时段。
        observed = 11.5
        now = minute(131)
        assertEquals(
            "gate:" + WorkflowScheduleGateReason.BELOW_THRESHOLD.code,
            (gated.runDue().single() as WorkflowTriggerOutcome.Skipped).reason
        )
        assertEquals(1, requests.size)
        assertEquals(minute(60), store().load().single().lastDeliveredMillis)

        // 变化量 3.0 ≥ 2.0：放行，基准更新。
        observed = 13.0
        now = minute(132)
        assertTrue(gated.runDue().single() is WorkflowTriggerOutcome.Executed)
        assertEquals(2, requests.size)
        assertEquals(13.0, store().load().single().lastGateObserved!!, 0.0)
        // 基准回写没有抹掉认领结果：时段前移到 120 分钟。
        assertEquals(minute(120), store().load().single().lastDeliveredMillis)
    }

    @Test
    fun `at most once per day blocks the same day and allows the next one`() = runBlocking {
        val store = store()
        store.put(record(gate = WorkflowScheduleGate(atMostOncePerDay = true)))
        val gated = trigger(store)
        now = minute(10)
        gated.runDue()

        now = minute(71)
        assertTrue(gated.runDue().single() is WorkflowTriggerOutcome.Executed)
        assertEquals(1, requests.size)

        // 同一自然日的后续时段（1970-01-01 10:00）被拦下。
        now = minute(121)
        assertEquals(
            "gate:" + WorkflowScheduleGateReason.ALREADY_FIRED_TODAY.code,
            (gated.runDue().single() as WorkflowTriggerOutcome.Skipped).reason
        )
        assertEquals(1, requests.size)
        assertEquals(minute(60), store().load().single().lastDeliveredMillis)

        // 次日（1970-01-02 09:00）放行。
        now = minute(1511)
        assertTrue(gated.runDue().single() is WorkflowTriggerOutcome.Executed)
        assertEquals(2, requests.size)
    }

    @Test
    fun `a plan without a gate keeps the legacy seed then fire behaviour`() = runBlocking {
        val store = store()
        store.put(record())
        val plain = trigger(store, source { 0.0 })

        now = minute(10)
        assertTrue(plain.runDue().single() is WorkflowTriggerOutcome.Seeded)
        assertTrue(requests.isEmpty())

        now = minute(71)
        assertTrue(plain.runDue().single() is WorkflowTriggerOutcome.Executed)
        assertEquals(1, requests.size)
        // 没有门控就不写基准，避免把无关观测值写进老计划的行里。
        assertNull(store().load().single().lastGateObserved)
    }
}
