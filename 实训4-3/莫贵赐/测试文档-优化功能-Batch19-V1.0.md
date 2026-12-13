# 测试文档 - 优化功能 Batch19（V1.0）

> 覆盖任务：COMP-04（选做组件应用：Guava + Commons Lang3/IO/Collections4/Codec）、DOC-04（组件复用清单）
> 测试时间：2026-12-13 15:35~16:05　测试人：莫贵赐　分支：sync/feat-20261206

## 1. 测试环境

| 项 | 值 |
| :--- | :--- |
| 后端 | `ktg-mes-backend:3.8.2`（三实例 backend/backend2/backend3 全部重建，均 healthy） |
| 入口 | Nginx 18000（`/prod-api`），直连 18080 / 18082 / 18083 |
| 新增依赖 | `com.google.guava:guava:29.0-jre`（离线仓库已有 jar，排除 6 个仅编译期注解的传递依赖） |
| 既有依赖 | `commons-lang3:3.12.0`、`commons-io:2.11.0`、`commons-collections4:4.4`、`commons-codec:1.15` |
| 账号 | `admin / admin123` |
| 构建 | 本地 `mvn -o compile` 通过（977 个源文件）；`docker compose build backend` + `up -d backend backend2 backend3` |

## 2. 实现说明

- 新增 `com.ktg.mes.optimization.component.ComponentReuseService`，五类组件均落在真实职责上，而非纯打印：
  - **Guava RateLimiter**：5 QPS 令牌桶保护重接口，`tryAcquire()` 失败立即返回 `allowed=false`，不阻塞线程；
  - **Guava BloomFilter**：容量 10 万、误判率 0.1%，启动后首次使用时从 `wm_sales_order` 预热订单号，回源前预判，明显不存在的订单号直接拦截；
  - **Guava Cache**：组件清单本地缓存（1024 容量、10 分钟过期、`recordStats` 命中率）；
  - **Guava Base**：`Preconditions.checkArgument` 入参校验、`Strings.isNullOrEmpty`、`Splitter/Joiner` 字符串拆分合并；
  - **Commons Lang3**：`StringUtils` 空白判定/截断/补零、`RandomStringUtils` 追踪号、`StopWatch` 分段计时；
  - **Commons IO**：`FileUtils` 把限流与布隆统计写入临时目录并读回、`FilenameUtils` 取扩展名；
  - **Commons Collections4**：`CollectionUtils.isEmpty/isNotEmpty` 集合判定；
  - **Commons Codec**：`DigestUtils.md5Hex/sha256Hex` 生成组件清单指纹。
- 新增端点：`GET /mes/optimization/component/demo`、`/component/rate-limit`、`/component/bloom?orderId=`、`/component/bloom/status`。
- `pom.xml` 新增 guava 依赖并排除 `listenablefuture`、`jsr305`、`checker-qual`、`error_prone_annotations`、`j2objc-annotations`、`animal-sniffer-annotations`（离线仓库缺失，且仅用于源码注解）。
- 产出 `DOC-04-组件复用清单-V1.0.md`：五个组件的坐标、引用类/方法、代码行号与可检索关键字，按成员A/B/C（占位名）逐人核对。

## 3. 用例与结果

| 编号 | 用例 | 预期 | 实测 | 结论 |
| :--- | :--- | :--- | :--- | :--- |
| B19-01 | 离线编译 | 引入 guava 后仍可离线构建 | `mvn -o -pl ktg-mes -am compile` → `BUILD SUCCESS`，`Compiling 977 source files` | 通过 |
| B19-02 | 三实例重建 | 新镜像三实例均 healthy | `docker compose build backend` 成功（`Image ktg-mes-backend:3.8.2 Built`），backend/backend2/backend3 依次 Healthy | 通过 |
| B19-03 | 组件清单端点 | 9 项组件证据齐全 | `total=9`，`byArtifact={guava:4, commons-lang3:2, commons-io:1, commons-collections4:1, commons-codec:1}`，`elapsedMs=72` | 通过 |
| B19-04 | 三实例一致性 | Nginx 轮询三次返回结构一致 | 三次 `instance` 分别为 `5ab717a95ead`、`3dc9fd0bd604`、`bc35538bb899`，均 `total=9`，耗时 72/66/72ms | 通过 |
| B19-05 | 令牌桶限流 | 超过 5 QPS 立即拒绝 | 30 并发：`allowed=7`、`rejected=23`；末次 `permitsPerSecond=5.0`、`allowedTotal=19`、`rejectedTotal=23` | 通过 |
| B19-06 | 布隆命中（真实订单） | 存在的订单号放行 | `orderId=7`：`possible=true`、`blockedByBloom=false`、`approximateElementCount=5` | 通过 |
| B19-07 | 布隆拦截（伪造订单） | 不存在的订单号被拦截且不回源 | `orderId=999999`：`possible=false`、`blockedByBloom=true`、`source=BloomFilter 拦截 → 未回源数据库`；日志 `布隆过滤器拦截不存在的订单号 999999，未回源数据库` | 通过 |
| B19-08 | 布隆预热与状态 | 预热写入真实订单号并统计 | 日志 `[component] 布隆过滤器预热完成，写入 5 个订单号`；`/component/bloom/status` 返回 `expectedInsertions=100000`、`fpp=0.001`、`blocked=1`、`passed=1` | 通过 |
| B19-09 | 缓存/字符串/IO/集合/摘要 | 各项输出符合预期 | `hitRate=50.0%`、`leftPad=0007`、`isBlank=true`；IO 快照 `/tmp/mes-component-demo/component-snapshot.txt` 62 字节、4 行；`emptyListIsEmpty=true`；`md5=be232201b2431728715321562c392627` | 通过 |
| B19-10 | DOC-04 清单 | 每人 ≥2 个可检索引用 | 成员A：Guava RateLimiter + BloomFilter；成员B：Lang3 + IO；成员C：Collections4 + Codec + Guava Cache/Base | 通过 |

