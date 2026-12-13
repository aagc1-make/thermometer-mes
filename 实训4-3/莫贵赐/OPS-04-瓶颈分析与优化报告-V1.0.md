# 瓶颈分析与优化报告（OPS-04）

> 项目：红外测温枪 MES 智能制造系统（v3.8.2）
> 编写：莫贵赐　日期：2026-12-13　分支：`sync/feat-20261206`
> 定位口径：接口 P95/吞吐 + Druid 慢 SQL + JVM 运行指标 + 缓存/数据库/前端链路专项数据
> 数据来源：`perf/baseline-result.md`、`perf/cache-before.md`、`perf/cache-after.md`、`perf/lb06-capacity-result.txt`、Batch1~18 测试文档、`DOC-02-主从故障演练报告-V1.0.md`

## 1. 结论摘要

| 优化项 | 改造前 | 改造后 | 变化 |
| :--- | :--- | :--- | :--- |
| 整站 P95（10 并发 45s，直连 8080） | 56.32 ms | 28.56 ms | **-49.3%** |
| 整站 TPS（同上） | 243.82 | 337.36 | **+38.4%** |
| 设备台账列表 P95 | 50.24 ms | 8.72 ms | **-82.6%** |
| 大屏区域聚合 P95 | 30.26 ms | 9.17 ms | **-69.7%** |
| 读写分离探针 P95 | 89.56 ms | 45.98 ms | **-48.7%** |
| 错误率 | 0% | 0% | 持平 |
| 前端首屏 JS（原始 / gzip） | 10042 KB / 2931 KB | 2153 KB / 948 KB | **-78.6% / -67.7%** |
| 10 万行 Excel 导出 | — | 4992 ms / 5.03 MB / 堆 Δ116 MB | 30 秒目标内完成 |
| 工单新增 → Neo4j 可查 | — | 2.14 s | 5 秒目标内 |

**核心结论**：本项目的主要瓶颈不在 CPU，而在“每次请求都回源数据库”和“首屏加载全部前端资源”。通过 L1+L2 多级缓存、一主两从读写分离、Nginx 三实例负载均衡与路由懒加载/代码分割，整站 P95 降低约一半、TPS 提升约四成，且错误率保持 0%；数据库单点风险通过主从故障演练与告警通道补齐。

## 2. 压测环境与方法

| 项 | 值 |
| :--- | :--- |
| 执行机 | JUSTYOUNG / 16 vCPU / Windows + PowerShell 压测脚本（`perf/baseline.ps1`、`perf/k6-baseline.js`） |
| 被测环境 | Docker Compose：MySQL 一主两从、Redis、Memcached、RabbitMQ、Neo4j、后端 3 实例、Nginx |
| 基线口径 | 10 并发用户、持续 45 秒、直连后端 8080，接口覆盖设备/工单/反馈/库存/大屏/路由探针 |
| 容量口径 | 经 Nginx 18000、20 并发、60 秒（LB-06） |
| 指标采集 | 脚本统计 TPS/P50/P95/P99/错误率；服务端 `/monitor/metrics` 采 JVM、HTTP QPS、Druid 连接池 |

> 说明：两轮采集使用同一脚本、同一接口组合与同一数据量，具备可比性；`baseline-result.md`（309.87 TPS）为最早的全新环境基线，`cache-before/cache-after` 为缓存改造前后的成对数据，本报告统一以成对数据计算提升幅度。

## 3. 瓶颈定位方法

离线环境无法安装 async-profiler，容器为 JRE 精简镜像（无 `jcmd`/`jstack`/JFR attach 能力），因此未产出标准火焰图，改用**等价的四层定位法**：

1. **接口层**：按接口拆分 P50/P95/P99，找出拖尾接口（`perf/baseline.ps1` 输出分接口表）。
2. **SQL 层**：Druid `StatFilter`（`slow-sql-millis=1000`、`log-slow-sql=true`）采集慢 SQL TopN，`GET /mes/optimization/monitor/slow-sql` 展示。
3. **JVM 层**：`GET /mes/optimization/monitor/metrics` 采集堆使用率、GC 次数/耗时、线程数、HTTP QPS、Druid active/idle/wait/error。
4. **链路层**：缓存命中率（`/cache/dashboard`）、主从延迟（`/db/replica`）、路由落库（`/db/routing`）、前端首屏体积与 gzip 下发。

**定位到的真实瓶颈**：

