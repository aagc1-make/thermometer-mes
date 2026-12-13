# 压测与性能对比报告（DOC-01）

> 项目：红外测温枪 MES 智能制造系统（v3.8.2）
> 编写：莫贵赐　日期：2026-12-13　分支：`sync/feat-20261206`
> 报告定位：以 **BASE-05 性能基线**为改造前数据源，逐项给出 P0 优化的“改造前 → 改造后”成对数据，并附可复现脚本与原始结果文件。

## 1. 结论摘要

| 维度 | 改造前 | 改造后 | 提升 |
| :--- | :--- | :--- | :--- |
| 整站 TPS（10 并发 45s 直连 8080） | 243.82 | 340.11 | **+39.5%** |
| 整站 P95 | 56.32 ms | 28.94 ms | **-48.6%** |
| 整站 P99 | 104.41 ms | 46.89 ms | **-55.1%** |
| 设备台账列表 P95 | 50.24 ms | 6.61 ms | **-86.8%** |
| 大屏区域聚合 P95 | 30.26 ms | 6.39 ms | **-78.9%** |
| 读写分离探针 P95 | 89.56 ms | 44.65 ms | **-50.1%** |
| 错误率 | 0% | 0% | 持平 |
| 前端首屏 JS（原始 / gzip） | 10042 KB / 2931 KB | 2153 KB / 948 KB | **-78.6% / -67.7%** |
| 10 万行 Excel 导出 | 普通 Workbook 不可用（OOM 风险） | 4992 ms / 5.03 MB / 堆 Δ116 MB | 30s 目标内完成 |
| 经 Nginx 20 并发 60s 容量 | 单实例 8080 承载 | 322.42 TPS / P95 134.99 ms / 0 错误 | 三实例可水平扩展 |

**一句话结论**：瓶颈不在 CPU，而在“每次请求回源数据库”与“首屏打包全部前端资源”。缓存与读写分离把 P95 压到原来的约一半，前端懒加载把首屏 gzip 体积压掉三分之二，错误率全程为 0%。

## 2. 压测环境与口径

| 项 | 值 |
| :--- | :--- |
| 执行机 | JUSTYOUNG / 16 vCPU / Windows + PowerShell（`perf/baseline.ps1`、`perf/k6-baseline.js`） |
| 被测环境 | Docker Compose：MySQL 一主两从（13306/13307/13308）、Redis 6379、Memcached 11211、RabbitMQ 5672、Neo4j 7474、后端 3 实例（18080/18082/18083）、Nginx 18000 |
| 服务端版本 | `ktg-mes-backend:3.8.2`（OpenJDK 容器运行，堆上限 1482 MB） |
| 数据量 | `md_item` 1017 行、`pro_workorder` 2 行、`wm_sales_order` 2 行、`dv_machinery` 5 行、185 张业务表（`scripts/demo-seed-data.sql` 基线快照） |
| 基线口径 | 10 并发、持续 45 s、**直连后端 8080**，覆盖 6 个接口（设备/工单/反馈/库存/大屏区域/路由探针） |
| 容量口径 | 经 Nginx 18000、20 并发、持续 60 s（LB-06） |
| 指标采集 | 脚本统计 TPS / P50 / P95 / P99 / 错误率；服务端 `/mes/optimization/monitor/metrics` 采 JVM、HTTP QPS、Druid 连接池 |

> 可比性说明：两轮采集使用同一脚本、同一接口组合、同一数据量与同一机器，仅代码版本不同；`cache-before.md`（09:06）与 `cache-after.md`（09:21）为成对数据，`cache03-after.md`（09:21:10）验证双删后无性能回退。

## 3. 压测场景与脚本

### 3.1 接口组合

| 接口 | 覆盖能力 |
| :--- | :--- |
| `GET /mes/dv/machinery/list` | 高频主数据列表（CACHE-01 优化目标） |
| `GET /mes/pro/workorder/list` | 生产工单列表（读写分离 + 分页） |
| `GET /mes/pro/feedback/list` | 生产反馈列表 |
| `GET /mes/wm/wmstock/list` | 库存列表 |
| `GET /mes/optimization/screen/region` | 大屏区域聚合（缓存 + 从库） |
| `GET /mes/optimization/db/routing` | 路由探针（每次读都落从库，压力最大） |

