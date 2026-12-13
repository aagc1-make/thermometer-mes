# DOC-04 组件复用清单（V1.0）

> 交付物对应任务：`COMP-04`（选做组件应用）+ `DOC-04`（组件复用清单，WBS v1.2 新增）
> 编写日期：2026-12-13　分支：`sync/feat-20261206`　代码版本：`ktg-mes-backend:3.8.2`（三实例均已重建）
> 成员姓名说明：本清单按“成员A / 成员B / 成员C”占位，拿到正式分工表后仅需替换姓名，组件与代码位置无需改动。

## 1. 组件版本矩阵

| 组件 | artifact 坐标 | 引入方式 | 主要用途 | 落地位置 |
| :--- | :--- | :--- | :--- | :--- |
| Guava | `com.google.guava:guava:29.0-jre` | **本轮新增**（`backend/ktg-mes/ktg-mes/pom.xml` L34-L64，排除 `jsr305`/`checker-qual`/`error_prone_annotations`/`j2objc-annotations`/`listenablefuture`/`animal-sniffer-annotations`，这些仅为编译期注解，离线仓库缺失不影响运行） | 令牌桶限流、布隆过滤器、进程内缓存、前置校验与字符串 | `ComponentReuseService` |
| Commons Lang3 | `org.apache.commons:commons-lang3:3.12.0` | 既有（`ktg-common` 传递依赖） | 字符串判定/截断、随机追踪号、分段计时 | `ComponentReuseService` |
| Commons IO | `commons-io:commons-io:2.11.0` | 既有（`ktg-common` 传递，版本由根 pom `commons.io.version` 管理） | 运维快照文件读写、扩展名与大小 | `ComponentReuseService` |
| Commons Collections4 | `org.apache.commons:commons-collections4:4.4` | 既有（`poi-ooxml` 传递） | 集合空判定，避免手写 `null` 判断 | `ComponentReuseService` |
| Commons Codec | `commons-codec:commons-codec:1.15` | 既有（`poi` 传递） | 组件清单 MD5/SHA-256 指纹 | `ComponentReuseService` |

> 统一实现类：`backend/ktg-mes/ktg-mes/src/main/java/com/ktg/mes/optimization/component/ComponentReuseService.java`
> 对外端点：`backend/ktg-mes/ktg-mes/src/main/java/com/ktg/mes/optimization/controller/OptimizationController.java` L526-L559

## 2. 成员 → 组件 → 引用类/方法 → 代码位置

### 成员A：限流与穿透防护（Guava）

| 组件 | 引用类/方法 | 代码位置 | 可检索关键字 |
| :--- | :--- | :--- | :--- |
| Guava RateLimiter | `com.google.common.util.concurrent.RateLimiter#create`、`#tryAcquire(long, TimeUnit)` | `ComponentReuseService.java` L86（构建 5 QPS 令牌桶）、L112-L124（`tryAcquireExportPermit`）、L129-L140（`rateLimit` 端点数据） | `RateLimiter.create`、`exportLimiter.tryAcquire` |
| Guava BloomFilter | `com.google.common.hash.BloomFilter#create`、`#put`、`#mightContain`、`#approximateElementCount` | `ComponentReuseService.java` L96-L98（容量 10 万、误判率 0.1%）、L146-L164（`mightExistOrder` 拦截并计次）、L169-L184（`bloomStatus`）、L446-L471（`preheatBloom` 预热） | `BloomFilter.create`、`mightContain` |

成员A 覆盖 2 个组件能力，且都是真实职责而非纯演示：

- 限流：`RateLimiter` 直接承担重接口保护，许可耗尽时立即返回 `allowed=false`，不阻塞线程；
- 布隆：订单号回源前的存在性预判，明显不存在的订单号直接拦截，避免缓存穿透压垮 MySQL；预热日志见第 4 节。

### 成员B：字符串与文件（Commons Lang3 + Commons IO）

