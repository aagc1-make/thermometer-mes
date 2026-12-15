# DOC-04 组件复用清单（V1.1）

> 交付物对应任务：`COMP-04`（选做组件应用）+ `DOC-04`（组件复用清单，WBS v1.2 新增）
> 编写/修订日期：2026-12-13　代码版本：`ktg-mes-backend:3.8.2`
> 团队成员（4 人）：**莫贵赐、杨富强、王涵、范子腾**
> 归属说明：仓库 Git 提交记录中可核验作者为 `杨富强`（46 次，含 COMP-01~04/CACHE/DB/LB/MQ/GRAPH 等主体提交）、`aagc1-make`（46 次，含 Log4j2 2.17.2 离线构建/OPS-05/AI/知识库）、`WH`（7 次，前端侧边栏与流程联动），以及 `实训4-3/莫贵赐/` 文档署名 `莫贵赐`。下表**区分“仓库提交/文档证据”与“团队答辩认领分工”**，且**每位成员均对应至少 2 个独立第三方 Java 组件**（不再把同一个 Guava 库的两个类重复折算为两个组件）。

## 1. 组件版本矩阵（3 个必做 + 7 个选做/核心第三方组件）

| 类别 | 组件 | artifact 坐标 | 引入方式 | 主要用途 | 落地位置 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| 必做 | Log4j2 | `org.springframework.boot:spring-boot-starter-log4j2`（2.17.2） | 父 POM 统一替换 Logback（`backend/ktg-mes/pom.xml` L255-L258） | 异步落盘、JSON 结构化日志、TraceId 串联、脱敏重写策略 | `log4j2-spring.xml`、`MaskingRewritePolicy` |
| 必做 | Apache POI | `org.apache.poi:poi-ooxml:4.1.2` | 根 POM 管理（`backend/ktg-mes/pom.xml` L33/L143） | SXSSF 10 万行流式导出、Excel 模板校验导入、Word/PPT 文档生成 | `SxssfExportService`、`PoiImportService`、`PoiDocumentService`、`ExcelUtil` |
| 必做 | Jackson | `com.fasterxml.jackson.core:jackson-databind` | 既有（`ktg-common/pom.xml` L58-L59） | 全局日期格式与 Long 防精度丢失、异步任务/大屏事件/图谱 JSON 编解码 | `ApplicationConfig`、`AsyncTaskRegistry`、`ScreenEventPublisher`、`MesCacheManager` |
| 选做 | Google Guava | `com.google.guava:guava:29.0-jre` | `ktg-mes/pom.xml` L34-L64（排除编译期注解传递依赖） | 令牌桶限流（`RateLimiter`）、防穿透布隆过滤器（`BloomFilter`）、本地缓存（`CacheBuilder`）、参数校验与字符串工具 | `ComponentReuseService` |
| 选做 | Caffeine | `com.github.ben-manes.caffeine:caffeine` | `ktg-common/pom.xml` L118-L119 | 多级缓存 L1 进程内高速缓存与命中率统计 | `MesCacheManager` |
| 选做 | Spymemcached | `net.spy:spymemcached` | `ktg-common/pom.xml` L126 | 可插拔 L2 Memcached 分布式缓存客户端与超时降级 | `MesCacheManager` |
| 选做 | Commons Lang3 | `org.apache.commons:commons-lang3:3.12.0` | 既有（`ktg-common` 传递依赖） | 字符串判定/截断/补零、随机追踪号、分段计时 | `ComponentReuseService` |
| 选做 | Commons IO | `commons-io:commons-io:2.11.0` | 既有（`ktg-common` 传递，根 POM 管理版本） | 运维快照文件读写、扩展名与大小校验 | `ComponentReuseService` |
| 选做 | Commons Collections4 | `org.apache.commons:commons-collections4:4.4` | 既有（`poi-ooxml` 传递） | 集合空判定，避免手写 `null`/空集合判断 | `ComponentReuseService` |
| 选做 | Commons Codec | `commons-codec:commons-codec:1.15` | 既有（`poi` 传递） | 组件清单 MD5 / SHA-256 数据指纹 | `ComponentReuseService` |

