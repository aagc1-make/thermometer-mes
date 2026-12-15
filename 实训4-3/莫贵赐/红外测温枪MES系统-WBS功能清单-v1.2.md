# 红外测温枪 MES 智能制造系统 - WBS 功能清单 (v1.2)

> **版本说明**：v1.2 在 v1.1（56 项）基础上**不删除任何功能**，只做三类改动：① 新增 7 项（`CACHE-00`、`BASE-06`、`DB-05`、`DOC-01~04`）；② 强化 10 处验收标准（AC 可量化、可取证）；③ 按实际进度更新状态，并新增“证据/备注”列。
> 对齐依据：`专业工程实训4-3_项目优化计划书.pdf` 的“课程要求 → 基础达标 → 超额完成”对照表（6 项课程要求 + 3 项工程增强）。

## 清单概览与统计

| 项 | v1.1 | v1.2 | 变化 |
| :--- | :--- | :--- | :--- |
| 总需求数 | 56 | **63** | +7 |
| P0（生死线） | 10 | **11** | +1（`CACHE-00`） |
| P1（核心亮点） | 38 | **43** | +5（`DB-05`、`DOC-01~04`） |
| P2（锦上添花） | 8 | **9** | +1（`BASE-06`） |
| 阶段1（基础与核心） | 11 | **12** | +1（`CACHE-00`） |
| 阶段2（攻坚与底座） | 22 | **24** | +2（`BASE-06`、`DB-05`） |
| 阶段3（完善与收尾） | 20 | **20** | 不变 |
| 阶段4（交付与答辩） | 3 | **7** | +4（`DOC-01~04`） |

> 统计口径说明：上表“v1.1”列按 v1.1 文件**实际行数**重算。v1.1 正文写的阶段分布（10/17/26/3）与其表格行数不一致，v1.2 已修正为真实值（11/22/20/3 → 12/24/20/7），功能条目一条未删。

**当前状态汇总**：已完成 62 项、部分完成 1 项（`DEL-02` 保留完整脚本，按需跳过视频录制）、待开发 0 项（截至 2026-12-13，含 P0/P1 专项优化与隔离联调复核；详见 `perf/p0-integration.md`、`perf/p1-integration.md`）。

## v1.1 → v1.2 变更记录

### 新增任务（7 项，不替代任何原有条目）

| 编号 | 为什么新增 |
| :--- | :--- |
| CACHE-00 | 课程原文要求“用 **Memcached** 缓存频繁访问数据”。v1.1 只在阶段3 放了 `CACHE-05 Memcached 可插拔`，存在“必修没落地”的判定风险，故把 Memcached 真实接入提升为阶段1 的 P0 |
| BASE-06 | 答辩现场缺一个“环境自检”入口，DB/Redis/MQ/Neo4j 任一不通时能立刻定位，避免演示翻车 |
| DB-05 | 读写分离缺少“可直接演示的路由证据”，新增只读探针接口，把 `DATABASE()`/节点名暴露出来 |
| DOC-01 | 计划书要求压测报告，v1.1 只有 `LB-06`/`OPS-04` 零散提到，缺独立交付物 |
| DOC-02 | `DB-04` 的“输出演练报告”没有对应任务 |
| DOC-03 | 计划书“瓶颈分析与优化报告”需要独立条目 |
| DOC-04 | `COMP-04` 要证明“每人至少复用 2 个组件”，必须有清单交付物 |

### AC 强化（10 处，只加不减）

`BASE-01`（微服务口径 + 3 实例）、`BASE-02`（基线不破坏既有库）、`BASE-05`（慢SQL/CPU 也要留痕）、`DB-01`（本机模拟的验收口径）、`DB-02`（FOR UPDATE 与事务强制主库要取证）、`LB-06`（补“多用户并发登录”）、`UI-02`（2 秒内跳动要录屏）、`COMP-02`（10 万行压测留痕）、`COMP-04`（指向 DOC-04 清单）、`QA-01`（P0 全绿才可算通过）。

### 状态更新（9 项）

`BASE-02`、`BASE-05`、`API-02`、`API-03`、`UI-01` → 已完成；`BASE-01`、`DB-01`、`DB-02`、`COMP-02` → 部分完成。

---

## 任务看板

### 1. 架构底座、工程与安全 (BASE / API / SEC)

