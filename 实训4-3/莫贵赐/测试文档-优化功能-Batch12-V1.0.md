# 测试文档 - 优化功能 Batch12（V1.0）

> 覆盖任务：OPS-01（基础监控接入）、OPS-02（慢 SQL TopN）、OPS-03（日志分析聚合）、BASE-04（演示数据一键重置）
> 测试时间：2026-12-13　测试人：莫贵赐　分支：sync/feat-20261206

## 1. 测试环境

| 项 | 值 |
| :--- | :--- |
| 宿主机 | Windows 10 / Docker Desktop，PowerShell 5 |
| 后端 | `ktg-mes-backend:3.8.2` × 3（18080/18082/18083） |
| 前端/网关 | `ktg-mes-ui:3.8.2`（Nginx，18000） |
| 数据库 | MySQL 8.0 一主两从（Druid 1.2.8，`slow-sql-millis=1000`） |
| 日志 | Logback 异步落盘 `logs/sys-info.log`、`logs/sys-error.log` |
| 账号 | `admin / admin123`（测试前关闭验证码） |

## 2. 实现说明

- **OPS-01**：离线 Maven 仓库无 `spring-boot-starter-actuator` / `micrometer-core`，改用 JDK `ManagementFactory` MXBean + Druid 统计自建指标：
  - `RequestMetricsFilter` 采集每个请求的 URI、状态码、耗时；
  - `RequestMetrics` 用按秒分桶的 60 秒滑动窗口计算 `qpsLast10s` / `qpsLast60s`，并按 URI 归一化（数字段替换为 `{id}`）统计 Top 接口；
  - `MetricsService` 输出 JVM 堆/非堆、线程、GC、uptime、HTTP 指标、Druid 连接池（active/idle/wait/connect/error）；
  - `GET /mes/optimization/metrics` 返回 Prometheus 文本（`mes_jvm_*`、`mes_http_*`、`mes_druid_*`），`GET /monitor/metrics` 返回 JSON。
- **OPS-02**：复用 Druid StatFilter 已开启的 `slow-sql-millis=1000` 与 `log-slow-sql=true`，`SlowSqlService` 通过 `DruidStatManagerFacade.getSqlStatDataList` 读取统计，按 `MaxTimespan` 倒序返回 TopN；新增 `POST /monitor/slow-sql/probe?seconds=1.2` 现场执行一条 `SELECT SLEEP(n)` 生成真实慢 SQL 供演示。
- **OPS-03**：`LogAnalysisService` 读取 `sys-info.log` / `sys-error.log` 尾部 2MB，支持按 traceId、关键字、级别检索，并输出错误消息 TopN 与 traceId TopN；由于三实例各写本地日志，新增 `LogAggregationService`：读取当前实例后，通过 `MES_LOG_PEERS`（内网地址，compose 为每个实例配置另外两个实例）调用 `/monitor/logs/local-search`、`local-top-errors`、`local-top-traces`，合并结果并回传各实例扫描行数与 UP/DOWN 状态。
- **BASE-04**：`scripts/reset-demo-data.ps1` + `scripts/demo-seed-data.sql`：
  - 从 `.env` 读取 `MYSQL_ROOT_PASSWORD`，按 UTF-8 解析（避免中文注释在 GBK 解码时吞掉换行）；
  - 只清理 185 张业务表（排除 `sys_*`、`qrtz_*`、`gen_*`、`flyway_*`），再用基线快照恢复；
  - 快照由 `mysqldump --no-create-info` 生成并移除触发器定义（避免 “Trigger already exists”）；
  - 结束后校验 Flyway 行数不变，保证版本记录不被破坏。

## 3. 用例与结果