| 编号 | 瓶颈 | 证据 | 影响 |
| :--- | :--- | :--- | :--- |
| B1 | 热点主数据每次回源 MySQL | 改造前设备列表 P95 50.24ms，与库存/工单列表同量级 | 数据库 QPS 随并发线性上涨 |
| B2 | 读请求全部压主库 | 基线仅单数据源，无读写分离 | 主库 CPU/连接数成为上限 |
| B3 | 单实例承载 | 基线只有 8080 一个后端 | 无法水平扩展，故障即整体不可用 |
| B4 | 前端首屏打包全部 views | `require.context` 把全部页面打进 app chunk，单文件 4.3MB | 首屏 gzip 2931KB，弱网打开慢 |
| B5 | 大文件导出全量驻留堆 | 普通 Workbook 10 万行易 OOM | 导出功能不可用于生产 |
| B6 | 无告警触达 | 慢 SQL/延迟只在面板可见 | 故障发现依赖人工盯屏 |

## 4. 优化措施与效果

### 4.1 缓存（CACHE-00~06）

- 两级缓存：Caffeine（L1）+ Redis/Memcached（L2），可插拔提供者；空值缓存防穿透、TTL ±10% 抖动防雪崩、同键单飞防击穿、`afterCommit` 双删保一致、启动预热 + 命中率看板。
- 实测（10 并发 45s 成对数据）：TPS 243.82 → 337.36（+38.4%），P95 56.32 → 28.56ms（-49.3%）；设备列表 P95 50.24 → 8.72ms（-82.6%），大屏区域 30.26 → 9.17ms（-69.7%）。
- 一致性：40 次并发写 + 3 读线程采样 5161 条，陈旧 >1s 记录 0 条，最大陈旧 0ms。

### 4.2 数据库读写分离（DB-01~04）

- 一主两从半同步复制，动态数据源按方法/注解路由；事务内读与 `FOR UPDATE` 强制主库。
- `/db/routing` 实测：4 次读在两个从库交替，主库读、事务读、锁读固定落 master。
- 延迟监控：超过 2s 或复制线程停止即摘除从库，恢复采用 2 次连续健康的滞回判定；本次从库演练停 SQL 线程后仅 SLAVE1 被摘除，读流量无感切换到 SLAVE2，恢复后自动重新加入。
- 主库故障演练（DOC-02）：主库宕机时写请求 10.0s 内返回明确中文提示，读请求降级到从库，大屏仍 200；恢复后 14s 退出降级，约 55s 从库 `IO/SQL=Yes`。

### 4.3 负载均衡（LB-02~06）

- Nginx upstream 轮询三实例、`/websocket/` Upgrade 透传、`limit_req 20r/s burst=40`、`max_fails=2 fail_timeout=10s` 故障摘除。
- 容量实测（经 Nginx、20 并发、60s）：TPS 322.42、P95 134.99ms、错误率 0%；30 账号并发登录 30/30，150 次请求三实例各 50 次。

### 4.4 前端性能（UI-04）

- 根因：`loadView` 使用 `require.context` 探测页面，webpack 将全部 views 同步打入首屏。
- 措施：改为 `() => import()` 异步上下文按页面拆 chunk；quill 编辑器改使用页局部引入；Nginx `gzip_static on` 下发预压缩文件。
- 效果：首屏 JS 10042KB → 2153KB（-78.6%），gzip 2931KB → 948KB（-67.7%），JS 文件数 5 → 277，首屏仅加载 3 个。

### 4.5 组件与大文件（COMP-02/07）

- SXSSF 流式导出（窗口 100 行 + 临时文件压缩）：10 万行 4992ms、文件 5273997 字节、堆内存 225MB → 341MB（Δ116MB），30 秒目标内完成且未 OOM。
- 异步导出：任务状态存 Redis（1 小时 TTL），跨三实例可轮询进度并下载结果。

### 4.6 同步与可观测性（GRAPH-02、OPS-01~05）

- 图谱增量：Outbox 事件 + `create_time` 水位补扫 + 1s 抢占消费，工单新增 2.14s 可在 Neo4j 查到节点；Neo4j 停服不影响业务与 MQ，恢复后一键补跑。
- 监控：Prometheus 文本 + JSON 指标；慢 SQL TopN；跨三实例日志聚合（traceId 检索）。
- 告警（本次新增 OPS-05）：飞书 Webhook + Redis 冷却去重，慢 SQL/从库延迟超阈值自动触达，实测 Webhook 200（后端耗时 8~51ms）、冷却期内不重复推送。

## 5. 当前运行态抽样（2026-12-13 15:32，backend 实例）

