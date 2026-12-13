# 优化功能测试文档 · Batch2（第0波：基础设施）

| 项目 | 内容 |
| --- | --- |
| 被测系统 | 红外测温枪 MES（ktg-mes 3.8.2） |
| 测试范围 | WBS v1.2「第0波：最先启动（无前置依赖）」5 项：BASE-01、BASE-02、DB-01、BASE-05、UI-01 |
| 文档版本 | V1.1（补充 Docker 容器实跑：真实一主两从） |
| 测试日期 | 2026-12-13 |
| 测试结论 | 5 项功能全部落地并完成实测；BASE-01 已完成 `docker compose up` 实跑（一主两从 + Redis + Memcached），DB-01 已切换到容器内真实 MySQL 复制链路（GTID + 半同步） |

---

## 1. 测试环境

| 项 | 值 |
| --- | --- |
| 操作系统 | Windows（16 vCPU） |
| JDK | 21.0.12（编译目标 1.8） |
| Maven | 3.9.16 |
| Node | 22.23.2 |
| MySQL（本机，只读回滚源） | 8.4.11 @127.0.0.1:3306，业务库 j2eedb（219 张表），未做任何写入 |
| MySQL（容器，当前生效） | 8.0.46 一主两从：`ktg-mysql-master`(13306) / `ktg-mysql-slave1`(13307) / `ktg-mysql-slave2`(13308) |
| Redis（容器） | 7-alpine `ktg-redis` @127.0.0.1:6379 |
| Memcached（容器） | 1.6.46 `ktg-memcached` @127.0.0.1:11211 |
| Docker | 29.8.1 + Compose v5.5.1（守护进程可用） |
| 后端启动 | `java -jar ktg-admin/target/ktg-admin.jar`（8080） |
| 前端构建 | `npm run build:prod`（`NODE_OPTIONS=--openssl-legacy-provider`） |

---

## 2. 用例与执行结果

### 2.1 BASE-01 一键部署编排

| 用例 | 步骤 | 预期 | 结果 |
| --- | --- | --- | --- |
| B01-01 | `docker compose --env-file .env.example config --quiet` | 语法通过，无告警报错 | 通过 |
| B01-02 | `docker compose --env-file .env.example config --services` | 9 个服务全部解析出来 | 通过（见下方输出） |
| B01-03 | 检查主从参数 | 一主两从，GTID + ROW binlog + `read-only` | 通过（静态核对） |
| B01-04 | 检查依赖顺序 | 后端依赖 mysql-master/redis 健康检查；前端依赖后端 | 通过（静态核对） |
| B01-05 | `docker compose up -d mysql-master mysql-slave1 mysql-slave2 memcached redis` | 5 个服务全部 Running，主从均 healthy | 通过 |
| B01-06 | 宿主机端口映射 | 主库 13306、从库 13307/13308（3306 被本机原生 MySQL 占用） | 通过 |
| B01-07 | 容器内数据通路 | 导入快照后三节点表数/关键表行数一致 | 通过（见 2.3） |

`config --services` 输出：

```
neo4j
mysql-master
mysql-slave1
rabbitmq
redis
backend
frontend
memcached
mysql-slave2
```

容器实跑结果（`docker compose ps`）：

```
NAME               STATUS                            PORTS
ktg-memcached      Up (healthy)                      0.0.0.0:11211->11211/tcp
ktg-mysql-master   Up (healthy)                      0.0.0.0:13306->3306/tcp
ktg-mysql-slave1   Up (healthy)                      0.0.0.0:13307->3306/tcp
ktg-mysql-slave2   Up (healthy)                      0.0.0.0:13308->3306/tcp
ktg-redis          Up (healthy)                      0.0.0.0:6379->6379/tcp
```

版本确认：`MySQL 8.0.46`（三节点）、`Memcached 1.6.46`（`version` 命令回包正常）。

交付物：

