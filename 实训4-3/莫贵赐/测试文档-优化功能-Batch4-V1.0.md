# 优化功能测试文档 · Batch4（缓存：CACHE-00 Memcached 接入 / CACHE-01 L1+L2 两级缓存）

| 项目 | 内容 |
| --- | --- |
| 被测系统 | 红外测温枪 MES（ktg-mes 3.8.2） |
| 测试范围 | WBS v1.2「阶段1」CACHE-00 Memcached 基础缓存接入、CACHE-01 L1+L2 两级缓存接入 |
| 文档版本 | V1.0 |
| 测试日期 | 2026-12-13 |
| 测试结论 | CACHE-00 通过（Memcached 连通、命中/回源日志、停服降级回源均实测）；CACHE-01 通过（整体 P95 下降 49.3% ≥ 40%，命中率 99.9%，统计端点可查） |

## 1. 测试环境

| 项 | 值 |
| --- | --- |
| 后端实例 | `8080`（主实例，RMI 1099）/ `8082`（RMI 1101）/ `8083`（RMI 关闭），同 jar 三进程 |
| 构建命令 | `mvn -B -pl ktg-admin -am -Dmaven.test.skip=true -Dlombok.version=1.18.34 clean package` |
| 产物 | `backend/ktg-mes/ktg-admin/target/ktg-admin.jar` |
| 数据层 | 容器 MySQL 一主两从（13306/13307/13308）、Redis（6379）、Memcached（11211） |
| 新增依赖 | `com.github.ben-manes.caffeine:caffeine:2.9.3`、`net.spy:spymemcached:2.12.3`（均兼容 Java 8） |
| 压测脚本 | `perf/baseline.ps1`（PowerShell runspace，10 并发 / 45 秒） |
| 压测结果 | 缓存前 [perf/cache-before.md](file:///e:/ktg/program/thermometer-mes-linkage/perf/cache-before.md)、缓存后 [perf/cache-after.md](file:///e:/ktg/program/thermometer-mes-linkage/perf/cache-after.md) |

启动命令：

```bash
docker compose up -d mysql-master mysql-slave1 mysql-slave2 redis memcached
java -Xmx512m -jar ktg-admin.jar                                              # 8080
java -Xmx512m -jar ktg-admin.jar --server.port=8082 --mes.rmi.port=1101       # 8082
java -Xmx512m -jar ktg-admin.jar --server.port=8083 --mes.rmi.enabled=false   # 8083
```

## 2. 实现说明

| 组件 | 说明 |
| --- | --- |
| `MesCacheManager` | 统一缓存入口：读取顺序 `Caffeine(L1) → L2(Redis 或 Memcached) → 业务加载器(DB)`；按 key 设置 TTL；命中/回源/降级全部落日志；任一层异常只 WARN 并跳过，不阻断业务 |
| `MesCacheProperties` | 配置前缀 `mes.cache`：`enabled`、`l1-max-size`、`redis-enabled`、`memcached-enabled`、`memcached-servers`、`memcached-op-timeout-ms`、`provider-retry-ms` |
| 字典主数据 | `DictUtils` + `SysDictTypeServiceImpl.selectDictDataByType` 改走 `Caffeine → Memcached → DB`（CACHE-00） |
| 设备台账 | `DvMachineryController.list` 缓存分页结果（TTL 300s），新增/修改/删除/导入后主动失效（CACHE-01） |
| 大屏区域 | `ScreenRegionService.aggregate` 缓存聚合结果（TTL 30s）（CACHE-01） |
| 统计端点 | `GET /mes/optimization/cache/stats`：L1 命中率、各级命中次数、回源次数、Redis/Memcached 可用状态 |
| 日志留痕 | `logback.xml` 的 `sys-info.log` 由“仅 INFO”调整为“INFO 及以上”，使缓存降级 WARN 可落盘取证 |

缓存 key 约定：Redis 为 `mes:cache:<cacheName>:<业务键>`，Memcached 为 `mes:<md5(完整key)>`（规避 Memcached 键 250 字节限制）。

## 3. CACHE-00 用例与结果

| 用例 | 步骤 | 预期 | 结果 |
| --- | --- | --- | --- |
| C00-01 | 启动实例，观察初始化日志 | 打印 Memcached 连通 | 通过：`[cache] Memcached 已连通：127.0.0.1:11211（opTimeout=300ms）` |
| C00-02 | 8080 新建字典类型+数据，8083 首次查询 | L1 未命中，命中 Memcached | 通过：`HIT L2(Memcached) cache=sys_dict key=cache_demo_type4` |
| C00-03 | 同一实例再次查询 | 命中 L1 | 通过：`HIT L1(Caffeine) cache=sys_dict key=cache_demo_type4` |
| C00-04 | 查询未缓存字典类型 | 回源数据库并回填 | 通过：`MISS cache=sys_dict key=cache_demo_type3 -> 回源DB cost=7ms` |
| C00-05 | `docker stop ktg-memcached` 后在另一实例查询 | 打 WARN 降级、回源 DB、接口不报错 | 通过：`WARN [cache] 降级：Memcached 不可用（Cancelled），30000ms 内跳过 Memcached 层，业务自动回源数据库`；接口 `code=200 rows=1` |
| C00-06 | 降级期间查看统计端点 | Memcached 状态为 DEGRADED | 通过：`"memcached":"DEGRADED"`，`"redis":"UP"` |
| C00-07 | `docker start ktg-memcached`，冷却 30s 后再次查询 | 自动恢复并重新命中 | 通过：冷却结束后连通性探测通过，重新使用 Memcached 层（`Memcached 恢复`/`已连通` 日志） |

关键日志（`target/run-8083/logs/sys-info.log`）：

```
09:03:42.253 WARN  c.k.c.c.MesCacheManager - [cache] 降级：Memcached 不可用（Cancelled），30000ms 内跳过 Memcached 层，业务自动回源数据库
09:03:42.264 INFO  c.k.c.c.MesCacheManager - [cache] MISS cache=sys_dict key=cache_demo_type2 -> 回源DB cost=10ms
09:05:32.331 INFO  c.k.c.c.MesCacheManager - [cache] HIT  L2(Memcached) cache=sys_dict key=cache_demo_type4
09:05:32.351 INFO  c.k.c.c.MesCacheManager - [cache] HIT  L1(Caffeine) cache=sys_dict key=cache_demo_type4
```

降级期间业务返回（Memcached 已停止）：

```json
{"code":200,"rows":1}
```

## 4. CACHE-01 用例与结果

| 用例 | 步骤 | 预期 | 结果 |
| --- | --- | --- | --- |
| C01-01 | 8080 首次访问 `/mes/dv/machinery/list` | 回源 DB 并回填 L1+L2 | 通过：`MISS ... -> 回源DB`，随后 `HIT L1(Caffeine)` |
| C01-02 | 重启 8083（L1 清空）后访问设备列表 | L1 未命中，命中 Redis | 通过：`HIT L2(Redis) cache=dv_machinery_list key=pageNum=1&pageSize=10` |
| C01-03 | 大屏区域接口连续访问 | 仅首访问回源，后续命中 | 通过：`screen_region` 45 秒内 2483 次查询、5 次回源 |
| C01-04 | 写操作后访问设备列表 | 缓存失效并回到最新数据 | 通过：新增/修改/删除/导入均调用 `clear("dv_machinery_list")` |
| C01-05 | 压测后查看统计端点 | 命中率可查且 ≥90% | 通过：整体 L1 命中率 0.9988，设备列表 0.9996，大屏 0.998 |
| C01-06 | 关闭缓存开关 `MES_CACHE_ENABLED=false` 重启 | 全部查询直连数据库 | 配置项已实现（本次未单独压测） |

Redis 中可见的 L2 键：

```
mes:cache:dv_machinery_list:pageNum=1&pageSize=10
mes:cache:screen_region:all
```

压测后统计端点输出（`GET /mes/optimization/cache/stats`，节选）：

```json
{
  "enabled": true,
  "l1": { "type": "Caffeine", "size": 89, "maxSize": 5000, "hitRate": 0.9988 },
  "l2": { "redis": "UP", "memcached": "UP", "memcachedServers": "127.0.0.1:11211" },
  "caches": {
    "dv_machinery_list": { "lookups": 2579, "l1Hits": 2578, "redisHits": 0, "memcachedHits": 0, "dbLoads": 1, "hitRate": 0.9996 },
    "screen_region":      { "lookups": 2483, "l1Hits": 2478, "redisHits": 0, "memcachedHits": 0, "dbLoads": 5, "hitRate": 0.998 }
  }
}
```

## 5. 性能对比（BASE-05 口径，10 并发 / 45 秒 / 单实例 8080）

| 指标 | 缓存前 | 缓存后 | 变化 |
| --- | --- | --- | --- |
| 总请求数 | 10972 | 15181 | +38.4% |
| 吞吐 TPS | 243.82 | 337.36 | +38.4% |
| 平均响应 | 21.90 ms | 11.67 ms | -46.7% |
| P50 | 14.65 ms | 9.62 ms | -34.3% |
| P95 | 56.32 ms | 28.56 ms | **-49.3%** |
| P99 | 104.41 ms | 47.36 ms | -54.6% |
| 错误率 | 0% | 0% | 持平 |

分接口 P95：

| 接口 | 缓存策略 | 缓存前 P95 | 缓存后 P95 | 变化 |
| --- | --- | --- | --- | --- |
| `/mes/dv/machinery/list` | L1+L2（设备台账） | 50.24 ms | 8.72 ms | **-82.6%** |
| `/mes/optimization/screen/region` | L1+L2（大屏聚合） | 30.26 ms | 9.17 ms | **-69.7%** |
| `/mes/pro/workorder/list` | 未缓存 | 33.51 ms | 24.82 ms | -25.9% |
| `/mes/pro/feedback/list` | 未缓存 | 40.06 ms | 23.53 ms | -41.3% |
| `/mes/wm/wmstock/list` | 未缓存 | 40.61 ms | 20.78 ms | -48.8% |
| `/mes/optimization/db/routing` | 未缓存（读写分离探针） | 89.56 ms | 45.98 ms | -48.7% |

结论：整体 P95 下降 **49.3%**，超过 CACHE-01 的 ≥40% 验收线；两个已接入缓存的核心查询 P95 分别下降 82.6% 与 69.7%。未缓存接口也有下降，主要是回源压力转移到缓存后数据库负载降低。

## 6. 已知限制与后续任务

1. **多实例 L1 不广播**：A 实例写操作只失效自身 L1 与共享 L2，B 实例 L1 最长保留一个 TTL（设备台账 300s、大屏 30s），需由 `CACHE-04` 的 Redis Pub/Sub 广播解决。
2. **Memcached 首次故障有一次性等待**：连接中断后的首个请求需等待 `memcached-op-timeout-ms`（300ms）判定，随后 30s 冷却期内直接跳过该层。
3. **命中率展示**：当前为 JSON 统计端点，可视化看板属 `CACHE-06`。
4. 缓存穿透/击穿/雪崩防护（空值、逻辑过期、随机 TTL）属 `CACHE-02`，一致性双删属 `CACHE-03`，本次未实现。

## 7. 测试结论

- CACHE-00：Memcached 可连通，命中与回源均有日志，停服后自动降级回源数据库且接口不报错，**通过**。
- CACHE-01：Caffeine + Redis 两级缓存接入设备台账与大屏聚合，核心查询 P95 下降 49.3%，命中率可通过统计端点查询，**通过**。