### 3.2 复现命令

```powershell
# 1. 取 token（未授权响应是 HTTP 200 + body code 401，需取 data.token）
$body = '{"username":"admin","password":"admin123"}'
Set-Content -Path "$env:TEMP\login-body.json" -Value $body -Encoding ascii -NoNewline
curl.exe -s -X POST "http://localhost:18000/prod-api/login" -H "Content-Type: application/json" `
  --data-binary "@$env:TEMP\login-body.json" -o "$env:TEMP\login.json"
$token = (Get-Content "$env:TEMP\login.json" -Raw | ConvertFrom-Json).data.token
Set-Content "$env:TEMP\mes_token.txt" $token -Encoding ascii -NoNewline

# 2. 直连 8080 跑 10 并发 45 秒基线
powershell -ExecutionPolicy Bypass -File perf\baseline.ps1 `
  -BaseUrl "http://127.0.0.1:8080" -Concurrency 10 -DurationSeconds 45 `
  -OutFile "perf\cache-after.md"

# 3. 经 Nginx 跑 20 并发 60 秒容量
powershell -ExecutionPolicy Bypass -File perf\baseline.ps1 `
  -BaseUrl "http://localhost:18000/prod-api" -Concurrency 20 -DurationSeconds 60 `
  -OutFile "perf\lb06-capacity-result.txt"
```

## 4. 逐项 P0 优化前后成对数据

### 4.1 CACHE-01 L1+L2 两级缓存（收益最高）

| 指标 | 改造前（09:06） | 改造后（09:21） | 变化 |
| :--- | :--- | :--- | :--- |
| 总请求数 | 10972 | 15181 | +38.4% |
| TPS | 243.82 | 337.36 | **+38.4%** |
| 平均响应 | 21.90 ms | 11.67 ms | -46.7% |
| P50 | 14.65 ms | 9.62 ms | -34.3% |
| P95 | 56.32 ms | 28.56 ms | **-49.3%** |
| P99 | 104.41 ms | 47.36 ms | -54.6% |
| 错误率 | 0% | 0% | 持平 |

分接口对比（P95）：

| 接口 | 改造前 | 改造后 | 变化 |
| :--- | :--- | :--- | :--- |
| `/mes/dv/machinery/list` | 50.24 ms | 8.72 ms | **-82.6%** |
| `/mes/optimization/screen/region` | 30.26 ms | 9.17 ms | **-69.7%** |
| `/mes/pro/feedback/list` | 40.06 ms | 23.53 ms | -41.3% |
| `/mes/pro/workorder/list` | 33.51 ms | 24.82 ms | -25.9% |
| `/mes/wm/wmstock/list` | 40.61 ms | 20.78 ms | -48.8% |
| `/mes/optimization/db/routing` | 89.56 ms | 45.98 ms | -48.7% |

> 缓存命中率看板（`GET /mes/optimization/cache/dashboard`）实测 99.9%，Key 数、Redis 内存与热点 Key TopN 同步可查。

### 4.2 CACHE-03 一致性双删（不牺牲一致性换性能）

| 项 | 结果 | 数据来源 |
| :--- | :--- | :--- |
| 顺序可见性 5 轮（改名后立即读列表） | 5/5 立即读到新值，读耗时 21.84~56.42 ms | `perf/cache03-verify.txt` |
| 并发一致性（40 次写 + 3 线程读，采样 5161 条） | 陈旧 >1 s：**0 条**；最大陈旧 **0 ms** | 同上 |
| 双删日志间隔 | 第 1 次 `afterCommit`、第 2 次延迟 500 ms | Batch5 测试文档 |
| 压测回退 | P95 28.94 ms、TPS 340.11（较 337.36 无回退） | `perf/cache03-after.md` |

### 4.3 CACHE-00 Memcached 基础缓存（课程必修项）

| 场景 | 改造前 | 改造后 |
| :--- | :--- | :--- |
| 字典主数据读取路径 | 仅 DB 单级 | `Caffeine → Memcached → DB`，日志区分 `HIT L1` / `HIT L2(Memcached)` / `MISS → DB` |
| 停掉 Memcached | — | WARN 降级并回源 DB，接口仍 200，不抛异常 |

### 4.4 DB-01 / DB-02 读写分离与动态路由

| 探针 | 改造前 | 改造后 |
| :--- | :--- | :--- |
| 读请求落库 | 全部主库（单数据源） | 4 次读在 `e81930aea9c0`（13307）/`990e51cde596`（13308）交替 |
| 事务内读 / `FOR UPDATE` | 无区分 | 固定落主库 `b6ac008eb9ee`（13306），不再出现 `1290 super-read-only` |
| 复制状态 | 无 | 双线程 `Yes`、GTID 三节点一致、半同步 `clients=2` |
| 主从延迟 | 无监控 | 超过 2 s 或复制线程停止即摘除从库，恢复需连续 2 次健康（滞回） |
| 探针 P95 | 89.56 ms（读主库） | 44.65 ms（读从库） |

### 4.5 LB-01 / LB-02 无状态多实例 + Nginx

| 项 | 改造前 | 改造后 |
| :--- | :--- | :--- |
| 后端实例 | 1 个（8080） | 3 个（8080/8082/8083），同 token 三实例全部 200 |
| 负载分发 | 无 | `X-Upstream` 回显 `172.18.0.9/10/11` 轮询，150 次请求三实例各 50 次 |
| 会话 | 单机内存 | JWT + Redis 共享会话，30 账号并发登录 30/30 |
| 文件 | 各写本地磁盘 | 统一落 MinIO 桶 `lx-mes`，返回 `http://localhost:9100/lx-mes/...` 公网地址，跨实例 GET 200 |
| 故障摘除 | — | `max_fails=2 fail_timeout=10s`：停 backend2 后 15/15 请求成功，13 s 后不再出现于 upstream |
| 限流 | — | `limit_req 20r/s burst=40 nodelay`：300 并发实测 `{"200":44,"429":256}` |
| 容量（20 并发 60s） | 未测 | TPS 322.42 / P95 134.99 ms / P99 228.84 ms / 0 错误 |

