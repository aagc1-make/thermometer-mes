# 测试文档 - 优化功能 Batch15（V1.0）

> 覆盖任务：DB-04（主库故障演练）、DOC-02（主从故障演练报告）
> 测试时间：2026-12-13 14:13~14:15　测试人：莫贵赐　分支：sync/feat-20261206

## 1. 测试环境

| 项 | 值 |
| :--- | :--- |
| 宿主机 | Windows 10 / Docker Desktop，PowerShell 5，JDK 21 + Maven 3.9（`-Dlombok.version=1.18.34`） |
| 数据库 | `ktg-mysql-master` + `ktg-mysql-slave1/slave2`（MySQL 8.0，GTID + ROW binlog + 半同步，`rpl_semi_sync_master_timeout=1000`） |
| 迁移 | Flyway V5 已执行，新增 `mes_db_write_probe` |
| 后端 | 3 实例（18080/18082/18083）全部 healthy；JDBC 增加 `connectTimeout=3000&socketTimeout=30000`，Druid `maxWait=5000` |
| 入口 | Nginx 18000（`/prod-api` 轮询三实例） |
| 账号 | `admin / admin123`（验证码已关闭） |

## 2. 实现说明

- **写探针（DB-04）**：`POST /mes/optimization/db/write-probe?source=xxx`，在 `@DataSource(MASTER)` 下向 `mes_db_write_probe` 插入一行，成功时回读主库 host/port/schema 与 `Rpl_semi_sync_master_*`；异常时捕获并返回 `success=false` + 中文提示 + `recoveryHint`，不向前端抛堆栈。
- **故障状态接口（DB-04）**：`GET /mes/optimization/db/failover/status` 一次返回主库连通性、半同步状态、从库健康快照与最近一次写探针；主库不可达时跳过半同步查询，避免一次请求两次连接超时。
- **主库可达性探测**：`ReplicaDelayMonitor` 每 5s 用 `masterDataSource` 探测主库（`isValid(2)`），不可达时 `ReplicaHealth.markMasterDown(true)`。
- **主库宕机只读降级**：`ReplicaHealth` 增加 `ioThreadRunning/sqlThreadRunning`，主库宕机期间 `isHealthy()` 对 SQL 线程仍正常的从库返回 true，读请求继续走从库（`routing=SLAVE(主库不可达，已降级为从库只读)`）。
- **快速失败**：`application-druid.yml` 的 `maxWait` 由 60000 调整为 5000，配合 JDBC `connectTimeout=3000`，把主库故障时的写请求耗时从 60s（会被 Nginx 60s 读超时打断成 504）压到 10s 内并返回业务提示。

## 3. 用例与结果

| 编号 | 用例 | 预期 | 实测 | 结论 |
| :--- | :--- | :--- | :--- | :--- |
| B15-01 | 基线写探针 | 主库可写、半同步 ON | 84ms，`semiSyncStatus=ON`、`clients=2` | 通过 |
| B15-02 | 停两从：半同步降级 | 状态位 OFF，写入仍在 1s 超时后成功 | 1098ms 写入成功，`status=OFF`、`no_tx` 0→1 | 通过 |
| B15-03 | 恢复两从 | 复制线程 Yes、半同步回到 ON | 88ms，`ON`、`clients=2`、`yes_tx` 1→2，两从 `IO=Yes SQL=Yes Delay=0` | 通过 |
| B15-04 | 停主库：写失败提示 | 10s 内返回明确中文提示，无 504 | 10.0s 返回 HTTP 200，`success=false`，提示「主库不可写…当前系统只能提供从库只读查询」 | 通过 |
| B15-05 | 停主库：状态接口 | 明确标注主库不可达与读降级 | `master.up=false`、`semiSync.available=false`、`masterDown=true`、`routing=SLAVE(主库不可达，已降级为从库只读)` | 通过 |
| B15-06 | 停主库：读请求可用 | 读接口仍返回真实数据 | `/screen/summary` HTTP 200，`orderCount=5`、`machineryCount=5` | 通过 |
| B15-07 | 恢复主库 | 主库可达、从库重连、写恢复 | 14s 退出降级；约 55s 从库 `IO=Yes`；写 1187ms（未重连时异步）→ 7ms（重连后半同步 ON） | 通过 |
| B15-08 | 复制追平 | 三节点数据一致 | `mes_db_write_probe` 主库/从库1/从库2 均为 9 行 | 通过 |
| B15-09 | Flyway 迁移 | V5 自动执行且不破坏既有表 | `flyway_schema_history` 出现 `version=5 success=1`，`mes_db_write_probe` 表存在 | 通过 |

## 4. 关键输出

```text
// B15-02 停两从后半同步降级
Rpl_semi_sync_master_status   OFF
Rpl_semi_sync_master_no_tx    1      (基线 0)
Rpl_semi_sync_master_yes_tx   1

// B15-03 两从恢复
Rpl_semi_sync_master_status   ON
Rpl_semi_sync_master_clients  2
Rpl_semi_sync_master_yes_tx   2
```

```json
// B15-04 主库宕机时的写探针返回
{"success":false,"elapsedMs":10002,"errorType":"CannotGetJdbcConnectionException",
 "error":"SocketTimeoutException: Connect timed out",
 "message":"主库不可写：写入失败（SocketTimeoutException: Connect timed out）；当前系统只能提供从库只读查询，请恢复主库后重试。"}

// B15-06 主库宕机时的大屏聚合（读降级走从库）
{"orderCount":5,"orderAmount":2000.00,"machineryCount":5,
 "region":[{"name":"其他","value":4},{"name":"北京","value":1}]}
```

```text
// B15-07 后端日志
14:14:33 WARN  [db] 主库不可达，读请求降级为从库只读（写请求将失败并返回明确提示）
14:14:53 INFO  [db] 主库已恢复可达，从库退出只读降级模式
14:15:28 INFO  [db] 从库 SLAVE1/SLAVE2 恢复可读：delay=0s（IO=Yes, SQL=Yes）
```

## 5. 已知限制

1. **无自动主从切换**：主库宕机期间只能读、不能写，写入需等主库恢复；本次未引入 MHA/Orchestrator。
2. **从库重连窗口**：`SOURCE_CONNECT_RETRY` 默认 60s，实测约 55s；窗口内写入成功但半同步为 OFF（异步）。
3. **`clients` 计数滞后**：停从库后状态位已 OFF，但 `clients` 短暂仍显示 2，判定以 `Rpl_semi_sync_master_status` 为准。
4. **`lastWriteProbe` 为单实例内存态**：经 Nginx 轮询到其他实例时该字段可能为空，跨实例结果以 `mes_db_write_probe` 表为准。
5. **写探针最坏 10s**：`connectTimeout=3000` + Druid `maxWait=5000` 叠加，已低于 Nginx 60s 读超时。

## 6. 结论

DB-04 与 DOC-02 全部用例通过：半同步可降级为异步且写入不中断；主库宕机时写请求 10s 内返回明确中文提示（不再是 60s 阻塞/Nginx 504），读请求自动降级为从库只读、大屏仍可刷新；主库恢复后从库自动重连、半同步恢复 ON，三个节点数据一致。演练全过程时间线、原始 JSON 与日志已归档到 [DOC-02-主从故障演练报告-V1.0.md](DOC-02-主从故障演练报告-V1.0.md)。
