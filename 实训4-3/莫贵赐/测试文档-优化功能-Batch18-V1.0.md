# 测试文档 - 优化功能 Batch18（V1.0）

> 覆盖任务：OPS-05（告警通知渠道：飞书/企业微信 Webhook + 阈值巡检 + 冷却去重）、OPS-04（瓶颈分析与优化报告）
> 测试时间：2026-12-13 15:10~15:35　测试人：莫贵赐　分支：sync/feat-20261206

## 1. 测试环境

| 项 | 值 |
| :--- | :--- |
| 后端 | `ktg-mes-backend:3.8.2`（三个实例 backend/backend2/backend3 全部重建，均 healthy） |
| 入口 | 直连 18080 / 18082 / 18083，Nginx 18000 |
| Webhook 演练端 | 宿主机 Python HTTP 回显服务 `http://host.docker.internal:18099/alert`，逐条记录 POST 原文 |
| 注入配置 | `MES_ALERT_WEBHOOK=http://host.docker.internal:18099/alert`、`MES_ALERT_COOLDOWN=60`、`MES_ALERT_REPLICA_DELAY=1`、`MES_ALERT_CHECK_INTERVAL=10000` |
| 账号 | `admin / admin123` |

## 2. 实现说明

- 新增 `com.ktg.mes.optimization.alert.AlertNotifyService`：
  - 巡检两个数据源：`ReplicaDelayMonitor`（从库延迟/复制线程停止/主库不可达）与 `SlowSqlService`（Druid 慢 SQL TopN）；
  - 命中阈值后组装飞书文本消息 `{"msg_type":"text","content":{"text":"..."}}`，POST 到 `mes.alert.webhook`；
  - 未配置 Webhook 时降级为 WARN 日志，不影响业务；
  - 同类告警在 `mes.alert.cooldown-seconds` 内只推一次：三实例共享 Redis 键 `mes:alert:cooldown:<type>`（SETNX 抢占），Redis 不可用时回落进程内冷却。
- 接口：`GET /mes/optimization/alert/status`、`POST /mes/optimization/alert/test`（可传 `url` 演练）、`POST /mes/optimization/alert/check`（立即巡检）。
- 配置：`application.yml` 新增 `mes.alert.*`（环境变量 `MES_ALERT_*`），`docker-compose.yml` 注入 `MES_ALERT_ENABLED/WEBHOOK/COOLDOWN/REPLICA_DELAY/CHECK_INTERVAL`，`.env.example` 补 Webhook 与冷却说明。
- 配置读取：实测本应用 `@Value` 在本 Bean 早期注入时拿不到 `application.yml` 中的键，改为首次调用时通过 `Environment` 读取，保证与运行态配置一致。
- `OPS-04` 产出 `OPS-04-瓶颈分析与优化报告-V1.0.md`，汇总压测前后数据、四层瓶颈定位方法、优化结论与遗留建议。

## 3. 用例与结果

| 编号 | 用例 | 预期 | 实测 | 结论 |
| :--- | :--- | :--- | :--- | :--- |
| B18-01 | 告警状态接口 | 展示 Webhook/阈值/统计 | `webhookConfigured=true`、`webhook=http://host.docker.internal:18099/****`、`cooldownSeconds=60`、`replicaDelayThresholdSeconds=1`、`checkIntervalMs=10000` | 通过 |
| B18-02 | 测试通知送达 | Webhook 收到 POST 并返回 200 | `httpStatus=200`、`channel=webhook`、`elapsedMs=51`；回显端 15:29:28 收到 `[MES 告警][TEST]` 文本 | 通过 |
| B18-03 | 慢 SQL 超阈值触发 | 自动推送 P2 告警 | `POST /monitor/slow-sql/probe?seconds=1.2` 后巡检：`slowSqlCount=1`、`maxMs=1203`、`triggered=true`，Webhook 200（6ms）；回显 15:29:37 收到“慢 SQL 超过阈值” | 通过 |
| B18-04 | 冷却期内不重复 | 第二次巡检只记录不推送 | 连续第二次 `/alert/check`：`cooldownHit=true`、`message=冷却期内，本次不重复推送`，回显端无新增 | 通过 |
| B18-05 | 从库异常触发 | 从库复制线程停止即告警 | `STOP REPLICA SQL_THREAD`（slave1）后 `/db/replica/check`：SLAVE1 `healthy=false、sqlThreadRunning=false、detail=复制线程停止`；回显 15:31:22 收到 P1“从库复制延迟/可用性告警” | 通过 |
| B18-06 | 三实例冷却去重 | 同一告警只由抢到冷却键的实例推送 | P1 告警由 backend2（`a06ca1e89414`）推送；backend（`7a3a4a9b053a`）同轮巡检 `cooldownHit=true`，回显端仅 1 条 | 通过 |
| B18-07 | 从库恢复 | 恢复后状态回到 healthy | `START REPLICA SQL_THREAD` → `IO/SQL=Yes、Seconds_Behind=0`；连续两次 `/db/replica/check` 后 SLAVE1 `healthy=true、delaySeconds=0` | 通过 |
| B18-08 | 发送统计与最近告警 | 状态接口可追溯 | `sentCount=4、failedCount=0、suppressedCount=11`，`recent` 同时包含 `channel=webhook/httpStatus=200` 与 `cooldownHit=true` 记录 | 通过 |
| B18-09 | 未配置 Webhook 降级 | 无 Webhook 时写 WARN 日志 | 重建过程中旧镜像实例未配置 Webhook，巡检获取冷却键后仅写 WARN 日志，业务接口不受影响 | 通过 |
| B18-10 | OPS-04 报告 | 正式文档含前后对比与结论 | `OPS-04-瓶颈分析与优化报告-V1.0.md`：P95 56.32→28.56ms（-49.3%）、TPS 243.82→337.36（+38.4%）、首屏 gzip -67.7% 等 | 通过 |

