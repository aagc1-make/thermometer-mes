# P1 集成验证记录

2026-12-13 在独立隔离 Docker 网络（`mes-p1-lab`，仅内部网络 + 本地回环前端端口 `127.0.0.1:19843`）完成 P1 全部代码级与联调验证，未触碰既有业务数据库，测试完成后已清理隔离容器与卷。

## 1. P1-08：实时大屏后端聚合与局部刷新

- **后端聚合**：新增 `GET /mes/optimization/screen/production`（5 秒多级缓存 + `@DataSource(SLAVE)` 从库读取），返回 KPI、14 天合格产量趋势、工单流转漏斗与设备状态分布；前端 `/screen` 不再分页拉取工单/报工/库存/设备 4 张全量明细表。
- **局部刷新**：`machinery` 推送事件仅触发 `/mes/optimization/screen/production` 刷新，不重复请求 `/screen/region`；`device` 遥测事件仅更新顶部事件条，不触发任何聚合接口重拉。
- **本地单测**：
  - Java：`ScreenProductionTest`（3/3）、`ScreenRegionServiceTest`（1/1）全部通过。
  - 前端：`node --test scripts/tests/screen-aggregation.test.cjs` 6/6 通过（模板编译、键盘可访问性、双接口聚合、分权鉴权、失败保留上次快照、事件合并与在途防重）。
- **真实浏览器联调（Headless Chrome 1920×1080）**：

| 检查项 | 实测结果 |
|---|---|
| 首屏数据请求 | 仅调用 `/mes/optimization/screen/production` 与 `/mes/optimization/screen/region`，4 项旧全量列表接口调用数为 **0** |
| ECharts 渲染 | 5 个 Canvas 全部渲染完成，`console_errors=0`，`page_errors=0` |
| MQ 设备遥测推送（RabbitMQ → Redis → WS → DOM） | 端到端 **52.4 ms**，顶部状态栏显示 `EQ-TG-02 RUNNING`，额外 HTTP 请求 **0** |
| 设备状态变更局部刷新（PUT → Redis → WS → 300ms 合并） | **327.0 ms** 触发局部刷新，仅调用 `/mes/optimization/screen/production` |
| 省份下钻交互 | 点击 `上海` 列表从 6 省收敛为 1 省，再次点击恢复 6 省 |

## 2. P1-09：Neo4j 全生命周期增量同步

- **实现**：新增 Flyway `V7__graph_change_events.sql`（18 个触发器覆盖 `wm_sales_order`、`pro_workorder`、`wm_batch`、`md_item`、`qc_oqc`、`wm_sales_notice` 的 INSERT/UPDATE/DELETE），配合 `GraphChangeWriter`、`GraphWriteLock` 与 `GraphIncrementalSyncService` 保证事务回滚不泄漏事件、乱序子先父后可收敛、更新/改码/关系替换与删除同步准确，删除质检或发货单时保留共享物料节点。
- **隔离实测**（`python3 scripts/tests/graph-p1.py --lab /tmp/mes-p1/lab.json`）：

| 阶段 | 结果 | 耗时 |
|---|---|---:|
| Flyway V7 迁移与 18 个触发器检查 | PASS | — |
| 业务事务回滚（验证不泄漏同步事件） | PASS | — |
| 乱序写入（子单先于父订单插入） | PASS（7 节点、7 关系） | 1.90 s |
| 改码、属性更新与外键关系替换 | PASS（7 节点、7 关系） | 1.11 s |
| 删除质检与发货单并保留共享物料 | PASS（5 节点、4 关系） | 0.35 s |
| 清理删除与事件对账 | PASS（0 节点、0 关系，19 条事件全 `DONE`） | 1.09 s |

## 3. P1-10：三实例跨节点缓存一致性

- **修复**：`MesCacheManager` 二级缓存命中回填 L1 时改为按剩余 TTL 回填，避免短期数据被拉长至 60 秒（`MesCacheTtlTest` 4/4 通过）。
- **隔离实测**：详见 [perf/cache-p1.md](cache-p1.md)。后端实例 1、2 使用 Redis，实例 3 使用 Memcached，均验证独立 Caffeine L1 命中与两类 L2 命中；5 轮跨节点增/改/删操作下 15 组并发读全部在 **9.93–77.52 ms** 内看到最新值，旧值次数 **0**，延迟双删（500 ms）后 ≥650 ms 复读全部一致。

## 4. 顺带修复的联调问题（MQ 开关被 UReport 占位符拦截）

- 真实联调 MQ 设备事件推送时发现：`ureport2-core` 内的传统 `PropertyPlaceholderConfigurer` 会抢先消费 `@Value("${mes.mq.enabled:false}")` 与 `@RabbitListener(autoStartup = "${mes.mq.enabled:false}")` 的 `:false` 默认值，导致容器设置 `MES_MQ_ENABLED=true` 时 `EnvSelfCheckService` 报 `UP` 而 MQ 控制器与消费者仍处于关闭状态。
- 修复：`MqDemoController`、`MqOutboxPublisher`、`OrderConfirmConsumer`、`DirectQueueHandler` 统一改为 SpEL `#{environment.getProperty('mes.mq.enabled', T(Boolean), false)}`，直接读取 Spring `Environment` 的规范属性 `mes.mq.enabled`。
- 复测：三后端重启后 `/mes/optimization/mq/config` 返回 `mqEnabled=true`，RabbitMQ 队列 `iot.original.mes` 活跃消费者 **3**、`mes.order.confirm.queue` 活跃消费者 **6**，端到端设备推送 52.4 ms 通过。

## 5. 文档与交付物更新

- **P1-11**：[DOC-04-组件复用清单-V1.0.md](../实训4-3/莫贵赐/DOC-04-组件复用清单-V1.0.md) 已替换占位成员为 4 位真实成员（莫贵赐、杨富强、王涵、范子腾），按独立第三方组件逐人核对均 ≥ 2 个，并区分 Git/文档证据与团队认领分工。
- **P1-12**：按用户指示本次跳过讲解视频录制，保留既有 `DEL-02-讲解视频脚本-V1.0.md`（WBS 状态维持“部分完成”）。
- **P1-13**：[红外测温枪MES系统-WBS功能清单-v1.2.md](../实训4-3/莫贵赐/红外测温枪MES系统-WBS功能清单-v1.2.md) 已同步 P0 与 P1 的最新代码实现、测试证据与验收口径。

## 6. 最终自动化测试汇总

- **Maven 全量离线测试**（`maven:3.9-eclipse-temurin-21`，`-Dlombok.version=1.18.34 -pl ktg-admin -am test`）：`ktg-system` 6/6 + `ktg-mes` 249 通过 / 1 跳过 / 0 失败，合计 **255 通过、1 跳过、0 失败**。
- **前端大屏单元测试**（`node --test scripts/tests/screen-aggregation.test.cjs`）：**6/6 通过**。
- **启动预检单元测试**（`python3 -B -m unittest scripts/tests/test_mes_preflight.py`）：**3/3 通过**。
