# 测试文档 - 优化功能 Batch8（V1.0）

> 覆盖任务：CACHE-05（Memcached 可插拔）、CACHE-06（预热与命中率看板）、DB-03（从库延迟监控与降级）、UI-05（大屏聚合接口走缓存 + 从库）
> 测试时间：2026-12-13　测试人：莫贵赐　分支：sync/feat-20261206

## 1. 测试环境

| 项 | 值 |
| :--- | :--- |
| 宿主机 | Windows 10 / Docker Desktop，PowerShell 5 |
| 容器编排 | `docker compose`（项目名 `ktg-mes`） |
| 中间件 | MySQL 8.0.46 一主两从（宿主机 13306/13307/13308）、Redis 7.4.12（6379）、Memcached 1.6（11211） |
| 后端 | `ktg-mes-backend:3.8.2` × 3（宿主机 18080/18082/18083；`backend3` 单独 `MES_CACHE_PROVIDER=memcached`） |
| 前端/网关 | `ktg-mes-ui:3.8.2`（Nginx 1.27.5，宿主机 18000） |
| 账号 | `admin / admin123`（测试前 Redis 置 `sys_config:sys.account.captchaOnOff=false`） |

## 2. 实现说明

- **CACHE-06**：`MesCacheManager` 增加热点 Key 计数（上限 2000）与整体命中率、L1 键数；新增 `CacheDashboardService`：
  - `GET /mes/optimization/cache/dashboard`：命中率（`status=HEALTHY/WARNING/CRITICAL`）、L1 键数、L2 提供者、Redis `used_memory_human`/Key 总数、热点 Key Top10、各缓存命中率；
  - `POST /mes/optimization/cache/preheat`：预热大屏区域聚合 + 全部字典类型；
  - `ApplicationRunner` 启动后守护线程自动预热（`mes.cache.warmup-enabled` 可关）；
  - 静态看板 `ktg-mes-ui/public/cache-dashboard.html`：3s 轮询，命中率 <90% 黄色、<70% 标红，支持一键预热。
- **CACHE-05**：`docker-compose.yml` 给 `backend3` 注入 `MES_CACHE_PROVIDER=memcached`，与 `backend/backend2` 的 Redis L2 并存，业务代码零改动，看板 `provider` 字段直接体现差异。
- **DB-03**：新增 `ReplicaHealth`（框架层静态登记表）+ `ReplicaDelayMonitor`（每 5s 对两个从库执行 `SHOW SLAVE STATUS`）：
  - 复制线程停止或延迟 > `max-delay-seconds`（默认 2s）→ 摘除该从库；
  - `LoadBalancedDataSource` 只在健康从库间轮询；全部从库不可用 → `DynamicDataSource` 整体回退主库；
  - 恢复滞回：延迟 ≤ `recovery-delay-seconds`（默认 1s）且连续 `recovery-checks`（默认 2 次）才重新加入；
  - `GET /db/replica` 查看状态、`POST /db/replica/check` 立即检测。
- **UI-05**：新增 `ScreenSummaryService`（15s 缓存）+ `ScreenDataReader`（`@DataSource(SLAVE)`），`GET /screen/summary` 返回订单数/金额/设备数/区域分布；`ScreenRegionService.aggregate()` 也标注从库读取。

## 3. 用例与结果

| 编号 | 用例 | 预期 | 实测 | 结论 |
| :--- | :--- | :--- | :--- | :--- |
| B8-01 | 启动预热 | 启动后自动预热并打日志 | backend2 日志 `启动预热完成：{warmed=true, regionProvinces=2, dictTypes=87, costMs=62, hitRate=1.0}` | 通过 |
| B8-02 | 手工预热 | 返回预热规模与耗时 | `POST /cache/preheat`：`dictTypes=87, regionProvinces=2, costMs=366`，日志 `手动预热完成` | 通过 |
| B8-03 | 命中率看板 | 命中率/键数/内存/热点 Key 可查 | 18080：`hitRate=0.9773 status=HEALTHY keyCount=88 redisMem=1.42M keys=99`；18083：`hitRate=0.9886 keyCount=88` | 通过 |
| B8-04 | CACHE-05 可插拔 | 两实例 L2 提供者不同且业务正常 | 18080 `provider=redis`、18083 `provider=memcached`，同接口同数据结构均 200 | 通过 |
| B8-05 | UI-05 聚合缓存 | 首次回源、二次命中，读走从库 | `MISS cache=screen_summary -> 回源DB cost=77ms`，第二次 `HIT L1`；`screen_region` 命中 `L2(Redis)`；返回 `orderCount=2 machineries=5 regions=2` | 通过 |
| B8-06 | DB-03 单从库故障 | 只摘除故障从库，读落另一从库 | 停 `slave1` SQL 线程后 `SLAVE1 healthy=false`；4 次读全部 `SLAVE2 990e51cde596`，无报错 | 通过 |
| B8-07 | DB-03 全部从库故障 | 读写分离整体回退主库 | 同时停 `slave2` 后 `allDown=true, routing=MASTER`；4 次读全部落主库 `b6ac008eb9ee` | 通过 |
| B8-08 | DB-03 恢复滞回 | 连续健康 2 次才恢复，随后两从轮询 | 日志 `从库 SLAVE1/SLAVE2 恢复可读`；`/db/routing` 恢复 `e81930aea9c0 / 990e51cde596` 交替 | 通过 |

