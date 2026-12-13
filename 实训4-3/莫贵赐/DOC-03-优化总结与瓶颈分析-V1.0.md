# 优化总结与瓶颈分析（DOC-03）

> 项目：红外测温枪 MES 智能制造系统（v3.8.2）
> 编写：莫贵赐　日期：2026-12-13　分支：`sync/feat-20261206`
> 文档定位：面向答辩与验收的**总纲性技术文档**——讲清“改了什么、为什么这么改、瓶颈怎么定位、最终收益多少、还留什么问题”。
> 配套数据：`DOC-01-压测与性能对比报告-V1.0.md`（成对压测数据）、`OPS-04-瓶颈分析与优化报告-V1.0.md`（逐层定位过程）、`DOC-02-主从故障演练报告-V1.0.md`（故障演练）。

## 1. 优化目标与范围

课程计划书要求“基础达标 → 超额完成”，本项目的优化范围收敛为四类共 12 个技术点：

| 类别 | 技术点 | 对应任务 |
| :--- | :--- | :--- |
| 缓存 | Memcached 基础缓存、Caffeine+Redis 两级缓存、穿透/击穿/雪崩防护、双删一致性、跨实例失效广播、预热与看板 | CACHE-00~06 |
| 数据库 | 一主两从半同步、动态数据源路由、延迟监控与降级、路由探针、主库故障演练 | DB-01~05 |
| 负载均衡 | 三无状态实例、Nginx 代理/算法/限流/健康检查、MinIO 对象存储、分布式任务锁、容量报告 | LB-01~06 |
| 展示与前端 | 独立大屏、秒级推送、断线重连与轮询降级、浏览器端性能优化、大屏聚合接口 | UI-01~05 |

外加固件与工程增强：POI 流式导出/导入、Jackson 全局规范、Guava 等选做组件、前端通用组件复用、异步导出任务、Neo4j 图谱、智能运维、消息队列、安全加固。完整 63 项见 WBS v1.2。

## 2. 优化后总体架构

```mermaid
flowchart TB
    U[浏览器 / 大屏 / 移动端] --> NG[Nginx 18000<br/>轮询 + 限流 20r/s + 健康检查]
    NG -->|/prod-api| B1[backend 8080]
    NG -->|/prod-api| B2[backend2 8082]
    NG -->|/prod-api| B3[backend3 8083<br/>cache provider=memcached]
    NG -->|/websocket| WS[WebSocket /websocket/mes]

    B1 & B2 & B3 --> L1[L1 Caffeine]
    L1 --> L2[L2 Redis / Memcached]
    L2 -->|MISS| DS[动态数据源 AbstractRoutingDataSource]
    DS -->|写 / 事务 / FOR UPDATE| M[(MySQL Master 13306<br/>半同步)]
    DS -->|SELECT| S1[(Slave1 13307)]
    DS -->|SELECT| S2[(Slave2 13308)]
    M -.GTID 复制.-> S1
    M -.GTID 复制.-> S2

    B1 & B2 & B3 --> R[(Redis<br/>会话 / 缓存 / 广播 / 锁 / 任务状态)]
    B1 & B2 & B3 --> MQ[(RabbitMQ<br/>Outbox / DLQ)]
    MQ --> B1 & B2 & B3
    B1 & B2 & B3 --> N4J[(Neo4j 7474<br/>业务图谱)]
    B1 & B2 & B3 --> MINIO[(MinIO 9100<br/>对象存储)]
    B1 & B2 & B3 --> MC[(Memcached 11211)]
    R -->|mes:screen:event| WS
    R -->|mes:cache:evict| B1 & B2 & B3
```

架构上有三条必须讲清的边界：

1. **无状态边界**：三实例不持有任何本地状态——会话在 JWT+Redis、文件在 MinIO、定时任务靠 Redis 分布式锁、缓存失效靠 Pub/Sub 广播。
2. **数据访问边界**：所有 SQL 必须经动态数据源；写/事务/`FOR UPDATE` 强制主库，普通 SELECT 走从库，从库不健康自动摘除。
3. **降级边界**：`DegradeSwitch`（Redis Hash + 1s 轮询）可一键关闭缓存与从库读，MQ/Neo4j/MinIO 不可用时业务主链路不受影响。

## 3. 关键指标汇总

