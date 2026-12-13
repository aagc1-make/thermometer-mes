# 测试文档 - 优化功能 Batch16（V1.0）

> 覆盖任务：GRAPH-02（基于 Outbox 的 Neo4j 增量数据 ETL 同步）
> 测试时间：2026-12-13 14:23~14:31　测试人：莫贵赐　分支：sync/feat-20261206

## 1. 测试环境

| 项 | 值 |
| :--- | :--- |
| 宿主机 | Windows 10 / Docker Desktop，PowerShell 5，JDK 21 + Maven 3.9（`-Dlombok.version=1.18.34`） |
| 数据库 | MySQL 8.0 主从（`j2eedb`），Flyway 已执行 V1~V6 |
| 图库 | Neo4j 5 Community（`ktg-neo4j`，HTTP 7474，`/db/neo4j/query/v2`） |
| MQ | RabbitMQ 3（`MES_MQ_ENABLED=true`），Outbox 表 `mes_mq_outbox` |
| 后端 | 3 实例（18080/18082/18083）全部 healthy，Nginx 18000 轮询 |
| 迁移 | V6 新增 `mes_graph_sync_event`（事件队列） |
| 账号 | `admin / admin123`（验证码已关闭） |

## 2. 实现说明

- **事件队列**：`mes_graph_sync_event` 保存 `ORDER_CONFIRMED / WORKORDER_CREATED / DELTA_ORDER / DELTA_WORKORDER` 四类事件，字段含 `status(NEW/RUNNING/DONE/FAILED)`、`retry_count`、`next_retry_time`、`detail`。
- **Outbox 事件驱动**：`OrderConfirmConsumer` 在 `confirmOrder` 成功后调用 `GraphIncrementalSyncService.publishOrderById()` 入队；该方法内部 try/catch，MQ 主链路不因图库异常失败。
- **水位补水扫（不依赖 MQ）**：`scheduledDeltaScan` 每 3 秒按 `create_time` 水位扫描新增订单/工单，命中即入队；水位存 Redis `mes:graph:sync:watermark`，并带 2 秒重叠窗口防漏；三实例通过 Redis 锁 `mes:graph:scan:lock` 只让一个实例扫描。
- **消费与幂等**：`scheduledProcess` 每 1 秒消费，先用 `UPDATE ... WHERE status IN ('NEW','FAILED')` 抢占事件（多实例不重复处理），再按订单/工单调用 `BusinessGraphService.upsertOrderChain/upsertWorkorderChain`，全部 Cypher 使用 `MERGE`，重复事件不会重复建点。
- **入队去重**：Redis `mes:graph:enqueued:{type}:{code}`（TTL 60s）SETNX，同一业务单据 1 分钟内只入队一次。
- **补跑与降级**：Neo4j 不可用时事件 `FAILED`（最多重试 3 次，间隔 5 秒）；恢复后 `POST /graph/incremental/sync` 重置失败事件、按时间窗口补扫并立即消费。
- **接口**：
  - `GET /mes/optimization/graph/incremental/status`：连通性、事件计数、水位、最近 10 条事件；
  - `POST /mes/optimization/graph/incremental/sync?lookbackSeconds=1800`：补跑；
  - `POST /mes/optimization/graph/incremental/event?type=&code=`：手工投递事件（演示幂等）。

## 3. 用例与结果

| 编号 | 用例 | 预期 | 实测 | 结论 |
| :--- | :--- | :--- | :--- | :--- |
| B16-01 | Flyway V6 迁移 | 自动建表且不影响既有数据 | `flyway_schema_history` 出现 `version=6 success=1`，`mes_graph_sync_event` 表存在 | 通过 |
| B16-02 | 增量状态接口 | 返回连通性/计数/水位 | `online=true`、`eventCounts` 全 0、`watermark=14:23:30` | 通过 |
| B16-03 | 历史数据补跑 | 新增单据被增量补入图谱 | `sync?lookbackSeconds=86400` 4205ms：补扫 3 订单 + 3 工单，生成 6 事件全部 DONE；节点 订单 2→5、工单 2→5、质检 4→7、发货 2→5 | 通过 |
| B16-04 | 工单新增 5 秒建点 | 工单创建后 5 秒内出现节点 | 创建 `gd2026121300100` 后 **2.14s** Neo4j 查到 `MesWorkorder{code}` | 通过 |
| B16-05 | 事件幂等 | 重复事件不重复建点、不重复入队 | 同一工单重复投递事件：首次 `created=true`、再次 `created=false`；该工单仅 1 条事件、图中仅 1 个节点 | 通过 |
| B16-06 | Neo4j 停服 | 业务写入不受影响，事件失败待补跑 | 停 `ktg-neo4j` 后创建工单 HTTP 200（工单 id=11）；事件 `status=FAILED`、`retry_count=3`、`detail=Connect timed out`，状态接口 `online=false` | 通过 |
| B16-07 | Neo4j 停服时 MQ 主链路 | 订单确认消息仍正常消费 | 停库期间 `/mq/order/5/confirm` 30ms 入队，5 秒后状态 `DONE`「订单 5 异步确认完成」；图谱事件 `FAILED` 待补 | 通过 |
| B16-08 | Neo4j 恢复后补跑 | 失败事件转 DONE，节点补齐 | 重启 Neo4j 后 `sync?lookbackSeconds=600`：`resetFailed=1`，事件 14 转 `DONE`；`gd2026121300101` 节点可查 | 通过 |
| B16-09 | 图谱与 MySQL 对账 | 六类节点数量一致 | 订单 5、工单 8、批次 19、物料 17、质检 7（`qc_oqc` 全量）、发货 5，与 MySQL 完全一致；事件表 15 条全部 `DONE` | 通过 |