## 4. 关键日志与输出

```
# B8-01 / B8-02 预热
10:55:12.280 [mes-cache-warmup] INFO  CacheDashboardService - [cache] 启动预热完成：{warmed=true, regionProvinces=2, dictTypes=87, costMs=62, hitRate=1.0}
10:56:14.278 [http-nio-8080-exec-9] INFO  CacheDashboardService - [cache] 手动预热完成：dictTypes=87 regionProvinces=2 cost=64ms

# B8-05 大屏聚合缓存（首次回源、二次命中）
10:56:14.622 [http-nio-8080-exec-12] INFO  MesCacheManager - [cache] HIT  L2(Redis) cache=screen_region key=all
10:56:14.623 [http-nio-8080-exec-12] INFO  MesCacheManager - [cache] MISS cache=screen_summary key=all -> 回源DB cost=77ms
10:56:14.658 [http-nio-8080-exec-13] INFO  MesCacheManager - [cache] HIT  L1(Caffeine) cache=screen_summary key=all

# B8-06 ~ B8-08 从库摘除 / 回退 / 恢复
10:56:40.521 [http-nio-8080-exec-30] WARN  ReplicaDelayMonitor - [db] 从库 SLAVE1 已摘除：delay=-1s（复制线程停止：IO=Yes, SQL=No），读请求切换到其他从库/主库
10:56:47.065 [schedule-pool-5] WARN  ReplicaDelayMonitor - [db] 从库 SLAVE2 已摘除：delay=-1s（复制线程停止：IO=Yes, SQL=No），读请求切换到其他从库/主库
10:57:02.079 [schedule-pool-11] INFO  ReplicaDelayMonitor - [db] 从库 SLAVE1 恢复可读：delay=0s（IO=Yes, SQL=Yes）
10:57:02.082 [schedule-pool-11] INFO  ReplicaDelayMonitor - [db] 从库 SLAVE2 恢复可读：delay=0s（IO=Yes, SQL=Yes）
```

```json
// B8-03 / B8-04 看板（节选）
{"provider":"redis","hitRate":0.9773,"status":"HEALTHY","keyCount":88,"lookups":88,"hits":86,
 "l1":{"type":"Caffeine","size":88,"maxSize":5000,"hitRate":0.9773},
 "l2":{"redis":"UP","memcached":"UP"},
 "redis":{"available":true,"usedMemory":"1.42M","keys":99},
 "hotKeys":[{"key":"sys_dict:mes_rn_status","access":1}],
 "caches":{"sys_dict":{"lookups":85,"hitRate":1.0,"dbLoads":1}}}

// B8-04 backend3 同一接口
{"provider":"memcached","hitRate":0.9886,"status":"HEALTHY","l2":{"redis":"UP","memcached":"UP"}}

// B8-06 / B8-07 从库状态与路由
{"nodes":{"SLAVE1":{"healthy":false,"delaySeconds":-1,"detail":"复制线程停止：IO=Yes, SQL=No"},
          "SLAVE2":{"healthy":true,"delaySeconds":0}},"allDown":false}
// 单从库故障：4 次读全部 990e51cde596（SLAVE2）
{"allDown":true,"routing":"MASTER(从库全部不可用，已回退主库)"}
// 全部从库故障：4 次读全部 b6ac008eb9ee（主库）
```

## 5. 已知限制

1. 延迟检测基于 `SHOW SLAVE STATUS` 的 `Seconds_Behind_Master`，秒级精度；极端瞬间抖动由滞回阈值过滤。
2. 摘除状态保存在各实例进程内（`ReplicaHealth` 静态表），三实例各自检测、结论一致但非共享；如需强一致可迁移到 Redis。
3. 看板热点 Key 仅统计本实例访问（上限 2000 键），重启后清零。
4. `backend3` 使用 Memcached 作为 L2 后，其 L2 与其他实例的 Redis 不共享，属于“可插拔演示”配置；生产应统一 provider。

## 6. 结论

CACHE-05 / CACHE-06 / DB-03 / UI-05 全部用例通过：缓存可插拔与命中率看板可直接演示，从库摘除→整体回退主库→滞回恢复全链路有日志与接口双重证据，大屏聚合接口实现“缓存命中 + 从库读取”。