## 4. 关键输出

```text
// B18-01 告警状态（backend 18080）
{"webhookConfigured":true,"webhook":"http://host.docker.internal:18099/****",
 "cooldownSeconds":"60","replicaDelayThresholdSeconds":"1","checkIntervalMs":"10000",
 "sentCount":"0","failedCount":"0","suppressedCount":"0"}
```

```text
// B18-02 Webhook 回显（宿主机 18099）
2026-12-13 15:29:28 /alert {"msg_type":"text","content":{"text":"[MES 告警][TEST] 告警通道联调测试\n时间：2026-12-13 15:29:28\n实例：7a3a4a9b053a\n详情：这是一条测试告警，收到即表示通道可用"}}
```

```text
// B18-03 慢 SQL 巡检触发
{"slowSql":{"thresholdMs":"1000","slowSqlCount":1,"maxMs":"1203","triggered":true,
 "notify":{"type":"slow-sql","cooldownKey":"mes:alert:cooldown:slow-sql","cooldownHit":false,
           "channel":"webhook","httpStatus":200,"ok":true,"elapsedMs":"6"}}}

2026-12-13 15:29:37 /alert {"msg_type":"text","content":{"text":"[MES 告警][P2] 慢 SQL 超过阈值\n时间：...\n详情：近 1 条 SQL 超过 1000ms，最慢 1203ms：SELECT SLEEP(?)"}}
```

```text
// B18-04 冷却期内第二次巡检
{"notify":{"type":"slow-sql","cooldownKey":"mes:alert:cooldown:slow-sql","cooldownHit":true,
           "ok":true,"message":"冷却期内，本次不重复推送"}}
```

```text
// B18-05/06 从库异常告警（P1）与跨实例去重
2026-12-13 15:31:22 /alert {"msg_type":"text","content":{"text":"[MES 告警][P1] 从库复制延迟/可用性告警\n时间：2026-12-13 15:31:22\n实例：a06ca1e89414\n详情：SLAVE1 延迟 -1s（阈值 1s，healthy=false，复制线程停止：IO=Yes, SQL=No）"}}

// backend（7a3a4a9b053a）同轮巡检：
{"type":"replica-delay","cooldownHit":true,"message":"冷却期内，本次不重复推送"}
```

```text
// B18-07 从库恢复
Replica_IO_Running: Yes
Replica_SQL_Running: Yes
Seconds_Behind_Source: 0

SLAVE1: {"healthy":true,"readable":true,"ioThreadRunning":true,"sqlThreadRunning":true,"delaySeconds":"0","detail":"IO=Yes, SQL=Yes"}
SLAVE2: {"healthy":true,"readable":true,"ioThreadRunning":true,"sqlThreadRunning":true,"delaySeconds":"0","detail":"IO=Yes, SQL=Yes"}
```

```text
// B18-08 发送统计
{"sentCount":"4","failedCount":"0","suppressedCount":"11",
 "recent":[{"time":"2026-12-13 15:31:24","type":"slow-sql","cooldownHit":false,"channel":"webhook","httpStatus":200}, ...]}
```

## 5. 已知限制

1. **仅接入 Webhook 通道**：离线 Maven 仓库没有 `spring-boot-starter-mail`，本轮未接 SMTP 邮件；Webhook 采用飞书文本消息格式，企业微信/自建网关/钉钉中转均可接收，后续可在 `AlertNotifyService` 增加邮件实现而不改调用方。
2. **演练阈值与冷却为临时值**：测试时用 1s 延迟阈值、60s 冷却、10s 巡检；仓库默认值为 2s / 300s / 30s（`application.yml` 已固化，`docker-compose.yml` 可用环境变量覆盖）。
3. **延迟告警以“复制线程停止”取证**：本次通过停 slave1 SQL 线程制造异常，监控按“不可用”上报（延迟记为 -1）；真实网络延迟场景可用 `SOURCE_DELAY` 复现，判定逻辑相同。
4. **配置读取方式**：本应用 `@Value` 在告警 Bean 早期注入时未取到 `application.yml` 值，改为 `Environment` 首次读取；该问题未影响其他模块（其余 `@Value` 默认值与 yml 值一致）。
5. **冷却记录字段**：被冷却抑制的记录 `channel` 为 null，仅用于审计，不影响统计（`suppressedCount` 单独计数）。

## 6. 结论

OPS-05 全部用例通过：告警通道可配置、可联调、可巡检、可去重、可降级——三类告警（测试/慢 SQL/从库异常）均实际送达回显端并返回 HTTP 200，三实例通过 Redis 冷却键实现“同一告警只打扰一次”，从库恢复后自动退出告警状态；OPS-04 报告已产出，包含改造前后成对指标、四层瓶颈定位方法与优化结论。
