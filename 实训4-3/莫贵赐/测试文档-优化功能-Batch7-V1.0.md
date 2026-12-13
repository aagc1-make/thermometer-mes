# 测试文档 - 优化功能 Batch7（V1.0）

> 覆盖任务：BASE-01（容器化一键编排 + 3 无状态实例 + Nginx 前置）、BASE-03（降级总闸）、BASE-06（环境自检）、DB-02（事务/FOR UPDATE 强制主库）、CACHE-02（穿透/击穿/雪崩）、CACHE-04（多实例失效广播）、LB-03（限流 429）
> 测试时间：2026-12-13　测试人：莫贵赐　分支：sync/feat-20261206

## 1. 测试环境

| 项 | 值 |
| :--- | :--- |
| 宿主机 | Windows 10 / Docker Desktop，PowerShell 5 |
| 容器编排 | `docker compose`（项目名 `ktg-mes`） |
| 中间件 | MySQL 8.0.46 一主两从（宿主机 13306/13307/13308）、Redis 7.4.12（6379）、Memcached 1.6（11211）、RabbitMQ 3.12、Neo4j 5 |
| 后端 | `ktg-mes-backend:3.8.2` × 3 容器（ktg-mes-backend / backend2 / backend3，容器内均 8080，宿主机 18080/18082/18083） |
| 前端/网关 | `ktg-mes-ui:3.8.2`（Nginx 1.27.5，宿主机 18000） |
| 独立 LB（LB-02/03 演示） | `ktg-lb`（Nginx，宿主机 80，代理宿主机 8080/8082/8083） |
| 账号 | `admin / admin123`（测试前 Redis 置 `sys_config:sys.account.captchaOnOff=false`） |

## 2. 实现说明

- **BASE-01**：`docker-compose.yml` 增加 `backend2/backend3`（同镜像、`MES_FLYWAY_ENABLED=false`、`MES_RMI_ENABLED=false`、`pull_policy: never`、等 `backend` health 后启动）；`frontend` 改为前置 Nginx，`upstream mes_backend` 轮询三实例，`/websocket/` 透传 Upgrade，`X-Upstream` 回显实际实例；后端镜像补 `curl` 供 healthcheck。
- **BASE-03**：`DegradeSwitch`（进程内静态开关）+ `DegradeCoordinator`（Redis Hash `mes:degrade:switch`，每秒同步，写后立即生效）；`MesCacheManager` 与 `DynamicDataSource` 读取开关，实现关缓存回源、关读写分离压主库。
- **BASE-06**：`GET /mes/optimization/env/check` 汇总 MySQL 主/从、Redis、Memcached、RabbitMQ、Neo4j 的 UP/DOWN/SKIP 与版本/主机明细。
- **DB-02**：`DataSourceAspect` 对 `@Transactional` 方法强制 `MASTER`——事务 `doBegin` 取连接时 `isActualTransactionActive()` 仍为 false，原实现会把事务连接绑到从库（实测 1290 super-read-only）；新增 `transactionRead`/`forUpdate` 探针取证。
- **CACHE-02**：空值占位符 `###MES_CACHE_NULL###`（约 60s）防穿透；同键 `loadLocks` 单飞 + 双检防击穿；TTL ±10% 抖动防雪崩。
- **CACHE-04**：`MesCacheInvalidationSubscriber` 订阅 `mes:cache:evict`，写路径删除 L1/L2 后广播，其他实例清理本地 Caffeine；按 `origin` 忽略自身消息。
- **LB-03**：`limit_req_zone rate=20r/s`、`burst=40 nodelay`、`limit_req_status 429`；upstream 预留 `least_conn`/`ip_hash` 一行切换。

## 3. 用例与结果

