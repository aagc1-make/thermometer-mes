# P2 回归与调优记录

## 运行方式

需要 Python 3、Docker Compose v2、Maven 和已安装前端依赖的 Node 环境。以下为本次 JDK 21 的构建参数，使用 JDK 8 时按 README 构建后端即可。在项目根目录执行。

```sh
(cd backend/ktg-mes && mvn -B -Dlombok.version=1.18.34 -pl ktg-admin -am package)
(cd ktg-mes-ui && NODE_OPTIONS=--openssl-legacy-provider npm run build:prod)
python3 scripts/regression-p2.py
```

脚本挂载当前的 `ktg-admin.jar` 和 `ktg-mes-ui/dist`，源码变化后需重新构建。脚本使用 Compose 配置和 `.env.example`，另外需要 eclipse-temurin:21-jre、nginx:1.27-alpine 和 python:3.10 镜像。测试网络不发布宿主端口。首次只启动一个后端执行 Flyway，再启动另两个后端和 Nginx。仅在临时库关闭验证码，暂停及恢复一个从库的 SQL 线程，并在临时图谱中反转测试关系。退出时清理该随机项目及卷。测试不覆盖正式镜像构建、MinIO 或外部通知投递。

## 14　查询计划与索引

Flyway V8 为订单和工单的创建时间、四类父单号查询和库存流水日期增加七个索引。升级已有大表前应在预发布环境评估建索引时间、磁盘余量和写入成本。

使用 [p2-query-plans.sql](../scripts/tests/p2-query-plans.sql) 复制实际表结构，对三张各有 20,000 行的临时表运行 MySQL 8 的 EXPLAIN ANALYZE。以下为执行计划中扫描或索引读取的实际行数，忽略新索引时采用全表扫描。样本用于检验访问路径，生产耗时需结合慢查询记录另测。

| 查询 | 忽略新索引 | 使用新索引 | 索引 |
|---|---:|---:|---|
| 按创建时间补扫订单 | 20,000 | 11 | idx_mes_order_created |
| 按销售订单号查发货单 | 20,000 | 1 | idx_mes_notice_parent_code |
| 按日期查询库存流水 | 20,000 | 11 | idx_mes_txn_date |

## 15　Redis 批量失效

清理缓存时由发起实例按字面前缀执行 SCAN，每批最多 256 个键交给 UNLINK。订阅实例清理本机缓存，避免三个实例重复扫描 Redis。单键失效在读降级期间仍尝试删除。SCAN 仍会遍历键空间，并发写入期间不提供快照保证。回归使用 605 个键、一个相似前缀保护键及 Redis 命令统计核查边界，并复用三实例增改删测试。

## 16　大屏局部刷新

`GET /mes/optimization/screen/production` 保留全量响应。可用 `sections=workorder,feedback,stock,machinery` 的子集请求数据。浏览器将 300 毫秒内的事件合并，销售事件更新区域图，设备消息更新事件条，保留定时全量校准和断线轮询。Chrome 实测连续推送 stock 和 feedback 后，仅出现一次 `sections=feedback,stock` 请求。自动回归比对全量、四种单项和组合响应。

## 17　图谱自动对账

`MES_GRAPH_RECONCILE_ENABLED` 默认开启。首次调度延迟 60 秒，默认间隔 300,000 毫秒，可通过 `MES_GRAPH_RECONCILE_INTERVAL_MS` 修改，最低 10 秒。实例共享同步锁和最近报告。对六类节点、七类有向关系核对业务编码、类型、端点、方向和重复次数。每端节点与关系合计上限 100,000 条，最多返回 20 条差异样例。

有销售订单列表权限的用户可 GET `/mes/optimization/graph/reconcile` 查看最近报告，POST 同一路径立即对账。MATCH 表示一致，DIFF 表示有差异，PENDING 表示还有事件待处理。FAILED 时先检查 error 和 exhaustedEvents，处理重试耗尽的事件后再次核对。BUSY 表示同步锁被占用，SKIP 表示图服务不可用或功能关闭。对账只报告差异，不自动改写业务数据。

## 18　运行告警

默认每 30 秒检查一次。单实例最近 60 秒内慢请求达到 3 次时触发 HTTP 告警，慢请求阈值为 1,000 毫秒。两次定时检查间缓存查询至少 20 次且命中率低于 80% 时告警。从库延迟超过 2 秒或复制线程异常时告警。可在 `.env.example` 查看 MES_ALERT 系列变量。GET `/mes/optimization/monitor/metrics` 查看指标，POST `/mes/optimization/alert/check` 手动检查，GET `/mes/optimization/alert/status` 查看最近状态。指标和告警窗口按后端实例统计，排查时应固定访问同一实例。

## 19　隔离回归

脚本遇到失败会返回非零退出码。告警测试降低阈值并手动触发检查，避免对真实收件人发送通知。图谱测试保持关系总数不变，仅交换关系方向，期望从 MATCH 变为 DIFF（缺失和多余各一条），恢复后重新 MATCH，最后从另一实例等候更新的定时报告。

## 2026-12-14 验收结果

- 后端 Maven 打包成功，273 项通过，0 项失败，跳过 1 项 MesKnowledgeGraphStoreTest。前端生产构建通过，大屏专项 9/9 通过，环境自检脚本测试 3/3 通过。
- 已验证旧库 V7 升级 V8 和全新库迁移。全新环境通过首页、Nginx 三实例分发、主从路由、事务回主库、MQ 开关、局部大屏、三个索引计划和三类告警检查。暂停一台从库 SQL 线程触发告警，恢复后解除。未人为制造持续数秒的复制积压。
- Redis 目标键 605 个全部清除，相邻前缀保留，观察到 UNLINK，未观察到 KEYS。跨实例设备增改删 15 组读取均未发现旧值，耗时 10.30–64.46 毫秒，延迟复读一致。当前 Memcached 仍依赖每个实例、每个缓存名最多 2,000 个键的本地跟踪，超限或进程重启后的整组失效仍有遗漏风险。
- 图谱回滚、乱序插入、改码、关系替换、删除、方向反转和恢复均通过。恢复后另一实例读到了时间戳更新的定时 MATCH 报告。测试项目完成清理。
- 全量 Node 测试 210 项中 175 项通过、35 项失败。基线 c1437ca 使用同一套依赖时 201 项中 166 项通过，失败用例相同，分布在 cockpit-fullscreen（5）、mes-query（9）、workorder-pipeline（21）。这些既有问题仍需单独修复。