| 指标 | 改造前 | 改造后 | 变化 | 出处 |
| :--- | :--- | :--- | :--- | :--- |
| 整站 TPS（10 并发 45s） | 243.82 | 340.11 | +39.5% | `perf/cache-after.md` |
| 整站 P95 | 56.32 ms | 28.94 ms | -48.6% | 同上 |
| 整站 P99 | 104.41 ms | 46.89 ms | -55.1% | 同上 |
| 设备台账列表 P95 | 50.24 ms | 6.61 ms | -86.8% | 同上 |
| 大屏区域聚合 P95 | 30.26 ms | 6.39 ms | -78.9% | 同上 |
| 缓存命中率 | 无 | 99.9% | — | `/cache/dashboard` |
| 写后可见延迟（并发 40 写/3 读） | — | 最大陈旧 0 ms，>1s 记录 0 条 | — | `perf/cache03-verify.txt` |
| 跨实例 L1 失效传播 | — | 15 ms / 21 ms | — | Batch7 |
| 读路由 | 全主库 | 两从轮询，事务/锁读固定主库 | — | `/db/routing` |
| 主库宕机写请求响应 | 60 s 阻塞/504 | 10.0 s 返回明确中文提示，读降级从库 | — | DOC-02 |
| 经 Nginx 容量（20 并发 60s） | — | 322.42 TPS / P95 134.99 ms / 0 错误 | — | `perf/lb06-capacity-result.txt` |
| 前端首屏 JS（原始/gzip） | 10042 KB / 2931 KB | 2153 KB / 948 KB | -78.6% / -67.7% | Batch13 |
| 10 万行导出 | 有 OOM 风险 | 4992 ms / 5150 KB / 堆 Δ116 MB | 30s 内 | Batch11 |
| 大屏推送端到端 | — | 51 ms / 57 ms | — | `perf/ui02-push-verify.txt` |
| 工单新增→Neo4j 可查 | — | 2.14 s | — | Batch18 |

## 4. 瓶颈定位方法

离线环境无法安装 async-profiler，容器镜像为 JRE 精简版（无 `jcmd`/`jstack`/JFR attach），因此采用**等价的四层定位法**，每一层都有可直接调用的端点或日志证据：

| 层 | 手段 | 端点 / 配置 | 能回答的问题 |
| :--- | :--- | :--- | :--- |
| 接口层 | 分接口 P50/P95/P99 + 错误率 | `perf/baseline.ps1` 分接口表 | 哪个接口在拖尾？是计算慢还是排队？ |
| SQL 层 | Druid `StatFilter` 慢 SQL TopN | `slow-sql-millis=1000`、`GET /mes/optimization/monitor/slow-sql`、`sys-error.log` | 是不是慢 SQL？哪条？耗时多少？ |
| JVM 层 | 堆/GC/线程/HTTP QPS/连接池 | `GET /mes/optimization/monitor/metrics`（Prometheus 文本 + JSON） | 是 GC 停顿、线程打满还是连接池等待？ |
| 链路层 | 缓存命中、从库延迟、路由落库、首屏体积 | `/cache/dashboard`、`/db/replica`、`/db/routing`、Nginx 日志与构建产物 | 缓存有没有命中？读落在哪个库？首屏拉了多少资源？ |

### 4.1 定位到的真实瓶颈

| 编号 | 瓶颈 | 证据 | 处置 |
| :--- | :--- | :--- | :--- |
| B1 | 热点主数据每次回源 MySQL | 设备列表 P95 50.24 ms，与库存/工单同量级 | CACHE-01 两级缓存（P95 → 6.61 ms） |
| B2 | 读请求全部压主库 | 基线仅单数据源 | DB-01/02 一主两从 + 路由（探针 P95 → 44.65 ms） |
| B3 | 单实例承载 | 基线只有 8080 | LB-01/02 三实例 + Nginx（30 账号登录 30/30） |
| B4 | 前端首屏打包全部 views | `require.context` 使 app chunk 单文件 4.3 MB，首屏 gzip 2931 KB | UI-04 动态 import 拆包（gzip → 948 KB） |
| B5 | 大文件导出全量驻留堆 | 普通 Workbook 10 万行易 OOM | COMP-02 SXSSF 流式（Δ116 MB） |
| B6 | 无告警触达 | 慢 SQL/延迟只能人工盯面板 | OPS-05 飞书 Webhook + Redis 冷却去重 |

### 4.2 判定原则

1. **先排除资源假象**：JVM 堆 28%、三连接池 `waitThreads=0`、`errorCount=0`，说明瓶颈不在 GC 与连接池，直接排除“加内存/加连接”的错误方向。
2. **再看分接口方差**：同一轮压测里 `db/routing`（89.56 ms）远高于大屏区域（30.26 ms），说明差异来自“是否回源数据库”而不是 CPU。
3. **用链路证据闭环**：缓存命中率 99.9% + 从库轮询命中，证明 B1/B2 已被消除；改造后再压测 P95 减半，形成“假设—取证—验证”闭环。

## 5. 典型问题复盘

### 5.1 事务连接被误路由到从库（DB-02）

- **现象**：带事务的写方法偶发 `1290 The MySQL server is running with the --super-read-only option`。
- **根因**：`DataSourceAspect` 在事务 `doBegin` 取连接时，`TransactionSynchronizationManager.isActualTransactionActive()` 仍为 `false`，切面据此判定“非事务”并把连接绑到了从库。
- **修复**：切面改为“只要方法标注事务就一律压主库”，不再依赖事务激活标志。
- **验证**：`/db/routing` 的 `transactionRead`、`forUpdate` 两项固定返回主库 `b6ac008eb9ee`。