| 编号 | 模块 | 功能名称 | 优先级 | 阶段 | 功能描述 | 验收标准 (AC) | 依赖 | 负责人 | 状态 | 证据/备注 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| BASE-01 | 容器化 | Docker Compose 一键编排 | P0 | 阶段1 | 编写 Dockerfile 与 Compose，配置健康检查与依赖（以容器化+多实例集群满足“微服务+容器云化”课程要求）。 | 一条命令拉起全部服务；3 实例正常启动；日志无报错；**答辩口径固定为“容器化 + 3 无状态实例 + Nginx 前置”**，能被追问服务边界/网关/配置中心时自圆其说。 | | | 已完成 | `docker compose up -d --build` 一条命令拉起：mysql 主从×3(13306/13307/13308)+redis+memcached+rabbitmq+neo4j+backend/backend2/backend3+frontend，全部 Up（3 后端均 healthy）；Nginx upstream 轮询三实例，`X-Upstream` 依次回显 `172.18.0.9/10/11`；`/websocket/mes` 经 Nginx 返回 101；见 Batch7 |
| BASE-02 | 工程 | Flyway 版本化迁移 | P1 | 阶段1 | 废弃独立 init.sql，用 Flyway 管理建表与基础数据。 | 环境重建时表结构与数据自动就绪，可追踪历史版本；**既有库启动只打基线、不改数据**。 | | | 已完成 | V1~V7 迁移（含 V4 MQ Outbox、V5 写探针、V6 图谱事件、V7 图谱 18 个触发器）；空库实测 7 个迁移全部成功，既有库 `baselined version 3`；配套 `scripts/mes-preflight.py` 启动前检查与配置初始化 |
| BASE-03 | 工程 | 降级总闸与配置开关 | P1 | 阶段2 | 提供统一开关，支持一键关闭缓存/读写分离/图库/MQ。 | 演示现场关停组件，业务自动走本地兜底，无需改代码。 | BASE-01 | | 已完成 | `DegradeSwitch` + `DegradeCoordinator`（Redis Hash `mes:degrade:switch`，1s 轮询对齐三实例）；`GET/POST /mes/optimization/degrade`。实测关闭 cache+slaveRead 后 18080/18082/18083 状态一致为 OFF，4 次读全部落主库 `b6ac008eb9ee`，完成后可一键恢复 ON；见 Batch7 |
| BASE-04 | 工程 | 演示数据一键重置 | P1 | 阶段3 | 编写脚本一键清空并注入演示基础数据。 | 1 分钟内完成重置，重复执行结果一致，不破坏版本记录。 | BASE-02 | | 已完成 | `scripts/reset-demo-data.ps1` + `scripts/demo-seed-data.sql`（185 张业务表的基线快照，仅排除 `sys_*/qrtz_*/gen_*/flyway_*`）；实测连续两次重置均为 6.48s / 6.28s，结束后 `wm_sales_order=2`、`pro_workorder=2`、`md_item=1017`、`dv_machinery=5`，`flyway_schema_history` 行数前后均为 1；见 Batch12 |
| BASE-05 | 工程 | 性能基线采集 | P0 | 阶段1 | 改造前采集 QPS、P95、慢 SQL、CPU/内存，形成基线报告。 | 输出基线报告，注明数据量、机器配置、压测脚本；**慢 SQL Top10 与 CPU/内存曲线一并留存**。 | | | 已完成 | `perf/baseline-result.md`：TPS 309.87 / P95 25.53ms / 错误率 0% |
| BASE-06 | 工程 | 环境自检与健康探针 | P2 | 阶段2 | 汇总 DB/Redis/MQ/Neo4j 连通性与版本，提供一个自检端点。 | 一键输出各组件连通状态；故障时明确指出是哪个组件。 | BASE-01 | | 已完成 | `GET /mes/optimization/env/check` 统一按 `mes.mq.enabled` 判断 RabbitMQ（并修复 UReport 占位符拦截导致 MQ 消费者未启用的问题）；隔离联调实测 6 项全通 `6/6 UP`（mysql-master/mysql-slave/redis/memcached/rabbitmq/neo4j），单测 `EnvSelfCheckServiceTest` 通过；见 Batch7、`perf/p0-integration.md`、`perf/p1-integration.md` |
| API-01 | 接口 | OpenAPI / Swagger | P1 | 阶段2 | 引入 Knife4j/SpringDoc 生成 RESTful 接口文档。 | 在线可查阅并调试；覆盖 screen/graph/export/monitor 接口。 | | | 已完成 | Springfox OAS3（`swagger.enabled=true`），`OptimizationController` 增加 `@Api`/`@ApiOperation`；实测 `/prod-api/v3/api-docs` 149 条路径，含 14 条 optimization（screen/cache/db/doc/chart/monitor），Swagger UI 200；见 Batch10 |
| API-02 | 接口 | WebService 演示 | P2 | 阶段3 | 用 CXF 将边缘接口包装为 WebService（条件项；若课程查缺补漏现场验收则必留）。 | 现场可访问 WSDL 并调用成功；不占主线资源。 | | | 已完成 | CXF `/ws` 已发布，Spring Security 放行；P0-06 改为按完整订单号精确查询（前缀与通配符不误匹配），`OrderWebServiceTest`/`OrderCodeLookupTest` 及隔离联调通过 |
| API-03 | 接口 | Java RMI 远程调用演示（新增） | P2 | 阶段3 | 基于 Java RMI（反射/代理机制）暴露轻量只读边缘查询服务与客户端调用演示（如工单/设备状态只读查询）；若第2-3周已单独验收可保留为轻量演示模块。 | RMI Registry 启动正常，客户端远程调用返回真实业务数据，不阻塞核心 HTTP/REST 主线。 | | | 已完成 | `mes.rmi.*` 配置 + `OrderQueryService`；P0-06 改为精确单号查询，`OrderRmiTest` 及隔离联调通过 |
| SEC-01 | 安全 | 企业级安全加固 | P1 | 阶段2 | JWT 越权、SQL 注入/XSS 防护、Actuator 强鉴权、日志脱敏。 | 未授权访问被拦截；敏感配置环境变量化。 | OPS-01 | | 已完成 | 移除 `/druid/**` 匿名放行；新增 `SecurityHeadersFilter`（nosniff/SAMEORIGIN/XSS/Referrer-Policy）与 `TraceIdFilter`；`MaskingMessageConverter` 日志脱敏（启动自检 `password=*** token=***`）；数据源/密钥均为环境变量（`application-druid.example.yml` 不含明文）；见 Batch10 |

### 2. 性能优化：缓存机制 (CACHE)