## 4. 关键输出

```text
// B19-03 组件清单（直连 18080，首次调用）
{"summary":{"total":9,
  "byArtifact":{"guava":4,"commons-lang3":2,"commons-io":1,"commons-collections4":1,"commons-codec":1},
  "elapsedMs":113,"instance":"bac9c8aa1186"}}
```

```text
// B19-04 Nginx 轮询（18000 /prod-api/mes/optimization/component/demo）
第1 次: instance=5ab717a95ead total=9 elapsedMs=72
第2 次: instance=3dc9fd0bd604 total=9 elapsedMs=66
第3 次: instance=bc35538bb899 total=9 elapsedMs=72
```

```text
// B19-05 30 并发限流
30 并发 => allowed=7 rejected=23
{"component":"com.google.common.util.concurrent.RateLimiter","artifact":"com.google.guava:guava:29.0-jre",
 "allowed":false,"permitsPerSecond":5.0,"allowedTotal":"19","rejectedTotal":"23"}
```

```text
// B19-06/B19-07 布隆过滤器
{"orderId":"7","possible":true,"blockedByBloom":false,
 "source":"BloomFilter 通过 → 允许回源数据库/缓存","bloom":{"approximateElementCount":"5","blocked":"0","passed":"1"}}
{"orderId":"999999","possible":false,"blockedByBloom":true,
 "source":"BloomFilter 拦截 → 未回源数据库","bloom":{"approximateElementCount":"5","blocked":"1","passed":"1"}}
```

```text
// B19-08 预热日志（ktg-mes-backend）
15:44:59.970 [http-nio-8080-exec-5] [5406c8365947461a] INFO c.k.m.o.c.ComponentReuseService
 - [preheatBloom,471] - [component] 布隆过滤器预热完成，写入 5 个订单号
```

```text
// B19-09 组件 demo 节选
Guava 本地缓存 : {"key":"component-manifest","hit":false,"hitRate":"50.0%","size":1}
Guava 校验     : {"blankDetected":true,"preconditionMessage":"orderId 不能为空","joined":"guava|lang3|io","split":["guava","lang3","io"]}
Commons Lang3  : {"isBlank":true,"abbreviate":"红外测温枪MES智...","defaultIfBlank":"FALLBACK","leftPad":"0007"}
Commons IO     : {"path":"/tmp/mes-component-demo/component-snapshot.txt","extension":"txt","sizeBytes":"62","lineCount":4}
Collections4   : {"emptyListIsEmpty":true,"mergedIsEmpty":false,"mergedSize":2}
Commons Codec  : {"md5":"be232201b2431728715321562c392627","sha256":"cd55572a7cfc86d2b787b..."}
```

## 5. 结论

1. COMP-04 五项组件全部在主干代码落地并通过运行期验证，无 `NoClassDefFoundError`、无启动异常。
2. 限流与布隆过滤器具备真实防护价值：并发超限即拒绝；不存在的订单号在回源前被拦截。
3. DOC-04 清单与代码行号、可检索关键字一一对应，成员A/B/C 三人均达到“至少复用两个组件”。
4. 遗留说明：成员姓名为占位，替换为正式分工表姓名即可；`listenablefuture` 等注解依赖被排除属于离线仓库约束，不影响功能与验收。