| 编号 | 用例 | 预期 | 实测 | 结论 |
| :--- | :--- | :--- | :--- | :--- |
| B7-01 | `docker compose up -d --build` 一条命令拉起全部 | 全部 Up，3 后端 healthy | mysql 主从×3 + redis + memcached + rabbitmq + neo4j + backend/backend2/backend3 + frontend 均 Up，3 后端 healthy | 通过 |
| B7-02 | 经 Nginx 连续请求 `/prod-api/mes/optimization/health` 8 次 | 请求分散到 3 实例且均 200 | `X-Upstream` 依次 `172.18.0.11 / .10 / .9` 轮询，8/8 为 200 | 通过 |
| B7-03 | 经 Nginx 建立 `/websocket/mes` | `101 Switching Protocols` | `[nginx:18000] UPGRADE 101` | 通过 |
| B7-04 | 环境自检接口 | 一次输出各组件状态 | `4/6 UP`：mysql-master `8.0.46@b6ac008eb9ee:3306`、mysql-slave UP、redis `PONG (7.4.12)`、memcached UP；rabbitmq/neo4j SKIP 并给出原因 | 通过 |
| B7-05 | 读写分离探针 | 读在从库轮询，事务/锁查询落主库 | `slaveReads` 在 `e81930aea9c0`/`990e51cde596` 交替；`transactionRead`、`forUpdate` 均 `b6ac008eb9ee`（主库） | 通过 |
| B7-06 | 关闭 cache + slaveRead（经 Nginx POST） | 三实例状态一致，读走主库 | 18080/18082/18083 均为 `{"cache":"OFF","slaveRead":"OFF"}`；4 次读全部 `b6ac008eb9ee`；恢复后全 ON | 通过 |
| B7-07 | 缓存穿透 | 第二次查询空结果不回源 | backend2：`穿透防护 ... 空值已缓存 59s`；backend：`NULL-HIT ...（空值命中，不回源）` | 通过 |
| B7-08 | 缓存失效广播 | 其他实例 100ms 内清理 L1 | backend2 `失效广播`，backend/backend3 `收到失效广播 ... cost=15ms / 21ms`（第二次双删广播 2ms） | 通过 |
| B7-09 | LB-03 限流 | 超阈值返回 429 | 300 并发：`{"200":44,"429":256}` | 通过 |

## 4. 关键日志与输出

```
# B7-02 X-Upstream 轮询
req1 200 | X-Upstream: 172.18.0.11:8080
req2 200 | X-Upstream: 172.18.0.10:8080
req3 200 | X-Upstream: 172.18.0.9:8080

# B7-03
[nginx:18000] UPGRADE 101

# B7-07 / B7-08
10:44:01.936 [http-nio-8080-exec-12] INFO  MesCacheManager - [cache] 穿透防护 cache=sys_dict key=not_exist_xyz 空值已缓存 59s
10:44:02.001 [http-nio-8080-exec-15] INFO  MesCacheManager - [cache] NULL-HIT cache=sys_dict key=not_exist_xyz（空值命中，不回源）
10:44:02.477 [http-nio-8080-exec-13] INFO  MesCacheManager - [cache] 失效广播 cache=dv_machinery_list key=* clear=true
10:44:02.503 [mesCacheEvictContainer-2] INFO  MesCacheInvalidationSubscriber - [cache] 收到失效广播 cache=dv_machinery_list key=* clear=true origin=f49b8349... cost=15ms
10:44:02.519 [mesCacheEvictContainer-2] INFO  MesCacheInvalidationSubscriber - [cache] 收到失效广播 ... cost=21ms
```

```json
// B7-04 环境自检（节选）
{"summary":"4/6 UP","components":[
 {"name":"mysql-master","status":"UP","detail":"j2eedb@b6ac008eb9ee:3306 (8.0.46)"},
 {"name":"mysql-slave","status":"UP","detail":"j2eedb@e81930aea9c0:3306"},
 {"name":"redis","status":"UP","detail":"PONG (7.4.12)"},
 {"name":"memcached","status":"UP","detail":"spy 客户端可用"},
 {"name":"rabbitmq","status":"SKIP","detail":"spring.rabbitmq.enabled=false"},
 {"name":"neo4j","status":"SKIP","detail":"未配置 MES_NEO4J_URL"}]}
```

```
# B7-09 限流
{"200":44,"429":256}
```

## 5. 已知限制

1. `backend2/backend3` 关闭 Flyway 与 RMI，仅 `backend` 执行迁移与注册中心，符合“无状态副本”定位。
2. 文件上传仍落容器本地 `./upload`，未接 MinIO，跨实例读取需 LB 粘性（LB-01 剩余项）。
3. RabbitMQ 自检为 SKIP（`spring.rabbitmq.enabled=false`），Neo4j 未注入 `MES_NEO4J_URL` 所以 SKIP；如需全绿可在 `.env` 注入后重启。
4. 降级开关依赖 Redis 同步，Redis 不可用时退化为单实例本地开关。
5. LB-03 限流只作用于独立演示 LB（80 端口），容器化前端（18000）未开启限流，避免影响正常页面。

## 6. 结论

BASE-01 / BASE-03 / BASE-06 / DB-02 / CACHE-02 / CACHE-04 / LB-03 全部用例通过；三实例无状态、Nginx 前置、WebSocket 透传、降级总闸与缓存一致性链路均可在答辩现场直接演示。