| 编号 | 模块 | 功能名称 | 优先级 | 阶段 | 功能描述 | 验收标准 (AC) | 依赖 | 负责人 | 状态 | 证据/备注 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| CACHE-00 | 缓存 | Memcached 基础缓存接入 | P0 | 阶段1 | 部署 Memcached 并用它缓存至少一个高频主数据（物料主数据/字典），满足课程“用 Memcached 缓存频繁访问数据”的原文要求。 | Memcached 可连通；命中与回源均有日志；停掉 Memcached 后业务自动回落数据库不报错。 | | | 已完成 | 字典主数据走 `Caffeine → Memcached → DB`；实测 8082 命中 `HIT L2(Memcached)`、8083 回源 DB 日志；`docker stop ktg-memcached` 后自动打 WARN 降级并回源数据库、接口仍 200；见 Batch4 |
| CACHE-01 | 缓存 | L1+L2 两级缓存接入 | P0 | 阶段1 | Caffeine(L1) + Redis(L2)，接入高频查询主数据。 | 基于基线，核心查询 P95 下降 >=40%；命中率看板可查。 | BASE-05 | | 已完成 | 接入设备台账列表与大屏区域聚合；整体 P95 56.32→28.56ms（-49.3%），设备列表 P95 50.24→8.72ms（-82.6%），命中率 99.9%；统计端点 `/mes/optimization/cache/stats`（看板本体归 CACHE-06）；见 Batch4 |
| CACHE-02 | 缓存 | 缓存三大问题防护 | P1 | 阶段3 | 空值/布隆过滤器(穿透)；逻辑过期/SETNX(击穿)；随机 TTL(雪崩)。 | 高并发查无数据，DB 不挂；热点过期瞬间仅一请求回源。 | CACHE-01 | | 已完成 | `MesCacheManager`：① 穿透——空结果写 `###MES_CACHE_NULL###`（默认 59~60s），实测第二次查不存在字典类型返回 `NULL-HIT` 且不回源；② 击穿——同键 `loadLocks` 单飞 + 双检，并发只放行一个回源；③ 雪崩——TTL ±10% 随机抖动；见 Batch7 |
| CACHE-03 | 缓存 | 一致性双删策略 | P0 | 阶段1 | 事务提交后删缓存，核心业务延迟 500ms 二次删除。 | 修改后 1 秒内可见新值；并发无脏读；日志有双删记录。 | | | 已完成 | `MesCacheManager` 新增 `evictAfterCommit`/`clearAfterCommit`：有事务时 `afterCommit` 执行、无事务立即执行；第 1 次删 L1+L2，守护线程延迟 500ms 第 2 次补偿删。设备台账（add/edit/remove/import）与字典（类型/数据增删改）写路径全部接入。实测设备改名后 5/5 轮即时可见（读 21~56ms）；40 次并发写 + 3 读线程 5161 采样，>1s 陈旧 0 条、最大陈旧 0ms；日志 `[cache] 双删 ... 第1次/第2次` 间隔 500ms；压测 P95 28.94ms 无回退；见 Batch5 |
| CACHE-04 | 缓存 | 多级缓存失效广播 | P1 | 阶段3 | Redis Pub/Sub 广播，通知多实例清理 Caffeine。 | 实例 A 改数据，实例 B 的 L1 缓存在 100ms 内失效。 | CACHE-01 | | 已完成 | 新增 `MesCacheInvalidationSubscriber` + `MesCacheBroadcastConfig`，频道 `mes:cache:evict`，按 origin 忽略自身消息；P1-10 修复 L2 回填 L1 时按剩余 TTL 写入（`MesCacheTtlTest` 4/4），并完成三实例（Redis×2 + Memcached×1）交叉增删改实测：15 组并发读均在 **9.93~77.52ms** 收敛、旧值 0 次、双删后复读全一致，详见 `perf/cache-p1.md` 与 `scripts/cache-cross-instance.py` |
| CACHE-05 | 缓存 | Memcached 可插拔 | P1 | 阶段3 | 部署 Memcached，提供 `mes.cache.provider` 无缝切换（PPT 指定推荐缓存工具，若验收检查需保留）。 | 修改配置重启后切换底层，业务不受影响，现场可演示。 | CACHE-01 | | 已完成 | compose 中 `backend3` 单独设置 `MES_CACHE_PROVIDER=memcached`，与 backend/backend2 的 Redis 并存；`/cache/dashboard` 实测 18083 `provider=memcached`、18080 `provider=redis`，业务接口无差异；见 Batch8 |
| CACHE-06 | 缓存 | 预热与命中率看板 | P1 | 阶段3 | 启动时预热；展示命中率、Key 数、内存、热点 Key。 | 看板命中率>=90%，低于 70% 标红；支持手工触发预热。 | OPS-01 | | 已完成 | 启动后后台线程预热大屏聚合（2 省）+87 类字典（日志 `启动预热完成`）；`GET /cache/dashboard` 返回命中率/键数/Redis 内存/热点 Key，`POST /cache/preheat` 手工预热 366ms；静态看板 `cache-dashboard.html` 命中率 <70% 标红；见 Batch8 |

### 3. 性能优化：数据库读写分离 (DB)

| 编号 | 模块 | 功能名称 | 优先级 | 阶段 | 功能描述 | 验收标准 (AC) | 依赖 | 负责人 | 状态 | 证据/备注 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| DB-01 | 读写分离 | MySQL 主从半同步 | P0 | 阶段1 | 一主两从，GTID，ROW 格式 binlog，半同步复制。 | 双线程 Yes；GTID 一致；主库写后从库可查；**本机若无独立实例，须在 AC 中注明“同实例双库模拟 + compose 内真实主从配置”，并给出 `SHOW REPLICA STATUS` 证据或替代说明**。 | | | 已完成 | 容器内真实一主两从：双线程 Yes、GTID `…:1-1065` 三节点一致、半同步 `clients=2`、219 表/23 行数据一致；本机 `j2eedb` 未写入（回滚源） |
| DB-02 | 读写分离 | 动态数据源自动路由 | P0 | 阶段1 | SELECT 走从库。事务内、FOR UPDATE、写后读强制走主库。 | 日志确认路由正确；锁查询不被误路由到从库；**须提供可回放的探针输出与路由日志截图**。 | DB-01 | | 已完成 | `/mes/optimization/db/routing` 4 次读在两从交替，`transactionRead`/`forUpdate` 固定主库；P0-03/04 扩展生产首页工单进度与库存流水列表/导出走从库（经 MySQL `performance_schema` 核实两从均命中），修复 `DataSourceAspect` 代理识别与嵌套恢复及回归脚本按 `host` 断言，`BusinessReadRoutingTest` 与 20 项回归断言通过；见 `perf/p0-integration.md` |
| DB-03 | 读写分离 | 延迟监控与降级 | P1 | 阶段3 | 延迟>2 秒切回主库，恢复后按滞回阈值切回。 | 制造延迟切回无报错；延迟恢复不来回抖动。 | DB-02 | | 已完成 | `ReplicaDelayMonitor` 每 5s `SHOW SLAVE STATUS`：停 slave1 SQL 线程后 `SLAVE1 healthy=false`，4 次读全部落 slave2 `990e51cde596`；再停 slave2 → `allDown=true`，读回退主库 `b6ac008eb9ee`；恢复后连续 2 次健康才重新加入，读请求恢复两从轮询；见 Batch8 |
| DB-04 | 读写分离 | 主库故障演练 | P1 | 阶段3 | 模拟主库宕机，验证半同步降级异步、写失败提示、自动恢复。 | 输出演练报告；页面提示明确；恢复后主从复制正常。 | DB-01 | | 已完成 | 新增 `mes_db_write_probe`（Flyway V5）+ `POST /db/write-probe`、`GET /db/failover/status`。实测：停两从 → 写 1098ms 成功、`Rpl_semi_sync_master_status=OFF`、`no_tx` 0→1；恢复两从 → 88ms、ON、`clients=2`；停主库 → 写 10.0s 返回 HTTP 200 + 中文提示「主库不可写…只能提供从库只读查询」（不再是 60s 阻塞/504），`masterDown=true`、`routing=SLAVE(只读降级)`，`/screen/summary` 仍 200 返回真实数据；恢复主库 → 14s 退出降级、约 55s 从库 `IO/SQL=Yes`、写 7ms、`clients=2`，`mes_db_write_probe` 三节点均 9 行；报告见 DOC-02，过程见 Batch15 |
| DB-05 | 读写分离 | 路由验证探针接口 | P1 | 阶段2 | 提供只读探针接口，返回当前连接实际使用的库名、端口、主机与关键表行数，用于现场证明读写分离生效。 | 连续 N 次读请求能在两个从库间轮询；主库读固定落 master；接口可被评委直接调用。 | DB-02 | | 已完成 | **新增（v1.2）**，`/mes/optimization/db/routing` 实测在两个容器从库（13307/13308）间交替，主库读固定落 13306 |