> 选做组件统一演示类：`backend/ktg-mes/ktg-mes/src/main/java/com/ktg/mes/optimization/component/ComponentReuseService.java`
> 对外端点：`backend/ktg-mes/ktg-mes/src/main/java/com/ktg/mes/optimization/controller/OptimizationController.java`

## 2. 成员 → 独立组件 → 引用类/方法 → 代码位置

### 莫贵赐（3 个独立组件：Google Guava + Caffeine + Apache POI）

> 归属依据：`实训4-3/莫贵赐/` 方案/测试/海报与脚本署名；组件认领对应限流防穿透、L1 本地缓存与文档导入导出链路。

| 独立组件 | 引用类/方法 | 代码位置 | 可检索关键字 |
| :--- | :--- | :--- | :--- |
| Google Guava | `RateLimiter#create/tryAcquire`、`BloomFilter#create/put/mightContain`、`CacheBuilder#newBuilder`、`Preconditions#checkArgument`、`Splitter`/`Joiner` | `ComponentReuseService.java` L86、L89-L98、L112-L184、L279-L330、L446-L471 | `RateLimiter.create`、`BloomFilter.create`、`CacheBuilder.newBuilder` |
| Caffeine | `com.github.benmanes.caffeine.cache.Caffeine#newBuilder/maximumSize/expireAfterWrite/recordStats` | `MesCacheManager.java` L136 | `Caffeine.newBuilder` |
| Apache POI | `SXSSFWorkbook`、`XWPFDocument`、`XMLSlideShow` | `SxssfExportService.java` L51、`PoiDocumentService.java` L31/L68、`ExcelUtil.java` L1205 | `new SXSSFWorkbook`、`new XWPFDocument`、`new XMLSlideShow` |

### 杨富强（3 个独立组件：Log4j2 + Commons Lang3 + Commons IO）

> 归属依据：Git 提交作者 `杨富强`（46 次提交，直接包含 `COMP-01` Log4j2 切换与 `COMP-04` `ComponentReuseService` 提交）。

| 独立组件 | 引用类/方法 | 代码位置 | 可检索关键字 |
| :--- | :--- | :--- | :--- |
| Log4j2 | `org.apache.logging.log4j.core.appender.rewrite.RewritePolicy`、`JsonTemplateLayout`、`AsyncAppender` | `MaskingRewritePolicy.java` L32、`backend/ktg-mes/ktg-admin/src/main/resources/log4j2-spring.xml` | `implements RewritePolicy`、`spring-boot-starter-log4j2` |
| Commons Lang3 | `StringUtils#isBlank/isNotBlank/abbreviate/defaultIfBlank/leftPad/trimToEmpty`、`RandomStringUtils#randomAlphanumeric`、`StopWatch#createStarted/split` | `ComponentReuseService.java` L148/L191-L192、L208、L332-L365 | `StringUtils.isBlank`、`RandomStringUtils.randomAlphanumeric`、`StopWatch.createStarted` |
| Commons IO | `FileUtils#writeStringToFile/readFileToString/sizeOf`、`FilenameUtils#getExtension` | `ComponentReuseService.java` L367-L394 | `FileUtils.writeStringToFile`、`FilenameUtils.getExtension` |

### 王涵（2 个独立 Java 组件：Commons Collections4 + Jackson，另含前端通用组件复用）

> 归属依据：Git 提交作者 `WH`（7 次前端流程与菜单联动提交）；Java 组件认领对应集合工具与全局 JSON 序列化规范。

| 独立组件 | 引用类/方法 | 代码位置 | 可检索关键字 |
| :--- | :--- | :--- | :--- |
| Commons Collections4 | `org.apache.commons.collections4.CollectionUtils#isEmpty/isNotEmpty` | `ComponentReuseService.java` L263、L396-L412、L454 | `CollectionUtils.isEmpty`、`CollectionUtils.isNotEmpty` |
| Jackson | `Jackson2ObjectMapperBuilderCustomizer`、`com.fasterxml.jackson.databind.ObjectMapper#writeValueAsString/readValue` | `ApplicationConfig.java` L52、`AsyncTaskRegistry.java` L32、`ScreenEventPublisher.java` L36、`BusinessGraphClient.java` L34 | `Jackson2ObjectMapperBuilderCustomizer`、`ObjectMapper` |
| 前端复用组件（加分项） | `MesSearchForm`、`MesProTable`（复用 3 处） | `ktg-mes-ui/src/views/mes/md/unitmeasure`、`md/itemtype`、`dv/machinerytype` | `MesSearchForm`、`MesProTable` |