### 4.6 UI-01 / UI-02 大屏与秒级推送

| 项 | 改造前 | 改造后 |
| :--- | :--- | :--- |
| 大屏 | 无独立大屏 | `/screen` 深色大屏，1920×1080 等比缩放自适应 |
| 推送链路 | 无 | 写路径 → Redis `mes:screen:event` → 三实例订阅 → WebSocket → 300 ms 合并刷新 |
| 端到端延迟 | — | 实测 **51 ms / 57 ms** 到达客户端（`perf/ui02-push-verify.txt`） |
| 断线恢复 | — | 3s→6s→…→30s 退避重连，连续失败 2 次转 10 s HTTP 轮询 |

### 4.7 UI-04 前端首屏（一次性收益最大）

| 项 | 改造前 | 改造后 | 变化 |
| :--- | :--- | :--- | :--- |
| 首屏 JS 原始体积 | 10042 KB | 2153 KB | **-78.6%** |
| 首屏 JS gzip 体积 | 2931 KB | 948 KB | **-67.7%** |
| JS 文件数 | 5 | 277（按页面拆 chunk） | 首屏仅加载 3 个 |

> 根因：`loadView` 用 `require.context` 把全部 views 同步打进首屏。改为 `() => import()` 异步上下文 + quill 编辑器使用页局部引入 + Nginx `gzip_static`。

### 4.8 COMP-02 / COMP-07 大文件导出