### 4. 性能优化：负载均衡 (LB)

| 编号 | 模块 | 功能名称 | 优先级 | 阶段 | 功能描述 | 验收标准 (AC) | 依赖 | 负责人 | 状态 | 证据/备注 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| LB-01 | 负载均衡 | 无状态后端多实例 | P0 | 阶段1 | 3 实例，JWT+Redis 共享会话，文件走 MinIO。 | 请求随机落机器，登录态保持。 | BASE-01 | | 已完成 | 三实例实测（8080/8082/8083，8081 被 VMware vmnat 占用）：同一 token 轮询三实例全部 200；新增 `minio` 容器（9000/9001，映射 9100/9101）+ `minio-data` 卷持久化，`/common/upload` 与 `/common/uploads` 在 `minio.enabled=true` 时改写为对象存储，三实例上传同一桶、返回 `http://localhost:9100/lx-mes/...` 公网地址，跨实例 GET 均 200；停 MinIO 时上传返回明确错误 JSON、业务接口不受影响；见 Batch20 |
| LB-02 | 负载均衡 | Nginx 核心代理 | P0 | 阶段1 | 配置 upstream，支持 WebSocket 长连接（Upgrade 头）。 | 大屏保持 1 小时不断开。 | LB-01 | | 已完成 | `docker/lb/nginx.conf`：三实例轮询、`X-Upstream` 回显、`/websocket/` Upgrade + 3600s 超时；实测 `101` 且心跳回 `OK`（1 小时挂机录屏待 UI-02 完成后补） |
| LB-03 | 负载均衡 | 算法切换与限流 | P1 | 阶段2 | 三种算法切换；limit_req 限制高频接口。 | 超阈值返回 429 状态码。 | LB-02 | | 已完成 | `docker/frontend/25-mes-lb.sh` 支持通过 `MES_LB_ALGORITHM` 运行时切换 `round_robin`/`least_conn`/`ip_hash`（非法值阻断启动），`limit_req rate=20r/s burst=40` 返回 429；P0-01/02 完成三种算法 720 次真实后端实测与 720 次慢节点模拟对比（轮询 80/80/80、最少连接 110/110/20、IP 哈希 12/12 来源固定单节点），详见 `perf/lb-comparison.md`、`perf/p0-integration.md` 与 `scripts/lb-compare.py` |
| LB-04 | 负载均衡 | 健康检查与故障摘除 | P1 | 阶段2 | max_fails + /actuator/health。 | 停掉后端实例，Nginx 自动摘除。 | LB-01 | | 已完成 | `docker/frontend/nginx.conf` 三 upstream 均 `max_fails=2 fail_timeout=10s`；停 backend2 后首个请求 `X-Upstream: 172.18.0.11:8080, 172.18.0.9` 自动重试到存活实例，15/15 均 200；13s 后 `.11` 不再出现在 upstream；见 Batch9 |
| LB-05 | 负载均衡 | 定时任务分布式锁 | P1 | 阶段2 | Redisson/SETNX 加锁防多实例重复执行。 | 三台机器同时跑，定时任务仅执行一次。 | CACHE-01 | | 已完成 | `RedisDistributedLock`（SETNX + Lua 比对释放）+ `DistributedJobDemo`（每 30s）；实测同一轮 3 实例仅 1 个 `获取到分布式锁`、2 个 `未获取`，且在 backend2/backend3 间轮转；`GET /job/lock` 可查最后执行实例；见 Batch9 |
| LB-06 | 负载均衡 | 压测脚本与容量报告 | P1 | 阶段3 | 编写 JMeter/k6 脚本进行压测。 | 输出 QPS、P95、错误率报告并留痕；**补多用户测试：30 个账号并发登录，请求分散到 3 实例且登录态保持**。 | LB-03 | | 已完成 | `perf/lb06-multiuser.ps1`：30/30 并发登录成功，150/150 `/getInfo` 成功，X-Upstream 三实例各 50 次；`perf/baseline.ps1` 经 Nginx 20 并发 60s：TPS 322.42、P95 134.99ms、错误率 0%；见 Batch9 |

### 5. 数据展示与前端优化 (UI)

