# 历史脏数据修复方案：`agent_runs.createdAt`（**未执行**）

> 2026-11-13 Round 98。本文件只给出可审计的方案与 SQL，**没有对任何真机数据执行修复**。
> 数据变更是不可逆操作，需先备份并由你确认。

## 1. 脏数据规模（真机实测）

| 表 / 列 | 单调钟值条数 | 总行数 |
| --- | --- | --- |
| `agent_runs.createdAt` | **90** | 90 |
| `agent_tasks.createdAt` | 0 | 90 ✅ 一直正常 |

**缺陷只存在于 `agent_runs.createdAt`**——`agent_tasks` 的写入路径本来就用了墙钟。

示例（同一行）：

```
run-6dc3c0ff  createdAt=940773577        ← 开机后毫秒，读出为 1970-01-11
              updatedAt=1794436728605    ← 墙钟，2026-11-12
```

## 2. 为什么可以修复（而不是只能置空）

同一个 run 的 `updatedAt` 是正确的墙钟，且**同一 task 的 `createdAt` 与它相邻**。

实测 90 组的差值分布：

| 指标 | 值 |
| --- | --- |
| `run.updatedAt` 与 `task.updatedAt` 差值中位数 | **47 ms** |
| 最大差值 | 118 ms |

这说明 run 与 task 的时间轴是同一段，因此：

```
run.createdAt_修复值 ≈ task.createdAt
```

误差量级 < 0.2 秒，对"这次运行发生在什么时候"这个用途完全够用。

**更保守的替代**：直接置为 `run.updatedAt`（表示"至少不早于完成时间"）。这不会伪造出比实际更早的时刻。

## 3. 两个方案（择一）

### 方案 A：按同 task 的 createdAt 推算（推荐）

```sql
-- 先看结果，不改数据
SELECT r.runId,
       r.createdAt        AS 原值,
       t.createdAt        AS 推算值,
       r.updatedAt        AS 完成时间
FROM agent_runs r
JOIN agent_tasks t ON t.taskId = r.taskId
WHERE r.createdAt < 1500000000000
ORDER BY r.updatedAt DESC;

-- 确认无误后执行（务必先备份 mca.db）
UPDATE agent_runs
SET createdAt = (
    SELECT t.createdAt FROM agent_tasks t WHERE t.taskId = agent_runs.taskId
)
WHERE createdAt < 1500000000000;
```

### 方案 B：置为完成时间（最保守）

```sql
UPDATE agent_runs SET createdAt = updatedAt WHERE createdAt < 1500000000000;
```

## 4. 执行前必须做的事

1. **备份整库**（含 `-wal`/`-shm`）：
   ```
   adb -s f9d98aa3 exec-out run-as com.muyuchat.mca cat databases/mca.db > mca.db.bak
   ```
   （注意：必须用 `cmd /c` 重定向，PowerShell 的 `>` 会破坏二进制）
2. 确认 App **未在运行**（避免 WAL 与内存状态冲突）；
3. 执行后跑一次 `PRAGMA integrity_check;`；
4. 打开 App，确认任务详情页的时间显示恢复正常。

## 5. 为什么本轮没有执行

- 这是**不可逆的用户数据变更**；
- 缺陷只在"回看很旧的运行记录时间"时可见，不影响新数据（新数据已由 Round 97 的修复保证正确）；
- 项目纪律要求数据变更前明确告知并留存证据，而不是替用户决定。

## 6. 已完成的代码侧修复（Round 97）

`AgentRunOwner` 新增 `wallClockMillis` 端口（默认 = 单调钟，保持既有测试行为），生产装配注入
`System::currentTimeMillis`，21 处持久化时间戳写入改用它。

**新增的运行不会再产生脏数据。** 本文件处理的是历史存量。