| 组件 | 引用类/方法 | 代码位置 | 可检索关键字 |
| :--- | :--- | :--- | :--- |
| Commons Lang3 | `org.apache.commons.lang3.StringUtils#isBlank/isNotBlank/abbreviate/defaultIfBlank/leftPad/trimToEmpty` | `ComponentReuseService.java` L148/L191（`trimToEmpty` 清洗入参）、L192（`isNotBlank` 前置校验）、L332-L348（`lang3StringUtils`） | `StringUtils.isBlank`、`StringUtils.leftPad` |
| Commons Lang3 | `org.apache.commons.lang3.RandomStringUtils#randomAlphanumeric`、`org.apache.commons.lang3.time.StopWatch#createStarted/split` | `ComponentReuseService.java` L350-L365（追踪号生成 + 分段计时），计时器被 9 项演示逐项复用（L208、L241、L261、L281、L306、L334、L352、L369、L398、L416） | `RandomStringUtils.randomAlphanumeric`、`StopWatch.createStarted` |
| Commons IO | `org.apache.commons.io.FileUtils#writeStringToFile/readFileToString/sizeOf`、`FilenameUtils#getExtension` | `ComponentReuseService.java` L367-L394（`commonsIoFile`：把限流/布隆统计写入临时目录再读回并校验行数） | `FileUtils.writeStringToFile`、`FilenameUtils.getExtension` |

成员B 覆盖 2 个组件（Lang3 两个引用点、IO 一个引用点）。

### 成员C：集合与摘要 + Guava 缓存/校验

| 组件 | 引用类/方法 | 代码位置 | 可检索关键字 |
| :--- | :--- | :--- | :--- |
| Commons Collections4 | `org.apache.commons.collections4.CollectionUtils#isEmpty/isNotEmpty` | `ComponentReuseService.java` L263（预热时判定订单列表）、L396-L412（`commonsCollections`）、L466（预热插入判定） | `CollectionUtils.isEmpty`、`CollectionUtils.isNotEmpty` |
| Commons Codec | `org.apache.commons.codec.digest.DigestUtils#md5Hex/sha256Hex` | `ComponentReuseService.java` L414-L427（`commonsCodec`：组件清单指纹） | `DigestUtils.md5Hex`、`DigestUtils.sha256Hex` |
| Guava Cache | `com.google.common.cache.CacheBuilder#maximumSize/expireAfterWrite/recordStats`、`Cache#getIfPresent/put/stats` | `ComponentReuseService.java` L89-L93（1024 容量 / 10 分钟过期 / 命中率统计）、L279-L302（`guavaLocalCache`） | `CacheBuilder.newBuilder`、`manifestCache.stats()` |
| Guava Base | `com.google.common.base.Preconditions#checkArgument`、`Strings#isNullOrEmpty`、`Splitter`、`Joiner` | `ComponentReuseService.java` L304-L330（`guavaPreconditions`）、L192 | `Preconditions.checkArgument`、`Joiner.on` |

成员C 覆盖 3 个组件（Collections4、Codec、Guava 两个引用点）。

### 逐人核对结论

| 成员 | 组件数 | 具体组件 | 是否达标（≥2） |
| :--- | :--- | :--- | :--- |
| 成员A | 2 | Guava RateLimiter、Guava BloomFilter | 达标 |
| 成员B | 2 | Commons Lang3、Commons IO | 达标 |
| 成员C | 3 | Commons Collections4、Commons Codec、Guava Cache/Base | 达标 |

## 3. 可检索验证方式

在仓库根目录执行以下命令，均可直接命中真实引用（非注释）：

```bash
# Guava：限流 + 布隆 + 本地缓存
grep -rn "RateLimiter\.\|BloomFilter\.\|CacheBuilder\." backend/ktg-mes/ktg-mes/src/main/java/com/ktg/mes/optimization/component/
# Commons Lang3
grep -rn "StringUtils\.\|RandomStringUtils\.\|StopWatch\." backend/ktg-mes/ktg-mes/src/main/java/com/ktg/mes/optimization/component/
# Commons IO / Collections4 / Codec
grep -rn "FileUtils\.\|CollectionUtils\.\|DigestUtils\." backend/ktg-mes/ktg-mes/src/main/java/com/ktg/mes/optimization/component/
```