| 编号 | 模块 | 功能名称 | 优先级 | 阶段 | 功能描述 | 验收标准 (AC) | 依赖 | 负责人 | 状态 | 证据/备注 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| UI-01 | 大屏 | 独立大屏界面开发 | P0 | 阶段1 | Vue + ECharts 深色大屏，地图热力与趋势。 | 自适应无错位。 | | | 已完成 | `/screen` 深色大屏，1920×1080 等比缩放，前端构建通过 |
| UI-02 | 大屏 | 秒级数据推送链路 | P0 | 阶段1 | 业务事件 -> Redis Pub/Sub -> WebSocket。 | 后台发货，大屏 <2s 自动跳动；**须录屏或提供时间戳日志作为证据**。 | LB-02 | | 已完成 | `ScreenEventPublisher` → Redis 频道 `mes:screen:event` → 三实例订阅 → `MesWebSocket.pushData` → 大屏 300ms 合并局部刷新；真实 Chrome 联调：MQ 设备遥测事件端到端 **52.4ms** 渲染至大屏顶部（0 额外 HTTP 请求），设备状态变更 **327.0ms** 仅触发 `/screen/production` 局部刷新；历史 WS 毫秒记录见 `perf/ui02-push-verify.txt`，真实浏览器实测见 `perf/p1-integration.md` |
| UI-03 | 大屏 | 断线重连与轮询降级 | P2 | 阶段3 | WS 断开自动重连；失败降级 HTTP 轮询。 | 断网恢复后自动更新。 | UI-02 | | 已完成 | 大屏 `index.vue`：`onclose` 按失败次数 3s→6s→…→30s 退避重连；连续 2 次失败进入 `轮询降级`（10s HTTP 轮询），WS `onopen` 自动停止轮询并恢复推送；`npm run build:prod` 通过；见 Batch9 |
| UI-04 | 前端 | 浏览器端性能优化 | P1 | 阶段2 | 路由懒加载、代码分割、gzip/brotli。 | Lighthouse 首屏提升>=30%。 | | | 已完成 | 根因：`loadView` 用 `require.context` 把全部 views 打进首屏；改为 `import()` 异步上下文后按页面拆 chunk（JS 文件 5→277）；`Editor`（quill）改使用页局部引入；Nginx 加 `gzip_static on` 下发预压缩。首屏 JS 10042KB→2153KB（**-78.6%**），gzip 2931KB→948KB（**-67.7%**，>30% 目标）；登录/首页/列表/树表页实跑正常、控制台无报错；见 Batch17 |
| UI-05 | 大屏 | 数据聚合接口 | P1 | 阶段2 | 大屏查询走 Redis 缓存 + 从库聚合。 | 大屏刷新时主库 QPS 不升高。 | DB-02 | | 已完成 | `GET /screen/summary`（15s 缓存）+ P1-08 新增 `GET /screen/production`（5s 缓存 + `@DataSource(SLAVE)` 从库聚合 KPI/14 天趋势/工单漏斗/设备分布）；前端 `/screen` 已移除 4 张明细表全量分页拉取，真实 Chrome 验证仅请求 `production` 与 `region` 两项汇总且 `console_errors=0`，前端单测 `scripts/tests/screen-aggregation.test.cjs` 6/6、Java 单测 `ScreenProductionTest` 3/3 通过；见 `perf/p1-integration.md` |

### 6. 组件复用与工程增强 (COMP / GRAPH / MQ)