### 5.2 首屏加载全部页面（UI-04）

- **现象**：首屏 gzip 2931 KB，弱网打开慢，Lighthouse 首屏时间不可接受。
- **根因**：`loadView` 用 `require.context` 探测 views 目录，webpack 把全部页面同步打进首屏 chunk。
- **修复**：改为 `() => import()` 异步上下文，按页面拆 chunk；quill 编辑器改使用页局部引入；Nginx 开 `gzip_static`。
- **验证**：JS 文件数 5→277、首屏 gzip 2931→948 KB，登录/首页/列表/树表页实跑无报错。

### 5.3 主库宕机导致写请求 60 秒阻塞（DB-04）

- **现象**：停主库后写接口阻塞到超时（504）。
- **根因**：连接池默认 `maxWait` 过长且无业务层兜底，请求线程全部挂在获取连接上。
- **修复**：缩短获取连接超时并在写失败时返回明确中文提示；`/db/failover/status` 暴露 `masterDown` 与 `routing`；读请求自动降级从库。
- **验证**：写请求 10.0 s 返回提示、`masterDown=true`、`/screen/summary` 仍 200；恢复后 14 s 退出降级、约 55 s 复制恢复、写 7 ms。

### 5.4 缓存与数据库一致性（CACHE-03）

- **现象**：改数据后列表短时间读到旧值。
- **修复**：`afterCommit` 首删 + 500 ms 二次删，配合跨实例 Pub/Sub 清理 L1。
- **验证**：40 次并发写 + 3 读线程、5161 条采样，陈旧 >1 s 记录 0 条，最大陈旧 0 ms。

## 6. 优化结论

1. **性能瓶颈的本质是“重复劳动”**：同一份主数据被每个请求重复查库，所以缓存收益最大；把读流量分到从库、把静态资源按需加载，本质都是“不要做重复的事”。
2. **性能优化必须与一致性/可用性同时收口**：缓存用双删+广播保证 1 s 内可见，读写分离用延迟摘除+故障降级保证不整体不可用，否则性能数字没有工程意义。
3. **可观测性是优化的前提**：四层定位法让“猜瓶颈”变成“查瓶颈”，所有结论都有端点或日志可回放。
4. **前端与后端要一起算账**：后端 P95 减半是 28 ms 级别的收益，而首屏 gzip 降 2 MB 对用户感知的影响更大，二者不可偏废。

## 7. 遗留问题与后续建议

| 项 | 现状 | 建议 |
| :--- | :--- | :--- |
| 火焰图 | JRE 精简镜像无 attach/JFR 能力，未产出标准火焰图 | 构建含 JDK 的 profiler sidecar，或加 `-XX:StartFlightRecording` 在压测窗口采 JFR |
| 日志组件 | 已完成 Log4j2 替换，JSON（`sys-json.log`）与 traceId 已启用（Batch24） | 接入 Loki/ELK 统一采集，补日志告警规则 |
| Element UI 体积 | 整包引入约 675 KB（gzip 166 KB） | 引入 `babel-plugin-component` 按需注册 |
| 静态资源压缩 | 仅 gzip | 换带 brotli 模块的 Nginx 下发 `.br` |
| 压测工具 | PowerShell 自研压测 + k6 脚本 | 引入 JMeter/Gatling 做阶梯加压与更精确的 P99 采样 |
| 多机房 | 单机 Compose | 生产化需引入注册中心/配置中心与跨机房容灾 |

## 8. 附录：证据索引

| 内容 | 文件 / 端点 |
| :--- | :--- |
| WBS 功能清单与状态 | `实训4-3/莫贵赐/红外测温枪MES系统-WBS功能清单-v1.2.md` |
| 压测成对数据 | `实训4-3/莫贵赐/DOC-01-压测与性能对比报告-V1.0.md`、`perf/*.md` |
| 逐层定位过程 | `实训4-3/莫贵赐/OPS-04-瓶颈分析与优化报告-V1.0.md` |
| 主从故障演练 | `实训4-3/莫贵赐/DOC-02-主从故障演练报告-V1.0.md` |
| 组件复用清单 | `实训4-3/莫贵赐/DOC-04-组件复用清单-V1.0.md` |
| 回归测试 | `实训4-3/莫贵赐/QA-01-核心链路回归报告-V1.0.md`、`QA-02-既有业务回归报告-V1.0.md` |
| 各批次实测取证 | `实训4-3/莫贵赐/测试文档-优化功能-Batch1~21-V1.0.md` |
| 运行态自检 | `GET /mes/optimization/env/check`、`/monitor/metrics`、`/cache/dashboard`、`/db/routing` |