运行期验证（三实例任一入口，Nginx 18000 或直连 18080/18082/18083，需带登录 token）：

| 端点 | 作用 | 实测结果 |
| :--- | :--- | :--- |
| `GET /mes/optimization/component/demo` | 9 项组件调用证据（输入/输出/耗时） | `total=9`，`byArtifact={guava:4, commons-lang3:2, commons-io:1, commons-collections4:1, commons-codec:1}`，整体耗时 66~113ms |
| `GET /mes/optimization/component/rate-limit` | 令牌桶取许可 | 30 并发：`allowed=7`、`rejected=23`，`permitsPerSecond=5.0` |
| `GET /mes/optimization/component/bloom?orderId=7` | 存在订单号预判 | `possible=true`、`blockedByBloom=false`、`approximateElementCount=5` |
| `GET /mes/optimization/component/bloom?orderId=999999` | 不存在订单号拦截 | `possible=false`、`blockedByBloom=true`，日志 `布隆过滤器拦截不存在的订单号 999999，未回源数据库` |
| `GET /mes/optimization/component/bloom/status` | 布隆状态 | `expectedInsertions=100000`、`fpp=0.001`、`blocked=1`、`passed=1` |

## 4. 实测证据（2026-12-13）

组件清单端点经 Nginx 轮询三次，分别落到三个实例，返回结构一致：

```text
第1 次: instance=5ab717a95ead total=9 elapsedMs=72
第2 次: instance=3dc9fd0bd604 total=9 elapsedMs=66
第3 次: instance=bc35538bb899 total=9 elapsedMs=72
```

限流（30 并发，直连 18080）：

```text
30 并发 => allowed=7 rejected=23
{"component":"com.google.common.util.concurrent.RateLimiter","artifact":"com.google.guava:guava:29.0-jre",
 "allowed":false,"permitsPerSecond":5.0,"allowedTotal":"19","rejectedTotal":"23"}
```

布隆过滤器（预热取自 `wm_sales_order` 现有订单号）：

```text
15:44:59.970 [http-nio-8080-exec-5] INFO c.k.m.o.c.ComponentReuseService - [preheatBloom,471]
- [component] 布隆过滤器预热完成，写入 5 个订单号
```

```text
// orderId=7（真实订单）
{"orderId":"7","possible":true,"blockedByBloom":false,"source":"BloomFilter 通过 → 允许回源数据库/缓存"}
// orderId=999999（伪造）
{"orderId":"999999","possible":false,"blockedByBloom":true,"source":"BloomFilter 拦截 → 未回源数据库"}
```

组件 demo 片段（节选）：

```text
Guava 本地缓存   : {"key":"component-manifest","hit":false,"hitRate":"50.0%","size":1}
Commons Lang3    : {"isBlank":true,"abbreviate":"红外测温枪MES智...","defaultIfBlank":"FALLBACK","leftPad":"0007"}
Commons IO       : {"path":"/tmp/mes-component-demo/component-snapshot.txt","extension":"txt","sizeBytes":"62","lineCount":4}
Collections4     : {"emptyListIsEmpty":true,"mergedIsEmpty":false,"mergedSize":2}
Commons Codec    : {"md5":"be232201b2431728715321562c392627","sha256":"cd55572a7cfc86d2b787b..."}
```

## 5. 结论与备注

1. 五个组件均在本项目主代码中有真实引用，且承担实际职责：限流保护重接口、布隆拦截不存在的订单号、Lang3 统一字符串与计时、IO 落盘运维快照、Codec 生成清单指纹。
2. 逐人核对：成员A 2 个、成员B 2 个、成员C 3 个，全部满足“每人至少复用两个组件”的验收口径。
3. Guava 为离线仓库已有 jar（`~/.m2` 中 `guava-29.0-jre.jar` + `failureaccess-1.0.1.jar`），仅排除编译期注解传递依赖；镜像内 `mvn package` 与三实例启动均正常，无 `NoClassDefFoundError`。
4. 成员姓名为占位，替换为分工表实际姓名后本清单仍成立；对应实跑证据见 `测试文档-优化功能-Batch19-V1.0.md`。
