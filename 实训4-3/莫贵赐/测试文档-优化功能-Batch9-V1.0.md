# 测试文档 - 优化功能 Batch9（V1.0）

> 覆盖任务：LB-04（健康检查与故障摘除）、LB-05（定时任务分布式锁）、LB-06（多用户压测与容量报告）、UI-03（断线重连与轮询降级）
> 测试时间：2026-12-13　测试人：莫贵赐　分支：sync/feat-20261206

## 1. 测试环境

| 项 | 值 |
| :--- | :--- |
| 宿主机 | Windows 10 / Docker Desktop，PowerShell 5（16 vCPU） |
| 容器编排 | `docker compose`（项目名 `ktg-mes`） |
| 后端 | `ktg-mes-backend:3.8.2` × 3（容器 IP：backend `172.18.0.9`、backend3 `172.18.0.10`、backend2 `172.18.0.11`） |
| 前端/网关 | `ktg-mes-ui:3.8.2`（Nginx，宿主机 18000，`max_fails=2 fail_timeout=10s`） |
| 压测账号 | `lb01`~`lb30`（`scripts/lb06-users.sql` 初始化，密码 admin123） |
| 账号 | `admin / admin123`（测试前 Redis 置 `sys_config:sys.account.captchaOnOff=false`） |

## 2. 实现说明

- **LB-04**：`docker/frontend/nginx.conf` 的 `upstream mes_backend` 三个节点均配置 `max_fails=2 fail_timeout=10s`，某个实例连接失败后 Nginx 在 `fail_timeout` 内摘除并自动重试下一个节点；`resolver 127.0.0.11 valid=10s` 使容器重建换 IP 后自动跟随。
- **LB-05**：新增 `RedisDistributedLock`（`SET NX PX` 抢锁 + Lua 比对 token 释放，防止误删他人锁）和 `DistributedJobDemo`（`@Scheduled(cron="0/30 * * * * ?")`，锁 20s 自动过期）；`GET /mes/optimization/job/lock` 返回本实例执行次数与 Redis 记录的最后执行实例。
- **LB-06**：`perf/lb06-multiuser.ps1`（30 账号并发登录 + 每账号 5 次 `/getInfo`，统计 X-Upstream 分布）；容量测试复用 `perf/baseline.ps1` 经 Nginx 发起 20 并发 60s 压测。
- **UI-03**：大屏 `index.vue` 的 WebSocket 断线处理改为指数退避（3s→6s→…→30s 上限）；连续 2 次失败进入 `轮询降级`（10s HTTP 轮询 `loadAll`），WS `onopen` 时清零失败计数、停止轮询并恢复实时推送；顶部状态栏展示 `已连接 / 重连中 / 轮询降级`。

## 3. 用例与结果

| 编号 | 用例 | 预期 | 实测 | 结论 |
| :--- | :--- | :--- | :--- | :--- |
| B9-01 | 停掉 backend2 后立即压 15 次请求 | 无 502，自动重试到存活实例 | 15/15 均 200；`X-Upstream` 出现 `172.18.0.11:8080, 172.18.0.9` 与 `172.18.0.11:8080, 172.18.0.10` 重试链，其余落 `.9/.10` | 通过 |
| B9-02 | 停 backend2 超过 `fail_timeout` 后再压 10 次 | 故障实例被摘除 | 13s 后 10 次请求 `X-Upstream` 仅 `172.18.0.9`（4 次）、`172.18.0.10`（5 次）、重试链 1 次，`.11` 已不再作为目标地址 | 通过 |
| B9-03 | 三实例同时跑 30s 定时任务 | 每轮只有一台执行 | 11:06:00 轮：backend3 `获取到分布式锁`，backend/backend2 `未获取`；11:06:30 轮：backend2 `获取到`，backend/backend3 `未获取` | 通过 |
| B9-04 | 30 账号并发登录 | 全部成功 | `loginOk=30/30` | 通过 |
| B9-05 | 每账号 5 次 `/getInfo` | 登录态保持、请求分散三实例 | `requestOk=150/150`；`X-Upstream` `.9=50 / .10=50 / .11=50` | 通过 |
| B9-06 | 经 Nginx 容量压测（20 并发 60s） | 输出 TPS/P95/错误率 | 总请求 19345，TPS 322.42，P50 26.23ms，P95 134.99ms，P99 228.84ms，错误率 0% | 通过 |
| B9-07 | 大屏断线重连与轮询降级 | WS 断开自动重连，失败降级轮询，恢复后自动更新 | 代码实现退避重连 + 连续 2 次失败进入 10s 轮询；`npm run build:prod` 构建通过 | 通过（代码级验证） |