| 编号 | 模块 | 功能名称 | 优先级 | 阶段 | 功能描述 | 验收标准 (AC) | 依赖 | 负责人 | 状态 | 证据/备注 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| COMP-01 | 组件 | Log4j2 替换与链路 | P1 | 阶段2 | 异步 JSON 日志，带 TraceId，按天滚动、保留 60 天。 | 按 TraceId 串联全链路；错误单独文件；不破坏原有业务日志。 | | | 已完成 | 父 POM 一处排除 `spring-boot-starter-logging`、引入 `spring-boot-starter-log4j2`，依赖树已无 logback；`log4j2-spring.xml`：console/sys-info/sys-error/sys-json/sys-user 五出口 + Async（2048/1024）+ `TimeBasedTriggeringPolicy` + `Delete age=60d`；JSON 用 `JsonTemplateLayout`，`traceId` 为顶层字段；脱敏重写为 `MaskingRewritePolicy`（作用于事件入口，文本与 JSON 双通道均为 `password=***`）；实测同一 `X-Trace-Id=batch24trace0005` 在 sys-info/sys-error/sys-json 三处命中，三实例均生效；已内置 `backend/ktg-mes/offline-m2/`（预置 4 个 Log4j2 2.17.2 构件及关联 POM 共 2.43MB）+ `scripts/prepare-offline-m2.ps1` + Dockerfile 自动预置，`mvn -o` 离线编译与单测全绿；见 Batch24 |
| COMP-02 | 组件 | POI 流式导出 | P1 | 阶段2 | SXSSFWorkbook 导出 10 万行。 | 指定机器与数据量下，耗时<=30 秒，内存不 OOM；**导出耗时与堆内存变化须留痕**。 | | | 已完成 | `SxssfExportService`（窗口 100 行 + 临时文件压缩）；`GET /mes/optimization/export/sxssf/benchmark?rows=100000` 实测 100000 行 4992ms、文件 5273997 字节（5150KB）、堆内存 225MB→341MB（Δ116MB，最大堆 1482MB），`within30s=true`；同步下载响应头回显 `X-Export-Rows/X-Export-Elapsed-Ms`；见 Batch11 |
| COMP-03 | 组件 | Jackson 全局规范 | P1 | 阶段2 | 统一时间格式、防 Long 精度丢失。 | 接口返回格式统一。 | | | 已完成 | `ApplicationConfig`：时间统一 `yyyy-MM-dd HH:mm:ss`；Long 包装类型→字符串（主键 `"9911"`），分页 `total` 保持数字 5；LocalDate/LocalTime 同步统一；见 Batch10 |
| COMP-04 | 组件 | 选做组件应用 | P1 | 阶段2 | 引入 Commons Lang3、Guava（布隆过滤器/限流），并按小组成员人数补充 Commons IO/Collections4/Codec 等，确保**每人至少复用两个**。 | 代码可检索到实际引用，且与团队成员分工一一对应；**须产出 `DOC-04` 组件复用清单**。 | | | 已完成 | 新增 `ComponentReuseService`：Guava `RateLimiter`（5QPS 令牌桶，30 并发实测 7 放行/23 拒绝）+ `BloomFilter`（10 万容量、误判率 0.1%，`orderId=7` 放行、`999999` 拦截且不回源）+ `Cache`/`Preconditions`/`Splitter`/`Joiner`；Lang3 `StringUtils`/`RandomStringUtils`/`StopWatch`；Commons IO `FileUtils`/`FilenameUtils`；Collections4 `CollectionUtils`；Codec `DigestUtils`；`GET /component/demo` 一次返回 9 项证据（guava 4、lang3 2、io 1、collections4 1、codec 1），三实例一致；见 Batch19 + DOC-04 |
| COMP-05 | 组件 | POI 导入+模板校验 | P1 | 阶段2 | 错误行回写错误报告，合法行入库。 | 上传错误数据有反馈，不报错。 | COMP-02 | | 已完成 | `PoiImportService`：模板列严格校验、订单编号格式（2 位小写字母+8 位日期+5 位流水）、产品编码存在性、数量/金额/日期逐行校验；实测 5 行导入 2 行成功入库（PREPARE，金额按数量×单价重算）、3 行失败（文件内重复、物料不存在、编号/数量/日期格式错误），错误报告 xlsx 3738 字节可下载；见 Batch11 |
| COMP-06 | 前端 | 前端通用组件复用 | P2 | 阶段3 | 抽取 SearchForm, ProTable 等通用组件。 | 减少重复代码，至少复用 3 处。 | | | 已完成 | 新增 `MesSearchForm`（查询区，内置查询/重置、兼容 `resetForm`）与 `MesProTable`（表格+分页，`$attrs/$listeners` 透传）；全局注册后在 `md/unitmeasure`、`md/itemtype`、`dv/machinerytype` 3 页复用（查询区与表格各 3 处），页面回归无报错；见 Batch17 |
| COMP-07 | 组件 | 大文件异步导出任务 | P1 | 阶段2 | 10 万行转异步任务，前端轮询进度，MinIO 下载。 | 超时阻塞问题解决，可下载结果文件。 | COMP-02 | | 已完成 | `AsyncExportService` + `AsyncTaskRegistry`（状态写 Redis，跨三实例可查）；实测提交 10 万行任务返回 `EXPORT-…`，轮询进度 70%→100%→DONE 且 `fileReady=true`，下载 5273997 字节 xlsx；结果文件暂存 Redis 1 小时（未接 MinIO 服务，见已知限制）；见 Batch11 |
| GRAPH-00 | Neo4j | 安装配置与约束索引 | P1 | 阶段2 | 容器化安装，建唯一约束与索引。 | 持久化，Cypher 走索引。 | BASE-01 | | 已完成 | `neo4j:5-community` + `neo4j-data` 卷持久化；`POST /mes/optimization/graph/schema` 实测应用 9 条：6 个唯一约束（SalesOrder/Workorder/Batch/Item/Oqc/Shipment）+ 工单状态、质检状态、批次物料 3 个索引；重启容器后节点数据保留；见 Batch13 |
| GRAPH-01 | Neo4j | 业务图谱模型构建 | P1 | 阶段2 | 构建“工单-批次-物料-质检-发货”图谱。 | Cypher 查出批次流转。 | GRAPH-00 | | 已完成 | 模型：MesSalesOrder→MesWorkorder→MesItem、MesBatch→MesItem、MesSalesOrder→MesOqc→MesItem、MesSalesOrder→MesShipment；`GET /graph/batch/pc2026112200001` 返回批次→工单 `gd2026112200001`→订单 `dd2026112200001`、质检 `zj2026112200001`；见 Batch13 |
| GRAPH-02 | Neo4j | 增量数据 ETL 同步 | P2 | 阶段3 | 基于 Outbox 将变更同步至 Neo4j。 | 工单新增，5 秒内生成节点。 | MQ-03 | | 已完成 | Flyway V6 `mes_graph_sync_event` + P1-09 新增 Flyway V7（18 个触发器覆盖订单/工单/批次/物料/质检/发货 6 张表 INSERT/UPDATE/DELETE）+ `GraphChangeWriter`/`GraphWriteLock`/`GraphIncrementalSyncService`；隔离实测（`scripts/tests/graph-p1.py`）：事务回滚 0 泄漏、乱序子先父后 1.90s 收敛（7 节点 7 关系）、改码与关系替换 1.11s、删质检与发货保留共享物料 0.35s、清理对账 19 条事件全 `DONE`；见 Batch16 与 `perf/p1-integration.md` |
| GRAPH-03 | Neo4j | 可视化与故障回退 | P2 | 阶段3 | 力导向图；宕机降级查 MySQL。 | 降级返回结构与图查询同构，前端不报错。 | GRAPH-01 | | 已完成 | `GET /graph/overview` 返回 46 节点/33 关系；静态力导向页 `graph-dashboard.html` 已部署（支持拖拽、点击高亮、批次溯源）；`docker stop ktg-neo4j` 后批次链路与总览自动回退 MySQL，字段同构（46 节点/31 关系），`fallbackReason` 明确提示；见 Batch13 |
| GRAPH-04 | Neo4j | 全量迁移初始化 | P1 | 阶段2 | 首次全量导入核心数据。 | 节点/关系数量与 MySQL 对账一致。 | GRAPH-01 | | 已完成 | `POST /graph/import` 耗时 2620ms：MySQL 与 Neo4j 计数完全一致（订单 2、工单 2、批次 19、物料 17、质检 4、发货 2），`reconciled=true`；关系 7 类共 33 条（GENERATES_WORKORDER 2、PRODUCES_ITEM 2、PRODUCES_BATCH 2、OF_ITEM 19、HAS_OQC 2、INSPECTS_ITEM 4、HAS_SHIPMENT 2）；见 Batch13 |
| GRAPH-05 | Neo4j | 知识与业务图谱隔离 | P2 | 阶段2 | 利用 Label 隔离现有知识库和新建业务图谱。 | 业务数据不污染知识库检索。 | GRAPH-01 | | 已完成 | 业务节点统一 `Mes*` 标签，全量导入仅 `MATCH (n) WHERE n:Mes* DETACH DELETE n`，不触碰知识库 `KbEntity`；知识库检索仍按原有命名空间过滤，业务标签不参与；见 Batch13 |
| MQ-01 | 消息 | 异步链路改造 | P1 | 阶段2 | 订单确认投递 MQ 异步生成工单，含补偿机制。 | 接口响应降至 200ms，下游失败有重试。 | BASE-01 | | 已完成 | Outbox 落库即返回：实测 HTTP 57ms、服务端 45ms（稳定场景）；订单 7 异步生成工单 1 张、OQC 1 张、发货通知 1 张；消费失败按 0.5s/1s/2s 重试 3 次；见 Batch14 |
| MQ-02 | 消息 | 幂等与死信处理 | P1 | 阶段2 | Redis SETNX 防重复；死信队列人工补偿。 | 重复投递仅新增一条记录。 | MQ-01 | | 已完成 | 重复投递同一 `messageId` 后 `mes_mq_consume_log` 仍只有 1 条（唯一键 + Redis 占位）；`/demo/fail` 重试 3 次进入 `mes.order.dlq`（实测 3 条），`/demo/fail/recover` + `/dlq/replay` 后 DLQ 归 0、消息状态 DONE；见 Batch14 |
| MQ-03 | 消息 | Outbox 可靠投递 | P1 | 阶段3 | 保证业务成功消息绝对不丢。 | 断网恢复后，积压消息成功消费。 | MQ-01 | | 已完成 | 停 `ktg-rabbitmq` 后提交订单确认：服务端 25ms 返回，Outbox `failed=1` 持续重试；恢复后 T+24s 消息 DONE，订单 6 转 PRODUCING 并生成工单；`/mq/outbox` 可查积压与重试状态；见 Batch14 |
| MQ-04 | 消息 | 设备事件大屏推送 | P2 | 阶段3 | 打通 `iot.original.mes` 到 WebSocket 大屏。 | 设备状态秒级展示。 | UI-02 | | 已完成 | `/mq/device/event` 发布设备事件 → RabbitMQ `iot.original.mes` → Redis 广播 → WebSocket；实测客户端收到 `{"type":"device","action":"mq","data":{"deviceCode":"EQ-001","status":"RUNNING","temperature":36.8}}`，大屏头部显示设备事件；见 Batch14 |