```json
{
  "jvm": {"heapUsedBytes": 418184784, "heapMaxBytes": 1553989632, "nonHeapUsedBytes": 197101688,
          "threadsLive": 208, "threadsPeak": 212, "gcCount": 77, "gcTimeMs": 497, "uptimeSeconds": 241},
  "http": {"totalRequests": 32, "serverErrors": 0, "qpsLast10s": 0, "qpsLast60s": 0},
  "druid": [
    {"name": "mysql-master:3306", "active": 0, "idle": 5, "maxActive": 20, "waitThreads": 0, "connectCount": 827, "errorCount": 0},
    {"name": "mysql-slave1:3306", "active": 0, "idle": 5, "maxActive": 20, "waitThreads": 0, "connectCount": 45, "errorCount": 0},
    {"name": "mysql-slave2:3306", "active": 0, "idle": 5, "maxActive": 20, "waitThreads": 0, "connectCount": 44, "errorCount": 0}
  ]
}
```

- 堆使用 418MB / 1482MB（约 28%），GC 77 次累计 497ms，三连接池 `waitThreads=0`、`errorCount=0`，说明缓存与连接池配置仍有余量，当前瓶颈已不在数据库连接。
- 慢 SQL 面板：阈值 1000ms，共采集 36 条 SQL，仅探针 `SELECT SLEEP(?)`（1203ms）入选，无业务 SQL 超阈值。

## 6. 优化结论

1. **缓存是收益最高的改造**：整站 P95 下降约一半，热点列表接口 P95 降幅超过 80%，且通过空值/抖动/单飞/双删把一致性风险控制在 1 秒内。
2. **读写分离把读压力从主库移走**，配合延迟摘除与主库故障降级，数据库单点不再导致整体不可用。
3. **Nginx 三实例 + 无状态会话**让容量可水平扩展；LB-06 在 20 并发下仍保持 0 错误，P95 134.99ms 的主要来源是经代理与限流后的排队，而非服务端计算。
4. **前端首屏体积是体验瓶颈的决定因素**：懒加载后 gzip 体积下降 67.7%，是投入产出比最高的一次性改动。
5. **大文件导出必须流式 + 异步**：SXSSF 把 10 万行导出的堆增量控制在百 MB 级，异步任务把长耗时从请求线程剥离。
6. **可观测性与告警闭环**：指标、慢 SQL、日志聚合、Webhook 告警形成“发现—定位—触达”闭环，本次告警演练三类通知（测试/慢 SQL/从库异常）均实际送达。

## 7. 遗留问题与后续建议

| 项 | 现状 | 建议 |
| :--- | :--- | :--- |
| 火焰图 | 已补齐基于 `eclipse-temurin:21-jdk` 的 `profiler` Sidecar（共享 `backend` PID 与 `/tmp`）、`JfrFlameGraphGenerator.java` 及 `scripts/capture-jfr-flamegraph.ps1` | 压测窗口执行 `docker compose --profile profiler run --rm profiler 30 mes-cpu` 或本机 `-Mode local` 即可直接产出 `.jfr`、`.folded`、交互式 `-flamegraph.html` 与 `-hotspots.md` |
| Element UI 体积 | 整包引入约 675KB（gzip 166KB） | 引入 `babel-plugin-component` 按需注册 |
| 静态资源压缩 | 仅 gzip | 换带 brotli 模块的 Nginx 下发 `.br` |
| 对象存储 | 上传仍落本地 `upload`（LB-01 部分完成） | 部署 MinIO 并切换上传/下载链路 |
| 日志组件 | 已替换为 Log4j2（2.17.2），启用 JSON 与 traceId（Batch24 闭环） | 后续可接 Loki/ELK 采集 `sys-json.log` |
| 回归测试 | QA-01/02 未执行 | 按 WBS 用例集完成核心链路与既有业务回归 |

## 8. 数据索引

| 数据 | 文件 |
| :--- | :--- |
| 性能基线（309.87 TPS） | `perf/baseline-result.md` |
| 缓存改造前/后成对数据 | `perf/cache-before.md`、`perf/cache-after.md` |
| 缓存一致性验证 | `perf/cache03-after.md` |
| Nginx 容量与多用户 | `perf/lb06-capacity-result.txt`、`perf/lb06-multiuser-result.json` |
| 主从故障演练 | `实训4-3/莫贵赐/DOC-02-主从故障演练报告-V1.0.md` |
| 各功能实测取证 | `实训4-3/莫贵赐/测试文档-优化功能-Batch1~18-V1.0.md` |
| 功能清单与状态 | `实训4-3/莫贵赐/红外测温枪MES系统-WBS功能清单-v1.2.md` |