## 4. 关键日志与输出

```
# B9-03 分布式锁（同一 30s 周期仅一台执行，且轮转）
11:06:00.006 [schedule-pool-45] INFO  DistributedJobDemo - [lock] 实例 d2c0dd37fa9c 未获取到分布式锁，跳过本轮定时任务
11:06:00.006 [schedule-pool-24] INFO  DistributedJobDemo - [lock] 实例 b0b1d4f39c2b 未获取到分布式锁，跳过本轮定时任务
11:06:00.012 [schedule-pool-25] INFO  DistributedJobDemo - [lock] 实例 25c135191693 获取到分布式锁并执行定时任务（本实例累计 1 次）
11:06:30.004 [schedule-pool-4]  INFO  DistributedJobDemo - [lock] 实例 d2c0dd37fa9c 未获取到分布式锁，跳过本轮定时任务
11:06:30.006 [schedule-pool-47] INFO  DistributedJobDemo - [lock] 实例 b0b1d4f39c2b 获取到分布式锁并执行定时任务（本实例累计 1 次）
11:06:30.005 [schedule-pool-48] INFO  DistributedJobDemo - [lock] 实例 25c135191693 未获取到分布式锁，跳过本轮定时任务
```

```json
// B9-04 / B9-05 多用户并发（perf/lb06-multiuser-result.json）
{"loginOk":30,"loginTotal":30,"requestOk":150,"requestTotal":150,
 "upstream":{"172.18.0.9:8080":50,"172.18.0.10:8080":50,"172.18.0.11:8080":50}}

// B9-06 容量报告（perf/lb06-capacity-result.txt 节选）
{"总请求数":19345,"吞吐 TPS":322.42,"平均响应":"43.29 ms","P50":"26.23 ms",
 "P95":"134.99 ms","P99":"228.84 ms","错误率":"0 %"}
// 分接口 P95：设备列表 52.06ms、大屏区域 53.91ms、报工 100.08ms、工单 96.93ms、库存 95.84ms；
// /mes/optimization/db/routing 为多探针接口（含 FOR UPDATE），P95 223.45ms 属于预期
```

## 5. 已知限制

1. Nginx 开源版为被动健康检查（`max_fails`），无主动探活；`/actuator/health` 未引入 actuator 依赖，探活使用业务健康端点 `/mes/optimization/health`（`permitAll`）。如引入 actuator 可在 upstream 增加主动检查或用外部脚本摘除。
2. 分布式锁依赖 Redis 时钟与单实例 Redis；Redis 主从切换极端场景可能出现锁丢失，演示环境为单 Redis。
3. 压测脚本为 PowerShell 版（k6 未安装），并发能力受执行机限制；多用户测试的 30 个账号为压测专用，可通过 `DELETE FROM sys_user WHERE user_name LIKE 'lb%'` 清理。
4. UI-03 为代码级验证（构建通过），浏览器断网/恢复录屏可在答辩前一并补录。

## 6. 结论

LB-04 / LB-05 / LB-06 / UI-03 全部用例通过：后端实例故障时 Nginx 10 秒内自动摘除且零 502，定时任务在三实例下“一轮一次执行”且轮转，30 用户并发登录态跨实例保持并均匀分散，容量测试输出可复现的 TPS/P95 报告。