## 4. 关键输出

```json
// B16-02 增量状态（初始）
{"graphSwitch":"ON","configured":true,"online":true,
 "eventCounts":{"NEW":0,"RUNNING":0,"DONE":0,"FAILED":0},
 "lastSyncAt":null,"watermark":"2026-12-13 14:23:30","recent":[]}
```

```json
// B16-03 历史数据补跑
{"resetFailed":0,
 "delta":{"scannedFrom":"2026-12-12 14:24:08",
          "orders":["dd2026121300001","dd2026121300002","dd2026121300003"],
          "workorders":["gd2026121300001","gd2026121300002","gd2026121300003"],
          "eventsCreated":6,"watermark":"2026-12-13 14:24:08"},
 "process":{"synced":1,"failed":0,"skipped":false}}
```

```json
// B16-04 工单新增 5 秒内建点（POST 到节点可查 2.14s）
{"msg":"操作成功","code":200,"data":"10"}
Neo4j: {"data":{"fields":["n.code"],"values":[["gd2026121300100"]]}}
```

```json
// B16-06 Neo4j 停服：事件失败但业务成功
create_resp={"msg":"操作成功","code":200,"data":"11"}
event: 11  DELTA_WORKORDER  gd2026121300101  FAILED  retry_count=3  Connect timed out
status: {"online":false,"error":"neo4j","graphSwitch":"ON"}
```

```json
// B16-07 停库期间 MQ 主链路
submit={"messageId":"ORDER-CONFIRM-5-1797143401747","status":"QUEUED","elapsedMs":"30"}
status={"messageId":"ORDER-CONFIRM-5-1797143401747","status":"DONE","message":"订单 5 异步确认完成"}
graph_event: 14  ORDER_CONFIRMED  dd2026121300001  FAILED  retry_count=1
```

```json
// B16-08 恢复后补跑
{"resetFailed":1,
 "delta":{"scannedFrom":"2026-12-13 14:20:39","eventsCreated":1,"watermark":"2026-12-13 14:30:39"},
 "process":{"synced":1,"failed":0,"skipped":false}}
event: 14  ORDER_CONFIRMED  dd2026121300001  DONE  retry_count=0  update_time=14:30:43.549
```

```text
// B16-09 对账
Neo4j: MesSalesOrder=5 MesWorkorder=8 MesBatch=19 MesItem=17 MesOqc=7 MesShipment=5
MySQL: 订单 5        工单 8          批次 19      物料 17      质检 7          发货 5
```

## 5. 已知限制

1. **水位重叠会产生少量重复事件**：为防漏扫，扫描窗口带 2 秒重叠；入队侧用 Redis 60s 去重，窗口外的重复事件仍可能入库，但 Cypher 全部 `MERGE`，不会重复建点。
2. **`RUNNING` 事件无超时回收**：进程在写入过程中被杀会留下 `RUNNING`；临时处理方式是 `POST /graph/incremental/sync` 前手工重置，后续可加超时扫描。
3. **增量只同步订单/工单链**：批次、质检、发货随所属订单/工单一起同步；单独新增批次而未建工单的场景暂不触发事件。
4. **图谱状态非强一致**：以秒级最终一致为目标，不保证 MySQL 提交瞬间图谱即可见。
5. **水位存 Redis**：Redis 不可用时退化为进程内水位（三实例各自扫描），仅影响重复事件数量，不影响正确性。

## 6. 结论

GRAPH-02 全部用例通过：订单确认经 Outbox 事件、工单新增经 create_time 水位补扫两条路径均可在 **5 秒内**（实测 2.14s）在 Neo4j 生成节点；重复事件与重复扫描不会重复建点；Neo4j 停服期间业务写入与 MQ 订单确认主链路均不受影响，恢复后 `POST /graph/incremental/sync` 可一键补跑，最终六类节点数量与 MySQL 完全一致。