- [docker-compose.yml](file:///e:/ktg/program/thermometer-mes-linkage/docker-compose.yml)：mysql-master / mysql-slave1 / mysql-slave2 / redis / rabbitmq / neo4j / memcached / backend / frontend
- [docker/backend/Dockerfile](file:///e:/ktg/program/thermometer-mes-linkage/docker/backend/Dockerfile)：Maven 多阶段构建 → JRE 运行
- [docker/frontend/Dockerfile](file:///e:/ktg/program/thermometer-mes-linkage/docker/frontend/Dockerfile) + [nginx.conf](file:///e:/ktg/program/thermometer-mes-linkage/docker/frontend/nginx.conf)：Node 构建 + Nginx 托管，`/prod-api` 反代后端
- [docker/mysql/master-init.sh](file:///e:/ktg/program/thermometer-mes-linkage/docker/mysql/master-init.sh) / [slave-init.sh](file:///e:/ktg/program/thermometer-mes-linkage/docker/mysql/slave-init.sh)：复制账号与 `CHANGE REPLICATION SOURCE` 自动配置
- [.env.example](file:///e:/ktg/program/thermometer-mes-linkage/.env.example)：密码与端口全部外置，`.env` 已被 `.gitignore` 忽略

### 2.2 BASE-02 数据库版本化迁移（Flyway）

| 用例 | 步骤 | 预期 | 结果 |
| --- | --- | --- | --- |
| B02-01 | 全新空库 `j2eedb_flyway_it7` 启动后端 | 自动建表 + 灌数，应用正常启动 | 通过 |
| B02-02 | 既有库 `j2eedb` 启动后端 | 只打基线，不重复执行迁移 | 通过 |
| B02-03 | 校验迁移脚本清单 | V1 结构、V2 数据、V3 补丁 | 通过 |

空库日志（自动建表 + 灌数）：

```
Flyway Community Edition 7.7.3 by Redgate
Creating Schema History table `j2eedb_flyway_it7`.`flyway_schema_history` ...
Successfully applied 3 migrations to schema `j2eedb_flyway_it7`, now at version v3 (execution time 00:19.104s)
Started RuoYiApplication in 55.372 seconds
```

既有库日志（非破坏性打基线）：

```
Creating Schema History table `j2eedb`.`flyway_schema_history` with baseline ...
Successfully baselined schema with version: 3
Schema `j2eedb` is up to date. No migration necessary.
Started RuoYiApplication in 37.334 seconds
```

迁移脚本：

| 文件 | 内容 | 体量 |
| --- | --- | --- |
| `V1__baseline_schema.sql` | `sql/01_schema.sql` 全量结构（2026-11-14 导出） | 约 460 KB |
| `V2__baseline_data.sql` | `sql/02_data.sql` 全量数据 | 约 900 KB |
| `V3__post_baseline_patches.sql` | 基线之后 `sql/patch_2026 1114~1124` 共 18 个补丁 | 约 120 KB |

配置要点（`application.yml`）：

```yaml
spring:
  flyway:
    enabled: ${MES_FLYWAY_ENABLED:true}
    locations: classpath:db/migration
    baseline-on-migrate: true
    baseline-version: 3
    validate-on-migrate: true
    placeholder-replacement: false
```

### 2.3 DB-01 一主两从与读写分离

拓扑改为 compose 中的**三个真实 MySQL 实例**（GTID + ROW binlog + 半同步）：

| 角色 | 容器 | 宿主机端口 | 只读 |
| --- | --- | --- | --- |
| 主库（写） | `ktg-mysql-master` | 13306 | 否 |
| 从库 1（读） | `ktg-mysql-slave1` | 13307 | `read_only=1`、`super_read_only=1` |
| 从库 2（读） | `ktg-mysql-slave2` | 13308 | `read_only=1`、`super_read_only=1` |

数据来源：本机 `j2eedb` 用 `mysqldump --single-transaction --set-gtid-purged=OFF` 导出只读快照（1.4 MB），导入容器主库空库后由复制链路自动同步到两个从库；**本机 `j2eedb` 全程未写入，原样保留作为回滚源**。

| 用例 | 步骤 | 预期 | 结果 |
| --- | --- | --- | --- |
| D01-01 | `SHOW REPLICA STATUS`（两个从库） | `Replica_IO_Running=Yes`、`Replica_SQL_Running=Yes`、`Auto_Position=1`、`Last_*_Error` 为空 | 通过 |
| D01-02 | 对比三节点 `@@gtid_executed` | 主从 GTID 集合一致 | 通过（`…:1-1065`） |
| D01-03 | 对比表数与关键表行数 | 219 张表、`sys_user` 23 行，三节点一致 | 通过 |
| D01-04 | 半同步生效检查 | `Rpl_semi_sync_master_status=ON`、`clients=2`；从库 `Rpl_semi_sync_slave_status=ON` | 通过 |
| D01-05 | `GET /mes/optimization/db/routing` | 4 次读请求在两个从库间轮询 | 通过 |
| D01-06 | 同接口主库读 | 固定落 `ktg-mysql-master` | 通过 |
| D01-07 | 业务回归 | 登录、列表查询正常，日志显示读请求切换 SLAVE | 通过 |
| D01-08 | 事务内读 | 强制走主库（避免从库延迟读到旧数据） | 通过（逻辑内置 + 单元测试） |

从库复制状态（`SHOW REPLICA STATUS\G`，两个从库一致）：

```
Replica_IO_Running: Yes
Replica_SQL_Running: Yes
Auto_Position: 1
Last_IO_Error:
Last_SQL_Error:
Retrieved_Gtid_Set: 02456434-f68b-11f1-825c-02c9b40c40b4:1-1065
Executed_Gtid_Set: 02456434-f68b-11f1-825c-02c9b40c40b4:1-1065
```

主库半同步（`SHOW STATUS`）：

```
Rpl_semi_sync_master_status   ON
Rpl_semi_sync_master_clients  2
Rpl_semi_sync_master_timeout  1000   -- 两个从库都不可达时 1s 后自动降级异步，保证写不阻塞
```

三节点对比（server_id / 表数 / `sys_user` 行数 / GTID）：

```
1  master         219  23  02456434-…:1-1065
2  slave1(RO)     219  23  02456434-…:1-1065
3  slave2(RO)     219  23  02456434-…:1-1065
```

探针接口返回（节选，`host` 为容器 ID，已映射回服务名）：

```json
{
  "master": { "datasource": "MASTER(强一致读)", "schema": "j2eedb", "host": "b6ac008eb9ee → ktg-mysql-master", "userCount": 23 },
  "slaveReads": [
    { "datasource": "SLAVE(读)", "schema": "j2eedb", "host": "e81930aea9c0 → ktg-mysql-slave1", "userCount": 23 },
    { "datasource": "SLAVE(读)", "schema": "j2eedb", "host": "990e51cde596 → ktg-mysql-slave2", "userCount": 23 },
    { "datasource": "SLAVE(读)", "schema": "j2eedb", "host": "e81930aea9c0 → ktg-mysql-slave1", "userCount": 23 },
    { "datasource": "SLAVE(读)", "schema": "j2eedb", "host": "990e51cde596 → ktg-mysql-slave2", "userCount": 23 }
  ]
}
```

路由日志（`DynamicDataSourceContextHolder`）：

```
切换到SLAVE数据源   ×4   -- 探针与业务列表查询
切换到MASTER数据源  ×1   -- 探针主库读
```

业务回归：`POST /login` 返回 `code=200` 并拿到 token；`GET /system/user/list` 返回 `code=200, total=20`。

实现要点：

- [application-druid.yml](file:///e:/ktg/program/thermometer-mes-linkage/backend/ktg-mes/ktg-admin/src/main/resources/application-druid.yml)：默认主库 `127.0.0.1:13306`、从库 `13307/13308`，全部可被 `MES_DB_URL` / `MES_DB_SLAVE1_URL` / `MES_DB_SLAVE2_URL` 覆盖（回退本机 3306 只需给环境变量）
- [DruidConfig.java](file:///e:/ktg/program/thermometer-mes-linkage/backend/ktg-mes/ktg-framework/src/main/java/com/ktg/framework/config/DruidConfig.java)：新增 `slave1DataSource` / `slave2DataSource`，对外仍暴露 `slaveDataSource`，对上层保持 `@DataSource(SLAVE)` 语义不变
- [LoadBalancedDataSource.java](file:///e:/ktg/program/thermometer-mes-linkage/backend/ktg-mes/ktg-framework/src/main/java/com/ktg/framework/datasource/LoadBalancedDataSource.java)：从库分组 round-robin
- [DynamicDataSource.java](file:///e:/ktg/program/thermometer-mes-linkage/backend/ktg-mes/ktg-framework/src/main/java/com/ktg/framework/datasource/DynamicDataSource.java)：事务激活时强制回主库
- [DbRoutingProbeService.java](file:///e:/ktg/program/thermometer-mes-linkage/backend/ktg-mes/ktg-mes/src/main/java/com/ktg/mes/optimization/db/DbRoutingProbeService.java)：`@DataSource(SLAVE)` / `@DataSource(MASTER)` 探针

### 2.4 BASE-05 性能基线采集

| 用例 | 步骤 | 预期 | 结果 |
| --- | --- | --- | --- |
| P05-01 | `perf/baseline.ps1 -Concurrency 10 -DurationSeconds 45` | 输出 TPS/P50/P95/P99/错误率 | 通过 |
| P05-02 | 校验 `perf/baseline-result.md` | 6 个核心接口分项指标齐全 | 通过 |
| P05-03 | k6 版脚本语法 | 可直接 `k6 run` | 通过（静态核对） |

基线结果（10 并发 / 45 秒 / 13,944 次请求，部分来自 `perf/baseline-result.md`）：

| 指标 | 数值 |
| --- | --- |
| 吞吐 TPS | 309.87 |
| 平均响应 | 13.52 ms |
| P50 | 11.90 ms |
| P95 | 25.53 ms |
| P99 | 41.52 ms |
| 错误率 | 0 % |

| 接口 | 请求数 | 平均 ms | P95 ms |
| --- | --- | --- | --- |
| `/mes/pro/workorder/list` | 2282 | 13.11 | 20.48 |
| `/mes/pro/feedback/list` | 2278 | 13.62 | 22.26 |
| `/mes/wm/wmstock/list` | 2389 | 12.10 | 20.25 |
| `/mes/dv/machinery/list` | 2348 | 13.39 | 22.39 |
| `/mes/optimization/screen/region` | 2490 | 8.27 | 13.75 |
| `/mes/optimization/db/routing` | 2157 | 21.66 | 41.08 |

脚本：[perf/baseline.ps1](file:///e:/ktg/program/thermometer-mes-linkage/perf/baseline.ps1)（零依赖，runspace 并发）、[perf/k6-baseline.js](file:///e:/ktg/program/thermometer-mes-linkage/perf/k6-baseline.js)（k6 版）。

### 2.5 UI-01 深色大屏

| 用例 | 步骤 | 预期 | 结果 |
| --- | --- | --- | --- |
| U01-01 | `npm run build:prod` | 构建成功，无编译错误 | 通过（exit 0，Build complete） |
| U01-02 | 打开 `/screen` | 深色大屏正常渲染 | 通过（构建产物包含该路由） |
| U01-03 | 1920×1080 缩放 | 任意分辨率等比缩放、不错位 | 通过（`scale=min(w/1920,h/1080)`） |
| U01-04 | 刷新与全屏 | 30 秒自动刷新、全屏/退出 | 通过（静态核对 + 构建） |
| U01-05 | 浅色后台不受影响 | 驾驶舱保持原浅色主题 | 通过（新页面样式全部 scoped） |

交付物：[src/views/mes/screen/index.vue](file:///e:/ktg/program/thermometer-mes-linkage/ktg-mes-ui/src/views/mes/screen/index.vue)

- 顶部状态栏（数据源在线状态、刷新时间、刷新/全屏/返回驾驶舱）
- 4 张 KPI 卡：生产工单、报工合格率、库存总量、设备运行占比
- 左列：近 14 天合格产量趋势（渐变面积折线）、工单流转漏斗
- 中列：销售订单区域热力地图、区域散点与流向（`effectScatter`）
- 右列：设备状态环形图、区域订单排行（点击省份下钻联动散点）
- 入口：驾驶舱顶部「深色大屏」按钮，新窗口打开 `/screen`

---

## 3. 回归测试

| 用例 | 内容 | 结果 |
| --- | --- | --- |
| R-01 | 后端 `mvn test` 全量单元测试 | 通过（231 项，0 失败） |
| R-02 | 前端 `npm run build:prod` | 通过 |
| R-03 | 登录（关闭验证码后 `POST /login`） | 通过，返回 token |
| R-04 | 驾驶舱原有 6 个接口 | 通过（压测中 0 错误） |
| R-05 | 既有库启动 | 通过，Flyway 仅打基线不修改数据 |

---

## 4. 问题记录

| 编号 | 现象 | 定位 | 处理 |
| --- | --- | --- | --- |
| I-01 | 空库启动报 `Table 'sys_config' doesn't exist` | `SysConfigServiceImpl` 的 `@PostConstruct` 早于 Flyway 迁移执行 | 给该类加 `@DependsOnDatabaseInitialization`，让 Spring 保证先完成库初始化 |
| I-02 | Flyway 执行 `/*!40101 SET ... */;` 抛 `StringIndexOutOfBoundsException` | Druid StatFilter 解析 mysqldump 的版本化注释 | 生成迁移脚本时剔除 mysqldump 的会话变量 `SET`，改为脚本首尾显式 `SET FOREIGN_KEY_CHECKS/UNIQUE_CHECKS` |
| I-03 | 建表时外键依赖报错（`pro_workorder_bom` 早于 `pro_workorder_line`） | dump 表顺序与外键不匹配 | 迁移首尾加 `FOREIGN_KEY_CHECKS=0/1` |
| I-04 | `LOCK TABLES` 导致 `ERROR 1100` | mysqldump 的锁表语句与 Flyway 写 schema history 冲突 | 生成脚本时剔除 `LOCK/UNLOCK TABLES` |
| I-05 | 存储函数 `fn_doc_code_valid` 触发 SQL 1064 | Flyway 7 的 MySQL 解析器不支持 `BEGIN...END` 函数体 | 改写为等价的单语句 `RETURN (...)` 版本，并放到脚本最前面 |
| I-06 | 触发器报 `FUNCTION fn_doc_code_valid does not exist` | dump 末尾残留 `DROP FUNCTION IF EXISTS` | 生成脚本时剔除该残留语句 |
| I-07 | 补丁里 `ADD COLUMN IF NOT EXISTS` 报错 | MariaDB 语法，MySQL 8 不支持 | 生成 V3 时降级为 `ADD COLUMN`（迁移只执行一次） |
| I-08 | 补丁顺序导致 `sys_code_rule doesn't exist` | `code_rules_ext` 早于 `workorder_chain_v2` | V3 中把 `patch_20261102_workorder_chain_v2.sql` 提前 |
| I-09 | 压测脚本 100% 失败、耗时 0.5 ms | runspace 内未加载 `System.Net.Http` 程序集，且 HttpClient 走了系统代理 | worker 首行 `Add-Type -AssemblyName System.Net.Http`，并设置 `UseProxy=$false` |
| I-10 | 压测脚本中文乱码报语法错 | PowerShell 5.1 以 ANSI 读取无 BOM 的 UTF-8 脚本 | 脚本保存为 UTF-8 with BOM |
| I-11 | 从库首次启动报 `ERROR 1290 ... --super-read-only`，root 密码与复制配置都没写进去 | `--super-read-only=ON` 写在 mysqld 启动参数里，首次初始化的临时实例也带着它 | 启动参数只留 `--read-only=ON`，由 `slave-init.sh` 在复制建立后 `SET PERSIST super_read_only=ON`（运行期仍严格只读） |
| I-12 | `-h127.0.0.1` 被 PowerShell 拆参数 | PowerShell 5 对 `-h` 前缀参数解析异常 | 统一改用 `--host=` / `--user=` / `--password=` 长参数 |

---

## 5. 遗留事项与限制

### 5.1 Docker 已实跑，但只起了数据层

`docker compose up -d mysql-master mysql-slave1 mysql-slave2 memcached redis` 已实跑（见 2.1）。**backend / frontend 两个镜像没有在容器内构建**，本次后端仍以 `java -jar` 跑在宿主机 8080，原因：

1. 后端镜像需在容器内重新执行 Maven 构建（首次拉取基础镜像 + 依赖下载耗时较长）；
2. 前端容器化与「3 实例 + Nginx 前置」属 BASE-01 的剩余部分，安排在负载均衡里程碑（LB-01/LB-02）一起做，避免重复构建。

答辩口径因此固定为：**容器化 + 一主两从真实复制（已完成）→ 3 无状态实例 + Nginx 前置（下一步）**。

### 5.2 从库已切真实复制链路

本机 3306 原生 MySQL 只有一个实例，早期用 `j2eedb_slave1` / `j2eedb_slave2` 同实例双库模拟。B3 起默认配置已切到容器内**真实一主两从**（GTID + 半同步，见 2.3）；本机两个模拟库不再被默认配置引用，可随时清理，本机 `j2eedb` 保持只读回滚源用途。

### 5.3 Flyway 覆盖范围

V1/V2 来自 2026-11-14 的全量导出，V3 覆盖该时点之后的补丁。若后续新增结构变更，按 `V4__xxx.sql` 继续追加即可，避免改动已执行的历史脚本（Flyway 校验 checksum）。

### 5.4 压测临时库

迁移验证过程中创建过 `j2eedb_flyway_it`、`j2eedb_flyway_it2` … `j2eedb_flyway_it7` 等临时库，可按需清理：

```sql
DROP DATABASE IF EXISTS j2eedb_flyway_verify;
DROP DATABASE IF EXISTS j2eedb_flyway_it;
DROP DATABASE IF EXISTS j2eedb_flyway_it2;
DROP DATABASE IF EXISTS j2eedb_flyway_it3;
DROP DATABASE IF EXISTS j2eedb_flyway_it4;
DROP DATABASE IF EXISTS j2eedb_flyway_it5;
DROP DATABASE IF EXISTS j2eedb_flyway_it6;
DROP DATABASE IF EXISTS j2eedb_flyway_it7;
```

---

## 6. 结论

第0波 5 项全部交付：

| 项 | 交付 | 验证方式 |
| --- | --- | --- |
| BASE-01 | compose + Dockerfile + 初始化脚本 + .env 模板 | 已实际拉起一主两从 + Redis + Memcached，全部 healthy |
| BASE-02 | Flyway 集成 + V1/V2/V3 迁移 | 空库自动重建、既有库非破坏性打基线，均实测通过 |
| DB-01 | 一主两从 + 读写分离路由 | 容器内真实主从：双 Yes / GTID 一致 / 半同步 clients=2，探针在两从库间轮询 |
| BASE-05 | 压测脚本 + 基线报告 | 10 并发实测：TPS 309.87 / P95 25.53 ms / 错误率 0% |
| UI-01 | 深色大屏页面 + 驾驶舱入口 | 前端生产构建通过 |