### 7. 智能运维、质量保证与交付 (OPS / QA / DEL / DOC)

| 编号 | 模块 | 功能名称 | 优先级 | 阶段 | 功能描述 | 验收标准 (AC) | 依赖 | 负责人 | 状态 | 证据/备注 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| OPS-01 | 运维 | 基础监控接入 | P1 | 阶段2 | Actuator + Prometheus + Grafana。 | 展示 JVM、QPS、Druid 连接池状态。 | BASE-01 | | 已完成 | 离线仓库无 actuator/micrometer，改用 JDK MXBean + 自建采集：`GET /mes/optimization/metrics`（Prometheus 文本，JVM 堆/线程/GC/uptime、`mes_http_qps_10s`、Druid active/idle/wait/connect/error）与 `/monitor/metrics`（JSON）；实测 20 次订单查询后 `totalRequests=22`、`qpsLast10s=2`、`topPaths` 统计订单列表 20 次，Druid 主库/两从库 3 个池全部上报；见 Batch12 |
| OPS-02 | 运维 | 慢 SQL 与延迟告警 | P1 | 阶段2 | 拦截 >1s 慢 SQL 展示 Top10；延迟告警。 | 面板高亮展示；记录慢日志。 | OPS-01 | | 已完成 | Druid StatFilter `slow-sql-millis=1000` + `log-slow-sql=true`；`GET /monitor/slow-sql?top=10` 返回 `thresholdMs=1000,totalSql=29,slowSqlCount=1`，Top1 为 `SELECT SLEEP(?)` 1201ms（由 `POST /monitor/slow-sql/probe?seconds=1.2` 现场采样），同时 `sys-error.log` 写入 `slow sql 1201 millis`；见 Batch12 |
| OPS-03 | 运维 | 日志分析平台 | P1 | 阶段3 | 按 traceId/接口/错误码检索，输出 TopN。 | 快速定位错误及慢请求。 | COMP-01 | | 已完成 | `LogAnalysisService` 读 `sys-info.log/sys-error.log` 尾部 2MB；`LogAggregationService` 经 `MES_LOG_PEERS` 内网拉取另外两个实例的 `/monitor/logs/local-search`，合并后返回；实测 18000 请求 `/monitor/logs/search?traceId=0ba19dd7d62d4996` 命中 1 行，`instances` 显示 local + backend + backend2 三实例均 UP（共扫描 391 行）；`/monitor/logs/top?type=traceId` 输出 traceId 排行，`type=error` 输出错误 TopN；见 Batch12 |
| OPS-04 | 运维 | 瓶颈分析与优化报告 | P1 | 阶段4 | 压测前后对比，JVM/慢 SQL/火焰图分析报告。 | 输出正式文档，包含优化结论。 | LB-06 | | 已完成 | `OPS-04-瓶颈分析与优化报告-V1.0.md`：整站 P95 56.32→28.56ms（-49.3%）、TPS 243.82→337.36（+38.4%）、设备列表 P95 -82.6%、首屏 gzip -67.7%；含四层瓶颈定位（接口/SQL/JVM/链路）、优化措施表、运行态 JVM+Druid 抽样；已补齐 JDK 21 JFR 火焰图 Sidecar（`docker/profiler/`、`docker-compose.yml` `profiler` profile、`scripts/capture-jfr-flamegraph.ps1`）并在本机 JDK 21 JFR 录制上验证输出 `.folded`/交互式火焰图 HTML/Top20 热点报告；见 Batch18 |
| OPS-05 | 运维 | 告警通知渠道 | P1 | 阶段3 | 对接飞书/邮件 Webhook，超阈值自动触达。 | 制造告警可收到飞书/邮件通知。 | OPS-02 | | 已完成 | `AlertNotifyService` + `SmtpMailClient` + `GET /alert/status`、`POST /alert/test`、`POST /alert/check`；飞书文本 Webhook + 零依赖 SMTP 邮件双通道（支持 SSL/STARTTLS/`AUTH LOGIN`）+ Redis 冷却键三实例去重；实测飞书通知 200（51ms）、慢 SQL 1203ms 触发 P2、停 slave1 SQL 线程触发 P1，补齐 `AlertNotifyServiceTest` 3 项本地 Mock SMTP/Webhook 双通道与冷却单测通过；未配置通道时降级 WARN 日志；见 Batch18 |
| QA-01 | 测试 | 核心链路测试回归 | P1 | 阶段3 | 针对 P0/P1 功能编写用例并回归。 | 通过率 100%，无阻断级缺陷；**P0 未全部完成时不得判定为通过**。 | 全部 P0 | | 已完成 | `scripts/regression-core.ps1` 自动化回归 28 项（BASE/CACHE/DB/LB/UI/API/SEC/MQ/COMP/GRAPH/OPS）：**28/28 通过，通过率 100%**；P0 前置条件已满足（LB-01 于 Batch20 闭环）；报告 `QA-01-核心链路回归报告-V1.0.md`，见 Batch21 |
| QA-02 | 测试 | 既有业务回归 | P1 | 阶段3 | 专项回归：AI 助手、人脸登录、知识库/RAG（不含小程序）。 | 核心既有功能不受新架构影响。 | QA-01 | | 已完成 | 离线 `mvn test`：`ktg-mes` 231 项 + `ktg-system` 6 项全部通过（失败 0），并修复 `ScreenRegionServiceTest` 与构造参数不同步导致的 testCompile 失败；接口冒烟：AI 工具目录 8 个工具、知识库列表 200、`/faceLogin` 匿名路由与参数校验正常；报告 `QA-02-既有业务回归报告-V1.0.md`，见 Batch21 |
| DOC-01 | 交付 | 压测与性能对比报告 | P1 | 阶段4 | 整理改造前后的 TPS/P50/P95/P99/错误率，逐项标注优化点与提升幅度。 | 每项 P0 优化都有“改造前 → 改造后”成对数据；结论可复现。 | BASE-05 | | 已完成 | **新增（v1.2）**，`DOC-01-压测与性能对比报告-V1.0.md`：整站 TPS 243.82→340.11（+39.5%）、P95 56.32→28.94ms（-48.6%）、P99 104.41→46.89ms（-55.1%）；11 项 P0 逐项成对数据（CACHE-00/01/03、DB-01/02、LB-01/02、UI-01/02、UI-04、COMP-02）+ 复现命令；见 Batch22 |
| DOC-02 | 交付 | 主从故障演练报告 | P1 | 阶段4 | 记录 DB-04 的演练步骤、现象、日志与恢复结论。 | 含时间线、截图/日志、恢复后复制状态。 | DB-04 | | 已完成 | **新增（v1.2）**，`DOC-02-主从故障演练报告-V1.0.md`：12 步时间线 + 原始 JSON/日志 + 恢复后 `IO/SQL=Yes`、`clients=2`、三节点 9 行 |
| DOC-03 | 交付 | 优化总结与瓶颈分析 | P1 | 阶段4 | 汇总架构改造、瓶颈定位方法（火焰图/慢 SQL）与优化结论。 | 正式文档，含架构图与关键指标表。 | OPS-04 | | 已完成 | **新增（v1.2）**，`DOC-03-优化总结与瓶颈分析-V1.0.md`：mermaid 总体架构图（三实例/Nginx/双级缓存/一主两从/Redis 广播/MQ/Neo4j/MinIO）+ 13 项关键指标表 + 四层瓶颈定位法（接口/SQL/JVM/链路）+ B1~B6 瓶颈清单 + 4 个问题复盘 + 遗留建议；见 Batch22 |
| DOC-04 | 交付 | 组件复用清单 | P1 | 阶段4 | 成员 → 组件 → 引用类/方法 → 代码位置，逐人核对至少 2 个。 | 每人>=2 个可检索引用；与分工表一致。 | COMP-04 | | 已完成 | **新增（v1.2）**，`DOC-04-组件复用清单-V1.0.md`（已修订 V1.1）：替换占位姓名为真实 4 位成员（莫贵赐 3 个、杨富强 3 个、王涵 2 个+前端 2 个、范子腾 2 个），全部按独立第三方组件计数且附代码行号与 grep 关键字，明确区分 Git/文档证据与团队认领分工 |
| DEL-01 | 交付 | 答辩海报 | P1 | 阶段4 | 包含架构图、指标、技术栈。 | 答辩前定稿，排版精美。 | 全部 | | 已完成 | `DEL-01-答辩海报.html`（自包含，A2 纵向 420×594mm）+ 打印版 `DEL-01-答辩海报-A2.pdf`：架构 SVG（接入/Nginx/三实例/双级缓存/动态数据源/主从/中间件）、8 项关键指标、五条优化主线、完成度进度条；Edge 无头打印实测 **1 页 / MediaBox 1191×1684pt（A2）**，内容总高 594mm 与版面零溢出；见 Batch23 |
| DEL-02 | 交付 | 讲解视频录制 | P1 | 阶段4 | 3~5 分钟演示：架构、故障演练、大屏、压测对比。 | 画质清晰，表达流畅。 | 全部 | | 部分完成 | 按团队确认暂不录制视频成片；已交付可直接照读的 `DEL-02-讲解视频脚本-V1.0.md`（1080p/30fps 参数、5 分钟预演清单、10 段分镜表、4 分 30 秒口播稿与自检表） |