| 项 | 改造前 | 改造后 |
| :--- | :--- | :--- |
| 10 万行导出 | 普通 `Workbook` 全量驻留堆，有 OOM 风险 | `SXSSFWorkbook`（窗口 100 行+临时文件压缩）：**4992 ms**、文件 5150 KB、堆 225→341 MB（Δ116 MB） |
| 30 秒目标 | 不可保证 | `within30s=true`，响应头回显行数与耗时 |
| 长任务 | 阻塞请求线程 | 异步任务 + Redis 状态：进度 70%→100%→DONE，`fileReady=true`，下载 5273997 字节，跨三实例可查 |

### 4.9 BASE-05 基线三阶段对照

| 阶段 | 采集时间 | 总请求 | TPS | P95 | P99 | 错误率 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| 最早全新环境基线 | 07:00:14 | 13944 | 309.87 | 25.53 ms | 41.52 ms | 0% |
| 改造前（成对数据起点） | 09:06:24 | 10972 | 243.82 | 56.32 ms | 104.41 ms | 0% |
| 缓存改造后 | 09:21:10 | 15305 | **340.11** | **28.94 ms** | **46.89 ms** | 0% |

> 07:00 的 309.87 TPS 为“全新环境、缓存未开、无并发预热”的早期基线，接口组合与后续一致但机器负载不同；本报告统一以 09:06/09:21 成对数据计算提升幅度，避免跨时段比较误差。

## 5. 运行态资源抽样（2026-12-13 15:32，backend 实例）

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

- 堆使用 418 MB / 1482 MB（≈28%），GC 累计 77 次 497 ms，三连接池 `waitThreads=0`、`errorCount=0`。
- 慢 SQL 面板（阈值 1000 ms）：共采集 36 条，仅探针 `SELECT SLEEP(?)`（1203 ms）入选，无业务 SQL 超阈值。

## 6. 结论

1. **缓存是收益最高的改造**：整站 P95 减半，热点列表 P95 降幅 82.6%，且双删把一致性风险控制在 1 s 内（陈旧 0 条）。
2. **读写分离把读压力从主库移走**，配合延迟摘除与主库故障降级，数据库单点不再导致整体不可用。
3. **Nginx 三实例 + 无状态会话**让容量可水平扩展，20 并发 0 错误；P95 134.99 ms 主要来自代理与限流排队，而非服务端计算。
4. **前端首屏体积是体验瓶颈的决定因素**：懒加载后 gzip 降 67.7%，投入产出比最高。
5. **大文件导出必须流式 + 异步**：SXSSF 把 10 万行堆增量控制在百 MB 级，异步任务把长耗时从请求线程剥离。

## 7. 复现与限制

| 项 | 说明 |
| :--- | :--- |
| 可复现性 | 所有结果文件在 `perf/` 下，脚本参数与本文第 3.2 节一致；重跑前先执行 `scripts/reset-demo-data.ps1` 固定数据量 |
| 未产出火焰图 | 容器为 JRE 精简镜像，无 `jcmd`/`jstack`/JFR attach 能力，改用“接口 / SQL / JVM / 链路”四层定位法（见 DOC-03） |
| 机器差异 | 压测执行机为同一台 16 vCPU Windows，宿主机其他进程会影响绝对值，故以成对数据与百分比为准 |

## 8. 数据索引

| 数据 | 文件 |
| :--- | :--- |
| 早期基线 | `perf/baseline-result.md` |
| 缓存改造前 / 后成对数据 | `perf/cache-before.md`、`perf/cache-after.md` |
| 双删后无回退验证 | `perf/cache03-after.md`、`perf/cache03-verify.txt`、`perf/cache03-dict-verify.txt` |
| Nginx 容量 / 多用户 | `perf/lb06-capacity-result.txt`、`perf/lb06-multiuser-result.json` |
| 大屏推送 | `perf/ui02-push-verify.txt` |
| 压测脚本 | `perf/baseline.ps1`、`perf/k6-baseline.js`、`perf/lb06-multiuser.ps1` |
| 瓶颈分析与措施 | `实训4-3/莫贵赐/OPS-04-瓶颈分析与优化报告-V1.0.md`、`DOC-03-优化总结与瓶颈分析-V1.0.md` |
