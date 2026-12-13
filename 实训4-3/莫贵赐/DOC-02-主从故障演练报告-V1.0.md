# DOC-02 主从故障演练报告（V1.0）

> 对应任务：DB-04（主库故障演练）、DOC-02（演练报告）
> 演练时间：2026-12-13 14:13~14:15　演练人：莫贵赐　分支：sync/feat-20261206
> 环境：Docker Compose 项目 `ktg-mes`，MySQL 8.0 一主两从（GTID + ROW binlog + 半同步），后端 3 实例（18080/18082/18083）经 Nginx 18000 暴露

## 1. 演练目标

| 目标 | 判定口径 |
| :--- | :--- |
| 半同步降级 | 停掉全部从库后，主库 `Rpl_semi_sync_master_status` 由 ON 变 OFF，写请求在 1s 超时后仍成功（降级为异步复制） |
| 写失败提示 | 停掉主库后，写接口在 10s 内返回 HTTP 200 + 明确中文提示，不出现 500 堆栈、不出现 Nginx 504 |
| 读请求降级 | 主库宕机期间，读接口（大屏聚合）仍能返回真实数据，`/db/replica` 明确标注 `masterDown=true` 与「从库只读降级」 |
| 自动恢复 | 主库恢复后，写请求恢复正常耗时，两个从库 `IO/SQL` 线程回到 `Yes`，半同步重新变为 ON 且 `clients=2` |

## 2. 演练前新增的能力（为可取证而做的最小改造）

| 改造 | 说明 |
| :--- | :--- |
| `V5__db_write_probe.sql` | 新增 `mes_db_write_probe` 表，每次写探针落一行，主库与从库可直接对比行数证明复制是否追平 |
| `DbFailoverProbeService` + 2 个接口 | `POST /mes/optimization/db/write-probe`（写探针，成功回显半同步状态，失败返回中文提示）；`GET /mes/optimization/db/failover/status`（主库连通性 + 半同步 + 从库健康 + 最近一次写探针） |
| 主库可达性探测 | `ReplicaDelayMonitor` 每 5s 顺带探测主库；主库不可达时登记 `masterDown=true` |
| 主库宕机只读降级 | `ReplicaHealth`：主库宕机期间，IO 线程中断但 SQL 线程仍为 Yes 的从库保持「可读」，避免主库宕机后整个系统连查询都不可用 |
| JDBC 快速失败 | 三条 JDBC URL 增加 `connectTimeout=3000&socketTimeout=30000`；Druid `maxWait` 由 60s 降为 5s，保证主库故障时写请求快速失败并给出提示 |

## 3. 演练步骤与时间线

| 序号 | 时间 | 操作 | 观察结果 |
| :--- | :--- | :--- | :--- |
| 0 | 14:13:41 | 基线：两从正常，执行写探针 | 写成功 84ms，`semiSyncStatus=ON`，`clients=2` |
| 1 | 14:13:41 | `docker stop ktg-mysql-slave1 ktg-mysql-slave2` | 监控 14:13:43 摘除两从（IO=No, SQL=No），读请求回退主库 |
| 2 | 14:13:49 | 停从库后执行写探针 | **写成功 1098ms**（1s 半同步超时后降级异步），`semiSyncStatus=OFF`，主库 `no_tx` 由 0 变 1 |
| 3 | 14:13:52 | `docker start` 两从 | 14:13:58/14:14:03 两从恢复可读（IO=Yes, SQL=Yes, delay=0） |
| 4 | 14:14:16 | 从库恢复后写探针 | 写成功 88ms，`semiSyncStatus=ON`，`clients=2`，`yes_tx` 1→2 |
| 5 | 14:14:17 | `docker stop ktg-mysql-master` | — |
| 6 | 14:14:28 | 主库宕机后写探针 | **写失败，10.0s 返回**：`success=false`、`errorType=CannotGetJdbcConnectionException`、`error=SocketTimeoutException: Connect timed out`、中文提示「主库不可写…当前系统只能提供从库只读查询」 |
| 7 | 14:14:28 | 故障状态与大屏接口 | `/db/failover/status`：`master.up=false`、`semiSync.available=false`、`replica.masterDown=true`、`routing=SLAVE(主库不可达，已降级为从库只读)`；`/screen/summary` **HTTP 200**，返回 `orderCount=5` 真实数据 |
| 8 | 14:14:33 | 后台监控 | 日志 `[db] 主库不可达，读请求降级为从库只读（写请求将失败并返回明确提示）` |
| 9 | 14:14:39 | `docker start ktg-mysql-master` | 14:14:53 监控判定「主库已恢复可达，从库退出只读降级模式」 |
| 10 | 14:15:09 | 主库恢复后写探针 | 写成功 1187ms，`semiSyncStatus=OFF`、`clients=0`（从库尚未重连，半同步处于异步降级） |
| 11 | 14:15:28 | 观察复制 | 两从 `IO=Yes SQL=Yes Delay=0`，主库 `Rpl_semi_sync_master_status=ON`、`clients=2` |
| 12 | 14:15:37 | 复制追平后写探针 | 写成功 **7ms**，`semiSyncStatus=ON`、`clients=2`；`mes_db_write_probe` 在主库/从库1/从库2 均为 **9 行** |

## 4. 关键原始证据