---

## 附录 A：课程要求 → 条目对照（自查用）

| # | 课程要求（PPT 原文口径） | 基础达标条目 | 超额部分条目 | 状态 |
| :--- | :--- | :--- | :--- | :--- |
| 1 | 用 Memcached 缓存频繁访问数据，写库后更新缓存 | CACHE-00、CACHE-03 | CACHE-01、02、04、05、06 | 已完成 |
| 2 | 一主一从、主从实时同步、写主读从 | DB-01、DB-02 | DB-03、DB-04、DB-05 | 已完成 |
| 3 | 多个 Tomcat + Nginx 轮询/最少连接/IP 哈希 + 多用户测试 | LB-01、LB-02、LB-03 | LB-04、LB-05、LB-06 | 已完成 |
| 4 | WebSocket + Vue + ECharts 实时大屏，尽量用地图 | UI-01、UI-02 | UI-03、UI-04、UI-05 | 已完成 |
| 5 | 必做 Log4j2/POI/Jackson，选做至少两个 | COMP-01、COMP-02、COMP-03 | COMP-04~07、DOC-04 | 已完成 |
| 6 | 安装 Neo4j、迁移关系数据、混合读写 | GRAPH-00、GRAPH-01、GRAPH-04 | GRAPH-02、GRAPH-03、GRAPH-05 | 已完成 |
| 7 | 增强：RabbitMQ 异步 | MQ-01 | MQ-02、MQ-03、MQ-04 | 已完成 |
| 8 | 增强：微服务 + 容器云化 | BASE-01 | LB-01、BASE-06 | 已完成 |
| 9 | 增强：日志分析 + 性能瓶颈分析 | COMP-01、OPS-01、OPS-02 | OPS-03、OPS-04、OPS-05、DOC-01~03 | 已完成 |

## 附录 B：下一批执行顺序（P0 优先）

1. `CACHE-00` Memcached 基础接入（补课程点名项，骨架可被 CACHE-01 复用）
2. `CACHE-01` L1+L2 两级缓存 + `CACHE-03` 双删一致（缓存 P0 成对完成）
3. `LB-01` 3 实例无状态 + `LB-02` Nginx upstream/WS（负载均衡 P0）
4. `UI-02` Redis Pub/Sub → WebSocket 秒级推送（大屏 P0 闭环）
5. `BASE-01` 真正 `docker compose up` 验证（补齐唯一未跑通项的 P0）
6. 以上 5 项绿灯后，才进入阶段 2（`DB-03~05`、`COMP-01~03`、`OPS-01/02`）

> 执行原则沿用 v1.1：**阶段 1 的 P0 未全绿之前，不投入图数据库与复杂组件**；进度落后时启用 `BASE-03` 降级总闸，并裁剪非必检 P2 保交付。