### 范子腾（2 个独立组件：Commons Codec + Spymemcached）

> 归属依据：团队分工认领（对应数据摘要校验与课程点名的 Memcached 缓存客户端链路；本地验证与 P0/P1 集成验收环境工作区）。

| 独立组件 | 引用类/方法 | 代码位置 | 可检索关键字 |
| :--- | :--- | :--- | :--- |
| Commons Codec | `org.apache.commons.codec.digest.DigestUtils#md5Hex/sha256Hex` | `ComponentReuseService.java` L414-L427 | `DigestUtils.md5Hex`、`DigestUtils.sha256Hex` |
| Spymemcached | `net.spy.memcached.MemcachedClient`、`ConnectionFactoryBuilder`、`AddrUtil#getAddresses` | `MesCacheManager.java` L47、L92、L187 | `new MemcachedClient`、`AddrUtil.getAddresses` |

### 逐人核对结论（均按“独立第三方组件”计数，无同库重复折算）

| 成员 | 独立组件数 | 对应组件 | 归属口径 | 是否达标（≥2） |
| :--- | :---: | :--- | :--- | :---: |
| 莫贵赐 | 3 | Google Guava、Caffeine、Apache POI | 文档署名 + 团队分工认领 | 达标 |
| 杨富强 | 3 | Log4j2、Commons Lang3、Commons IO | Git 提交证据（`杨富强`） | 达标 |
| 王涵 | 2（+前端 2） | Commons Collections4、Jackson（+ `MesSearchForm`/`MesProTable`） | Git 提交（`WH`）+ 团队分工认领 | 达标 |
| 范子腾 | 2 | Commons Codec、Spymemcached | 团队分工认领 + 验收联调 | 达标 |

> 团队级复查：3 项必做（Log4j2、Apache POI、Jackson）全部落地；7 项选做/核心独立组件（Guava、Caffeine、Spymemcached、Commons Lang3、Commons IO、Commons Collections4、Commons Codec）全部在主代码中真实调用，4 位成员每人均覆盖 ≥ 2 个不同 artifact 的独立组件。

## 3. 可检索验证方式

在仓库根目录执行以下命令，均可直接命中真实引用（非注释）：

```bash
# Guava：限流 + 布隆 + 本地缓存
grep -rn "RateLimiter\.\|BloomFilter\.\|CacheBuilder\." backend/ktg-mes/ktg-mes/src/main/java/com/ktg/mes/optimization/component/
# Commons Lang3 / IO / Collections4 / Codec
grep -rn "StringUtils\.\|RandomStringUtils\.\|StopWatch\.\|FileUtils\.\|CollectionUtils\.\|DigestUtils\." backend/ktg-mes/ktg-mes/src/main/java/com/ktg/mes/optimization/component/
# Caffeine / Spymemcached / Log4j2 / POI / Jackson
grep -rn "Caffeine\.newBuilder\|new MemcachedClient\|implements RewritePolicy\|new SXSSFWorkbook\|new XWPFDocument\|Jackson2ObjectMapperBuilderCustomizer" backend/ktg-mes/ktg-common/src/main/java/ backend/ktg-mes/ktg-framework/src/main/java/ backend/ktg-mes/ktg-mes/src/main/java/com/ktg/mes/optimization/
```

运行期验证（三实例任一入口，需带登录 token）：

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

1. 3 项必做组件与 7 项选做/核心独立组件均在主代码中有真实调用与职责，非注释或空壳依赖。
2. 逐人核对：莫贵赐 3 个、杨富强 3 个、王涵 2 个（另含前端复用组件 2 个）、范子腾 2 个，全部按独立 artifact 统计且满足“每人至少复用两个组件”的验收口径。
3. 成员归属严格区分了 Git 提交/文档署名证据与团队答辩认领分工；如答辩前组内有微调，仅需更新第 2 节认领表，对应代码位置与实跑证据（`测试文档-优化功能-Batch19-V1.0.md`、`测试文档-优化功能-Batch24-V1.0.md`、`perf/cache-p1.md`）均保持有效。
