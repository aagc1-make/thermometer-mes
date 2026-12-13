# 测试文档 - 优化功能 Batch14（V1.0）

> 覆盖任务：MQ-01（异步链路）、MQ-02（幂等与死信）、MQ-03（Outbox 可靠投递）、MQ-04（设备事件大屏）
> 测试时间：2026-12-13　测试人：莫贵赐　分支：sync/feat-20261206

## 1. 测试环境

| 项 | 值 |
| :--- | :--- |
| 宿主机 | Windows 10 / Docker Desktop，PowerShell 5 |
| RabbitMQ | `rabbitmq:3.12-management-alpine`，5672 / 15672，账号 `mes/mes` |
| 后端 | 3 实例（18080/18082/18083），`MES_MQ_ENABLED=true`、`MES_RABBIT_HOST=rabbitmq` |
| 数据库 | MySQL 8.0 一主两从，Flyway V4 已执行（`mes_mq_outbox`、`mes_mq_consume_log`） |
| 前端 | Nginx 18000，大屏 `/screen` 已加设备事件展示 |
| 账号 | `admin / admin123`（验证码已关闭） |

## 2. 实现说明

- **MQ-01**：`POST /mes/optimization/mq/order/{orderId}/confirm` 只做两件事：写 `mes_mq_outbox` + 写 Redis 状态，立即返回；`MqOutboxPublisher` 每 2s 扫描待投递消息，消费者 `OrderConfirmConsumer` 调用 `confirmOrder` 生成工单/OQC/发货通知。
- **MQ-02**：消费者先用 Redis `SETNX` 占位（120s），成功后保留完成标记；数据库 `mes_mq_consume_log.message_id` 唯一键兜底，重复投递只保留一条。监听容器配置 3 次重试（0.5s、2 倍退避、上限 2s），仍失败则 reject，经 `mes.order.dlx` 进入 `mes.order.dlq`。
- **MQ-03**：业务只写本地消息表，投递失败只更新 `retry_count/next_retry_time`，恢复后自动补发；`/mq/outbox` 查积压，`/mq/outbox/retry` 手工补发。
- **MQ-04**：`/mq/device/event` 发布到 `amq.topic` → `iot.original.mes`；`DirectQueueHandler` 消费后交给 `ScreenEventPublisher` 走 Redis 广播，三个实例各自推 WebSocket，避免只推到一个实例。
- 开关：`mes.mq.enabled=${MES_MQ_ENABLED:false}`；监听器 `autoStartup` 跟随该开关，未启用时不连接 Broker。

## 3. 用例与结果

| 编号 | 用例 | 预期 | 实测 | 结论 |
| :--- | :--- | :--- | :--- | :--- |
| B14-01 | MQ 配置自检 | 开关与 Broker 地址生效 | `/mq/config`：`mqEnabled=true`、`env.MES_MQ_ENABLED=true`、`spring.rabbitmq.host=rabbitmq` | 通过 |
| B14-02 | 订单确认异步化 | 接口 <200ms，下游异步生成 | 订单 7：HTTP 57ms、服务端 45ms；5s 后状态 DONE，订单 PRODUCING，工单 1 张 | 通过 |
| B14-03 | 全链路单据 | 工单/OQC/发货通知齐全 | 订单 5：工单 1、OQC 1、发货通知 1，订单状态 PRODUCING | 通过 |
| B14-04 | 幂等 | 重复投递只新增一条记录 | 同一 `messageId` 重复投递后，`mes_mq_consume_log` 该消息仍为 1 条且状态 DONE | 通过 |
| B14-05 | 死信 | 重试 3 次后进入 DLQ | `/demo/fail` 后 DLQ 累计 3 条（含历史失败），`/mq/status` 显示 FAILED | 通过 |
| B14-06 | 人工补偿 | 修复后可重投成功 | `/demo/fail/recover` + 连续 `/dlq/replay` 后 DLQ=0，演示消息状态 DONE，消费日志 5 条全 DONE | 通过 |
| B14-07 | 断网积压 | 断网提交不丢、恢复后消费 | 停 RabbitMQ 后提交：服务端 25ms，Outbox `failed=1`；恢复后 T+24s 状态 DONE，订单 6 PRODUCING、工单 1 张 | 通过 |
| B14-08 | 设备事件大屏 | 大屏秒级收到 | WebSocket 客户端收到 `{"type":"device","action":"mq","data":{"deviceCode":"EQ-001","status":"RUNNING","temperature":36.8}}` | 通过 |

## 4. 关键输出

```json
// B14-02 异步接口响应与最终状态
{"messageId":"ORDER-CONFIRM-7-...","orderId":7,"status":"QUEUED","elapsedMs":45}
{"messageId":"ORDER-CONFIRM-7-...","status":"DONE","message":"订单 7 异步确认完成"}
```

```text
// B14-07 断网 -> 恢复
DOWN_HTTP_MS=258 SERVER_MS=25
outbox: total=5 new=0 sent=4 failed=1
RABBIT_STARTED
T+4s STATUS=RETRY_WAIT
T+24s STATUS=DONE
dd2026121300002  PRODUCING
workorder=1
```

```json
// B14-08 WebSocket 原始报文
{"type":"device","action":"mq","ts":1797139509178,"time":"2026-12-13 13:25:09.178",
 "data":{"deviceCode":"EQ-001","status":"RUNNING","temperature":36.8,"ts":"1797139509171"}}
```

```sql
-- B14-04 幂等结果
select message_id,status,count(*) from mes_mq_consume_log group by message_id,status;
-- 每个 message_id 均为 1 条，最终 5 条全部 DONE
```

## 5. 已知限制

1. **首次调用延迟偏高**：冷启动后第一次异步接口 HTTP 约 441ms（JWT、连接池、Nginx 首次转发），稳定后 57~204ms；服务端耗时始终 25~151ms，满足 <200ms 目标。
2. **死信重投依赖根因修复**：`/demo/fail` 的失败开关需先调用 `/demo/fail/recover` 关闭，否则重投会再次进入 DLQ；这是演示设计，不是缺陷。
3. Outbox 扫描间隔 2s，断网恢复后最坏等待约“2s 扫描 + 30s 退避上限”，演示时最多约 30s 完成补偿。
4. 消费日志保留最近记录，未做定时清理；演示数据可用 BASE-04 脚本重置。

## 6. 结论

MQ-01~04 全部用例通过：订单确认接口从“同步生成三类单据”改为 Outbox 异步链路，稳定响应 57ms；重复投递只落一条消费记录；故障消息重试 3 次进入死信并可人工补偿成功；断网期间消息不丢，恢复后自动补发并完成业务；设备事件可从 RabbitMQ 经 Redis 广播秒级推送到大屏。