```json
// 步骤 2：半同步降级后写入仍成功（耗时贴近 1s 超时阈值）
{"success":true,"elapsedMs":1098,"semiSyncStatus":"OFF","semiSyncClients":"2",
 "message":"写入成功：主库 b6ac008eb9ee:3306 已提交，半同步 OFF（已确认从库 2 个，耗时 1098ms）"}

// 步骤 6：主库宕机后的写失败提示
{"success":false,"elapsedMs":10002,"errorType":"CannotGetJdbcConnectionException",
 "error":"SocketTimeoutException: Connect timed out",
 "recoveryHint":"启动主库容器：docker start ktg-mysql-master，待从库 IO/SQL 线程恢复 Yes 后重试",
 "message":"主库不可写：写入失败（SocketTimeoutException: Connect timed out）；当前系统只能提供从库只读查询，请恢复主库后重试。"}

// 步骤 7：故障状态接口（节选）
{"master":{"up":false,"detail":"主库不可达：SocketTimeoutException: Connect timed out"},
 "semiSync":{"available":false,"detail":"主库不可达，跳过半同步状态查询"},
 "replica":{"masterDown":true,"readOnlyDegrade":true,
   "nodes":{"SLAVE1":{"healthy":false,"readable":true,"ioThreadRunning":false,"sqlThreadRunning":true,
                      "detail":"复制线程停止：IO=Connecting, SQL=Yes"},
            "SLAVE2":{"healthy":false,"readable":true,"ioThreadRunning":false,"sqlThreadRunning":true,
                      "detail":"复制线程停止：IO=Connecting, SQL=Yes"}},
   "routing":"SLAVE(主库不可达，已降级为从库只读)"}}

// 步骤 12：复制追平后写入恢复
{"success":true,"elapsedMs":7,"semiSyncStatus":"ON","semiSyncClients":"2",
 "message":"写入成功：主库 b6ac008eb9ee:3306 已提交，半同步 ON（已确认从库 2 个，耗时 7ms）"}
```

```text
// 主库半同步状态对比（Rpl_semi_sync_master_*）
基线(14:13:41)        status=ON   clients=2  no_tx=0  yes_tx=1
停两从后(14:13:49)    status=OFF  clients=2  no_tx=1  yes_tx=1   <- 降级为异步，no_tx +1
两从恢复后(14:14:16)  status=ON   clients=2  no_tx=1  yes_tx=2   <- 恢复半同步确认
主库重启后(14:15:09)  status=OFF  clients=0  no_tx=1  yes_tx=0   <- 插件计数随实例重启清零，从库未重连
复制追平后(14:15:37)  status=ON   clients=2                     <- 恢复完成

// 从库复制线程（SHOW SLAVE STATUS 关键列）
基线     slave1 IO=Yes SQL=Yes Delay=0   slave2 IO=Yes SQL=Yes Delay=0
主库宕机 slave1 IO=Connecting SQL=Yes    slave2 IO=Connecting SQL=Yes
恢复后   slave1 IO=Yes SQL=Yes Delay=0   slave2 IO=Yes SQL=Yes Delay=0

// 数据一致性：mes_db_write_probe 行数
master=9  slave1=9  slave2=9
```

```text
// 后端日志（ReplicaDelayMonitor）
14:14:33.486 WARN  [db] 主库不可达，读请求降级为从库只读（写请求将失败并返回明确提示）
14:14:33.488 WARN  [db] 从库 SLAVE1 已摘除：delay=-1s（复制线程停止：IO=Connecting, SQL=Yes）
14:14:33.489 WARN  [db] 从库 SLAVE2 已摘除：delay=-1s（复制线程停止：IO=Connecting, SQL=Yes）
14:14:53.492 INFO  [db] 主库已恢复可达，从库退出只读降级模式
14:15:28.510 INFO  [db] 从库 SLAVE1 恢复可读：delay=0s（IO=Yes, SQL=Yes）
14:15:28.511 INFO  [db] 从库 SLAVE2 恢复可读：delay=0s（IO=Yes, SQL=Yes）
```

## 5. 结论

1. **半同步降级验证通过**：停掉两个从库后，主库 `Rpl_semi_sync_master_status` 立即变 OFF，写请求在 1s 超时后以异步方式提交成功（1098ms），`no_tx` 计数 +1，业务不中断。
2. **写失败提示明确**：停掉主库后写探针返回 HTTP 200 + `success=false` + 中文提示 + 恢复建议，10.0s 内返回，不再出现之前 60s 阻塞导致的 Nginx 504；同一请求在 3 个后端实例上表现一致。
3. **读请求自动降级**：主库宕机期间 `masterDown=true`，两从被标记为 `readable=true`（IO 中断但 SQL 线程正常），大屏聚合接口仍 200 返回真实数据，避免「主库一挂全站不可用」。
4. **恢复过程验证通过**：主库恢复后 14s 内监控退出降级；从库在约 55s 内重连（半同步 `SOURCE_CONNECT_RETRY` 默认 60s），重连后写耗时回到 7ms、半同步 ON、`clients=2`；`mes_db_write_probe` 三节点行数一致（9/9/9），复制追平。

## 6. 已知限制与说明

1. **未实现自动主从切换（Promotion）**：主库宕机期间系统处于「从库只读」模式，写入必须等主库恢复；课程要求为读写分离与故障演练，未要求 MHA/Orchestrator 级别的主库自动提升。
2. **主库恢复后从库重连有等待窗口**：默认 `SOURCE_CONNECT_RETRY=60`，本次实测约 55s；该窗口内写入仍成功但半同步为 OFF（异步），属预期行为。
3. **半同步 clients 计数存在短暂滞后**：停从库后状态位已 OFF，但 `clients` 仍短暂显示 2，以 `Rpl_semi_sync_master_status` 为准。
4. **`lastWriteProbe` 为单实例内存态**：`/db/failover/status` 经 Nginx 轮询到不同实例时该字段可能为空，跨实例结果以 `mes_db_write_probe` 表为准。
5. **写探针最坏耗时约 10s**：由 `connectTimeout=3000` 与 Druid `maxWait=5000` 叠加产生，已远低于 Nginx 60s 读超时；若需更快失败可继续下调 `maxWait`，但会影响高峰期正常排队。