| 编号 | 用例 | 预期 | 实测 | 结论 |
| :--- | :--- | :--- | :--- | :--- |
| B12-01 | 重置脚本首次执行 | 1 分钟内、计数固定 | 6.48s；`wm_sales_order=2`、`pro_workorder=2`、`md_item=1017`、`dv_machinery=5` | 通过 |
| B12-02 | 重置脚本重复执行 | 结果一致、Flyway 不变 | 6.28s，计数完全相同，`flyway_schema_history` 前后均为 1 行 | 通过 |
| B12-03 | JSON 监控指标 | JVM/QPS/Druid | 20 次订单查询后 `totalRequests=22`、`qpsLast10s=2`、`topPaths` 订单列表 20 次；Druid 主库 + 两从库 3 个池上报 | 通过 |
| B12-04 | Prometheus 文本 | 标准文本格式 | 输出 `mes_jvm_heap_used_bytes`、`mes_jvm_threads_live`、`mes_jvm_gc_count_total`、`mes_http_qps_10s`、`mes_druid_active_connections{pool="mysql-master:3306"}` 等 | 通过 |
| B12-05 | 慢 SQL 采样 | 1s 以上 SQL 进入 TopN | `POST /monitor/slow-sql/probe?seconds=1.2` 耗时 1216ms；TopN 返回 `totalSql=29`、`slowSqlCount=1`、Top1 `SELECT SLEEP(?)` `maxMs=1201` | 通过 |
| B12-06 | 慢 SQL 日志 | `sys-error.log` 留痕 | `slow sql 1201 millis. SELECT SLEEP(1.2)[]` | 通过 |
| B12-07 | traceId 跨实例检索 | 命中真正处理请求的实例 | 18000 请求设备列表后按 `0ba19dd7d62d4996` 检索命中 1 行；`instances` 含 local + backend + backend2，均 UP，共扫描 391 行 | 通过 |
| B12-08 | 日志 TopN | 输出 traceId/错误排行 | `type=traceId` 返回 `0ba19dd7d62d4996 count=1`；`type=error` 返回慢 SQL 错误消息 TopN | 通过 |

## 4. 关键输出

```text
# B12-01 / B12-02 重置脚本
[reset] container=ktg-mysql-master database=j2eedb
[reset] business tables: 185, flyway rows before: 1
[reset] business tables cleared
[reset] demo seed loaded
[reset] counts: wm_sales_order=2 pro_workorder=2 md_item=1017 dv_machinery=5
[reset] flyway rows: 1 (unchanged)
[reset] done in 6.48s
```

```text
# B12-04 Prometheus 指标（节选）
mes_jvm_heap_used_bytes 267688704
mes_jvm_heap_max_bytes 1553989632
mes_jvm_threads_live 187
mes_jvm_gc_count_total 75
mes_jvm_gc_time_ms_total 472
mes_jvm_uptime_seconds 37
mes_http_requests_total 24
mes_http_server_errors_total 0
mes_http_qps_10s 2
mes_http_qps_60s 0
mes_druid_active_connections{pool="mysql-master:3306"} 0
mes_druid_idle_connections{pool="mysql-master:3306"} 5
mes_druid_wait_threads{pool="mysql-master:3306"} 0
mes_druid_connect_count_total{pool="mysql-master:3306"} 42
mes_druid_error_count_total{pool="mysql-master:3306"} 0
```

```json
// B12-05 慢 SQL TopN
{
  "thresholdMs": "1000",
  "totalSql": 29,
  "slowSqlCount": 1,
  "top": [
    {"sql": "SELECT SLEEP(?)", "executeCount": "1", "maxMs": "1201", "avgMs": "1201",
     "totalMs": "1201", "errorCount": "0", "lastTime": "Sun Dec 13 12:01:23 CST 2026"}
  ]
}
```

```json
// B12-07 跨实例日志检索
{
  "peers": "http://backend:8080,http://backend2:8080",
  "instances": [
    {"instance": "local", "status": "UP", "scannedLines": 126},
    {"instance": "http://backend:8080", "status": "UP", "scannedLines": 138},
    {"instance": "http://backend2:8080", "status": "UP", "scannedLines": 127}
  ],
  "scannedLines": 391,
  "matched": 1,
  "lines": ["12:09:04.412 [http-nio-8080-exec-3] [0ba19dd7d62d4996] INFO  c.k.c.c.MesCacheManager - [loadAndFill,284] - [cache] MISS cache=dv_machinery_list ..."]
}
```

## 5. 已知限制

1. 未部署 Prometheus Server 与 Grafana 容器：指标已按 Prometheus 文本格式暴露，可由外部 Prometheus 直接抓取；答辩现场用 `/monitor/metrics` JSON 页面展示。
2. 指标为单实例维度：`/metrics` 返回当前实例的 JVM 与 QPS；三实例的对比可分别访问 18080/18082/18083（Nginx 不做聚合）。日志分析则已做跨实例聚合。
3. 慢 SQL 采样探针 `SELECT SLEEP` 仅用于演示采集链路，不代表真实业务 SQL；真实慢 SQL 由 Druid 自动记录。
4. BASE-04 仅重置业务表，保留 `sys_*` 用户/菜单/配置与 `qrtz_*` 调度状态，避免演示中登录态与定时任务被破坏。

## 6. 结论

OPS-01 / OPS-02 / OPS-03 / BASE-04 用例全部通过：监控指标覆盖 JVM、QPS 与 Druid 连接池；慢 SQL 可采集、可展示 TopN 并写入错误日志；日志可按 traceId 跨三个实例聚合检索并输出 TopN；演示数据重置 6 秒级完成、幂等且不影响 Flyway 版本记录。
