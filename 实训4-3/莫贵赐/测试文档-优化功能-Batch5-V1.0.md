# 优化功能测试文档 · Batch5（缓存：CACHE-03 一致性双删）

| 项目 | 内容 |
| --- | --- |
| 被测系统 | 红外测温枪 MES（ktg-mes 3.8.2） |
| 测试范围 | WBS v1.2「阶段1」CACHE-03 缓存一致性双删策略 |
| 文档版本 | V1.0 |
| 测试日期 | 2026-12-13 |
| 测试结论 | **通过**。设备台账改后即时可见（5/5 轮，读 21~56ms，远小于 1s）；40 次并发写 + 3 读线程 5161 次采样，超过 1s 的陈旧读 0 条、最大陈旧 0ms；日志有“第1次/第2次”双删记录且间隔 500ms；压测 P95 28.94ms，相比 CACHE-01 的 28.56ms 无回退。 |

## 1. 测试环境

| 项 | 值 |
| --- | --- |
| 后端实例 | `8080`（主实例，RMI 1099）/ `8082`（RMI 1101）/ `8083`（RMI 关闭），同 jar 三进程 |
| 构建命令 | `mvn -B -pl ktg-admin -am -Dmaven.test.skip=true -Dlombok.version=1.18.34 clean package` |
| 产物 | `backend/ktg-mes/ktg-admin/target/ktg-admin.jar` |
| 数据层 | 容器 MySQL 一主两从（13306/13307/13308）、Redis（6379）、Memcached（11211） |
| 验证脚本 | `cache03-verify3.ps1`（顺序可见性 + 并发一致性）、`cache03-dict.ps1`（字典写路径） |
| 证据文件 | [perf/cache03-verify.txt](file:///e:/ktg/program/thermometer-mes-linkage/perf/cache03-verify.txt)、[perf/cache03-dict-verify.txt](file:///e:/ktg/program/thermometer-mes-linkage/perf/cache03-dict-verify.txt)、[perf/cache03-after.md](file:///e:/ktg/program/thermometer-mes-linkage/perf/cache03-after.md) |

## 2. 实现说明

| 位置 | 改动 |
| --- | --- |
| `MesCacheManager` | 新增 `evictAfterCommit(cacheName,key)`、`clearAfterCommit(cacheName)`：`TransactionSynchronizationManager` 存在活动同步时注册 `afterCommit`，否则立即执行；提交后**第 1 次**删 L1(Caffeine) + L2(Redis/Memcached)，随后由守护线程 `mes-cache-double-delete-N` 延迟 `double-delete-delay-ms`（默认 500ms）**第 2 次**补偿删除 |
| `MesCacheProperties` / `application.yml` | 新增配置 `mes.cache.double-delete-delay-ms: 500` |
| `DvMachineryController` | 新增/修改/删除/导入后的 `evictListCache()` 由 `clear` 改为 `clearAfterCommit`（列表缓存整体双删） |
| `DictUtils` | `removeDictCache` → `evictAfterCommit`，`clearDictCache` → `clearAfterCommit` |
| `SysDictDataServiceImpl` | 字典数据增/删/改由“回填缓存”改为“双删”，由下次读取回源重建 |
| `SysDictTypeServiceImpl.updateDictType` | 事务提交后双删旧类型与新类型的字典缓存 |

设计要点：

- **提交后删**：写事务未提交时删缓存会让并发读把旧值重新灌回缓存，因此在 `afterCommit` 才删除。
- **二次删**：覆盖“读请求先读到旧值、写请求删完缓存后读请求才把旧值回填”的窗口；500ms 大于一次列表查询耗时（实测回源 7~20ms），足够覆盖。
- **无事务兜底**：设备台账服务未加 `@Transactional`（MyBatis 自动提交），此时等价于写后立即双删，语义仍正确。
- **不阻塞业务**：二次删在独立守护线程执行，写接口响应时间不含 500ms 延迟。

## 3. 用例与结果

| 用例 | 步骤 | 预期 | 结果 |
| --- | --- | --- | --- |
| C03-01 | 预热设备列表缓存后，PUT 修改设备编码，紧接着 GET 列表 | 新值立即可见（≤1s） | 通过：5/5 轮 `visible=True`，读耗时 21.84~56.42ms |
| C03-02 | 40 次修改（间隔 40ms）+ 3 个读线程持续查询列表 | 无超过 1s 的脏读 | 通过：5161 次读样本，>1000ms 陈旧 0 条，最大陈旧窗口 0ms |
| C03-03 | 查看 8080 `sys-info.log` | 每次写有两次删除记录 | 通过：`第1次` 与 `第2次` 成对出现，时间差 0.5s |
| C03-04 | 新建临时字典类型+数据，PUT 修改字典标签后立即按类型查询 | 新标签立即可见 | 通过：3/3 轮 `visible=True`，读 15.11~48.98ms |
| C03-05 | 查看字典写路径日志 | 有 `cache=sys_dict` 双删记录 | 通过：`[cache] 双删 cache=sys_dict key=cache_c03_tmp 第1次/第2次` |
| C03-06 | 并发压测 10 并发 / 45 秒 | 性能不回退 | 通过：P95 28.94ms，错误率 0% |

设备台账双删日志（`target/run-8080/logs/sys-info.log`）：

```
09:18:11.332 [http-nio-8080-exec-5] INFO  c.k.c.c.MesCacheManager - [cache] 双删 cache=dv_machinery_list key=* 第1次（提交后立即清理 L1+L2）
09:18:11.840 [mes-cache-double-delete-1] INFO  c.k.c.c.MesCacheManager - [cache] 双删 cache=dv_machinery_list key=* 第2次（延迟 500ms 补偿删除）
09:18:12.239 [http-nio-8080-exec-7] INFO  c.k.c.c.MesCacheManager - [cache] 双删 cache=dv_machinery_list key=* 第1次（提交后立即清理 L1+L2）
09:18:12.744 [mes-cache-double-delete-1] INFO  c.k.c.c.MesCacheManager - [cache] 双删 cache=dv_machinery_list key=* 第2次（延迟 500ms 补偿删除）
```

字典写路径双删日志：

```
09:20:14.139 [http-nio-8080-exec-34] INFO  c.k.c.c.MesCacheManager - [cache] 双删 cache=sys_dict key=cache_c03_tmp 第1次（提交后立即删除 L1+L2）
09:20:14.642 [mes-cache-double-delete-1] INFO  c.k.c.c.MesCacheManager - [cache] 双删 cache=sys_dict key=cache_c03_tmp 第2次（延迟 500ms 补偿删除）
```

顺序可见性（`perf/cache03-verify.txt`）：

| 轮次 | 写耗时 ms | 读耗时 ms | 立即读到新值 |
| --- | --- | --- | --- |
| 1 | 75.64 | 56.42 | True |
| 2 | 45.81 | 30.91 | True |
| 3 | 30.02 | 28.98 | True |
| 4 | 32.97 | 24.33 | True |
| 5 | 24.88 | 21.84 | True |

## 4. 性能回归（BASE-05 口径，10 并发 / 45 秒 / 单实例 8080）

| 指标 | CACHE-01 后 | CACHE-03 后 | 变化 |
| --- | --- | --- | --- |
| 总请求数 | 15181 | 15305 | +0.8% |
| 吞吐 TPS | 337.36 | 340.11 | +0.8% |
| 平均响应 | 11.67 ms | 11.87 ms | +1.7% |
| P50 | 9.62 ms | 10.19 ms | +5.9% |
| P95 | 28.56 ms | 28.94 ms | +1.3% |
| P99 | 47.36 ms | 46.89 ms | -1.0% |
| 错误率 | 0% | 0% | 持平 |

分接口 P95：设备台账 6.61ms、大屏区域 6.39ms（均优于 CACHE-01 的 8.72ms / 9.17ms）。整体差异在压测噪声范围内，**无性能回退**。

## 5. 已知限制

1. **多实例 L1 不广播**：双删只清当前实例 L1 与共享 L2；其他实例的 L1 最长保留一个 TTL（设备台账 300s）。跨实例即时一致性由 `CACHE-04`（Redis Pub/Sub）解决。
2. **500ms 窗口内理论上仍可能出现一次旧值**：二次删覆盖绝大多数“读回填”竞态，但极端时序（读线程在二次删后才回填）仍需版本号/延迟双删加强，属可选优化。
3. **字典写路径改为删除重建**：字典写操作不再预热缓存，写后首次读会回源一次数据库（实测 15~49ms），换取更强的并发一致性；启动预热（`resetDictCache`）仍保留回填逻辑。
4. **测试中发现的历史脏数据**：9911 号设备名称在历史导入时已是二次编码乱码，测试中已用 SQL 修正为「电动螺丝刀」；为避免控制台/HTTP 编码干扰，可见性断言改用 ASCII 的 `machineryCode` 字段，验证结束后已恢复原编码。

## 6. 测试结论

CACHE-03 通过全部验收标准：修改后 1 秒内可见新值（实测毫秒级）、并发无超过 1s 的脏读（5161 次采样 0 违例）、日志有完整的双删记录且间隔 500ms，且未引入性能回退。WBS 状态更新为“已完成”，课程要求第 1 条（Memcached 缓存 + 写库后更新缓存）由“未开始”调整为“部分完成”（CACHE-00、CACHE-03 已落地，CACHE-02/04/05/06 待开发）。
