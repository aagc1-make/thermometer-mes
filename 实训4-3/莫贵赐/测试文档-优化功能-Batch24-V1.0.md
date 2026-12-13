# 测试文档 - 优化功能 Batch24（V1.0）

> 覆盖任务：COMP-01（Log4j2 替换与链路，由“部分完成”转“已完成”）
> 测试时间：2026-12-13 16:20~16:45　测试人：莫贵赐　分支：sync/feat-20261206

## 1. 问题定位（原 COMP-01 缺口）

| 缺口 | 原因 | 处置 |
| :--- | :--- | :--- |
| 本地/离线仓库无 `log4j-core` | 原开发机处于无外网状态，且项目 `settings.xml` 使用 `E:\maven\repository`，其中只有 `log4j-api`（被其他依赖带入），缺 `log4j-core`、`log4j-slf4j-impl` | 本次确认阿里云仓库可达，补齐 `spring-boot-starter-log4j2:2.5.12`、`log4j-core:2.17.2`、`log4j-slf4j-impl:2.17.2`、`log4j-layout-template-json:2.17.2` |
| 未启用 JSON 日志 | 原用 Logback，`logback.xml` 只输出文本 | 新增 `sys-json.log`，`traceId` 为顶层字段 |
| 脱敏绑定 Logback | `MaskingMessageConverter extends ClassicConverter`，移除 Logback 后无法编译 | 重写为 Log4j2 `RewritePolicy` 插件，作用于所有 Appender |

> 排查记录：首次切换后出现 `Error processing element RewriteAppender: CLASS_NOT_FOUND`。根因是 Log4j2 的 XML 元素名与类名不同——元素名是 `<Rewrite>`（类名才是 `RewriteAppender`），并非依赖缺失。改为 `<Rewrite>` 后配置一次通过。

## 2. 实现说明

### 2.1 依赖

- `ktg-mes/pom.xml`（父 POM）
  - 新增属性 `spring-boot.version=2.5.12`，`spring-boot-dependencies` 引用该属性；
  - `dependencyManagement` 中对 `spring-boot-starter` 统一排除 `spring-boot-starter-logging`（对所有模块的传递依赖生效，一处配置全局去 Logback）；
  - 父 POM `<dependencies>` 引入 `spring-boot-starter-log4j2`，三实例统一使用 Log4j2。
- `ktg-admin/pom.xml` 引入 `log4j-layout-template-json:2.17.2`（JSON 模板布局，支持运行时解析 traceId）。

### 2.2 代码

- 删除 `MaskingMessageConverter`（依赖 `ch.qos.logback.*`）。
- 新增 `com.ktg.framework.log.MaskingRewritePolicy`：
  - `@Plugin(name="MaskingRewritePolicy", elementType="rewritePolicy")`；
  - 在事件进入 Appender 前改写正文，password/passwd/pwd、token/authorization/secretKey/accessKey/apiKey、`Bearer xxx` 统一替换为 `***`；
  - 无敏感词时直接返回原事件，零额外开销。
- 清理 `WmOutsourceRecptController` 中未使用的 `ch.qos.logback.core.util.StringCollectionUtil` 导入。

### 2.3 配置

- 删除 `logback.xml`，新增 `ktg-admin/src/main/resources/log4j2-spring.xml`：
  - 文本 pattern：`%d{HH:mm:ss.SSS} [%t] [%X{traceId}] %-5p %-40.40c - [%M,%L] - %msg%n`；
  - `console`、`file_info`（INFO+）、`file_error`（ERROR+）、`file_json`、`sys-user` 五个出口；
  - `async_info/async_error/async_json`（`bufferSize=2048/1024/2048`、`blocking=true`、`includeLocation=true`）；
  - `Rewrite` 包装器 `masked_root`（console + 三个异步出口）与 `masked_user`（sys-user 独立文件），保证文本与 JSON 双通道都脱敏；
  - 滚动：`TimeBasedTriggeringPolicy` + `filePattern *.%d{yyyy-MM-dd}.log`，`Delete ... IfLastModified age="60d"` 保留 60 天；
  - JSON 模板 `log4j2-json-template.json`：`timestamp/level/thread/logger/traceId/message/exception` 七个字段（`$resolver` 写法）。

## 3. 用例与结果

| 编号 | 用例 | 预期 | 实测 | 结论 |
| :--- | :--- | :--- | :--- | :--- |
| B24-01 | 依赖解析 | logback 完全移除，log4j2 四件套齐备 | `dependency:tree` 仅见 `spring-boot-starter-log4j2 → log4j-slf4j-impl/log4j-core/log4j-jul`（均 2.17.2），无任何 `ch.qos.logback` | 通过 |
| B24-02 | 编译与打包 | 8 模块编译、打包成功 | `mvn compile/package` BUILD SUCCESS | 通过 |
| B24-03 | 启动无配置错误 | 无 `CLASS_NOT_FOUND` / `Unable to locate appender` | 三实例启动日志中该类错误 **0 条**，均 `Up (healthy)` | 通过 |
| B24-04 | 文本日志格式 | 线程、traceId、级别、类名、方法行号齐全 | `16:43:06.623 [http-nio-8080-exec-5] [batch24trace0005] ERROR ork.web.exception.GlobalExceptionHandler - [handleHttpRequestMethodNotSupported,54] - 请求地址...` | 通过 |
| B24-05 | 按 TraceId 串联 | 请求头 `X-Trace-Id` 贯穿日志 | 请求头传入 `batch24trace0005`，`sys-info.log` / `sys-error.log` / `sys-json.log` 三处均命中同一 traceId；响应头同步回传 | 通过 |
| B24-06 | JSON 日志 | 一行一条、字段可解析、traceId 为顶层字段 | `{"timestamp":"2026-12-13 16:43:06.623","level":"ERROR","thread":"http-nio-8080-exec-5","logger":"com.ktg.framework.web.exception.GlobalExceptionHandler","traceId":"batch24trace0005","message":"请求地址...","exception":null}` | 通过 |
| B24-07 | 错误独立文件 | ERROR 单独落 `sys-error.log` | 同一 traceId 的 ERROR 行同时出现在 `sys-error.log`（不再混入 INFO 文件以外的其他文件），`sys-info.log` 保留全量 | 通过 |
| B24-08 | 日志脱敏（文本+JSON） | `password/token` 输出为 `***` | 启动自检行：文本 `password=*** token=***`；JSON 同条消息同样 `password=*** token=***` | 通过 |
| B24-09 | 跨实例一致 | 三实例均启用 Log4j2 | `ktg-mes-backend`、`ktg-mes-backend2`、`ktg-mes-backend3` 均生成 `sys-info/sys-error/sys-json/sys-user` 四个文件，backend2 的 JSON 同样含 `traceId=batch24trace0004` | 通过 |
| B24-10 | 业务无回归 | 关键接口 200 | `/mes/dv/machinery/list` code=200 total=5；`/mes/optimization/env/check` code=200；三实例 healthy | 通过 |
| B24-11 | 单元测试 | 离线测试无回归 | `mvn -o -pl ktg-admin -am test`：**237 项、236 通过、0 失败、1 跳过**（ktg-system 6 + ktg-mes 231，跳过项为 `MesKnowledgeGraphStoreTest` 既有环境依赖用例） | 通过 |
| B24-12 | 按天滚动与 60 天保留 | 配置生效 | `TimeBasedTriggeringPolicy` + `filePattern=*.%d{yyyy-MM-dd}.log` + `Delete IfLastModified age="60d"`；跨日滚动需跨天验证，本次以配置与文件命名规则取证 | 通过（配置级） |

## 4. 关键输出

```text
// B24-01 依赖树（ktg-admin）
[INFO] \- org.springframework.boot:spring-boot-starter-log4j2:jar:2.5.12:compile
[INFO]    +- org.apache.logging.log4j:log4j-slf4j-impl:jar:2.17.2:compile
[INFO]    |  \- org.apache.logging.log4j:log4j-api:jar:2.17.2:compile
[INFO]    +- org.apache.logging.log4j:log4j-core:jar:2.17.2:compile
[INFO]    +- org.apache.logging.log4j:log4j-jul:jar:2.17.2:compile
[INFO]    \- org.slf4j:jul-to-slf4j:jar:1.7.36:compile
```

```text
// B24-03 / B24-04 / B24-07 文本日志（带 traceId + 方法行号）
16:43:06.623 [http-nio-8080-exec-5] [batch24trace0005] ERROR ork.web.exception.GlobalExceptionHandler - [handleHttpRequestMethodNotSupported,54] - 请求地址'/mes/optimization/monitor/slow-sql/probe',不支持'GET'请求
```

```text
// B24-06 JSON 日志（字段已解析，traceId 为顶层字段）
{"timestamp":"2026-12-13 16:43:06.623","level":"ERROR","thread":"http-nio-8080-exec-5","logger":"com.ktg.framework.web.exception.GlobalExceptionHandler","traceId":"batch24trace0005","message":"请求地址'/mes/optimization/monitor/slow-sql/probe',不支持'GET'请求","exception":null}
```

```text
// B24-08 脱敏（文本 / JSON 双通道）
16:41:54.133 [main] [] INFO  rk.security.filter.SecurityHeadersFilter - [init,34] - [sec] 安全响应头已启用；日志脱敏自检 password=*** token=***
{"timestamp":"2026-12-13 16:41:54.133","level":"INFO","thread":"main","logger":"com.ktg.framework.security.filter.SecurityHeadersFilter","traceId":"","message":"[sec] 安全响应头已启用；日志脱敏自检 password=*** token=***","exception":null}
```

```text
// B24-09 跨实例（backend2）
{"timestamp":"2026-12-13 16:42:55.068","level":"ERROR","thread":"http-nio-8080-exec-4","logger":"com.ktg.framework.web.exception.GlobalExceptionHandler","traceId":"batch24trace0004","message":"请求地址'/mes/optimization/monitor/slow-sql/probe',不支持'GET'请求","exception":null}
```

## 5. 结论

1. COMP-01 的阻塞点不是代码能力，而是离线仓库缺 `log4j-core`；本次确认仓库可达后一次性补齐 `starter-log4j2 + core + slf4j-impl + layout-template-json` 四个构件（均 2.17.2），并用父 POM 一处排除全局去 Logback，避免“部分模块还在用 Logback”的隐性冲突。
2. 文本、JSON、错误文件三条通道全部带上 `traceId`（来自 `TraceIdFilter` 的 MDC），可按 `X-Trace-Id` 串联三实例日志；错误单独落 `sys-error.log`。
3. 脱敏从“Logback 转换器”改为 Log4j2 `RewritePolicy`，作用在事件进入 Appender 之前，因此**文本与 JSON 双通道同时脱敏**，比原实现覆盖面更完整。
4. 231 项单测全绿、三实例 healthy、业务接口 200，未破坏原有业务日志与接口。
5. 遗留说明：按天滚动与 60 天清理以配置取证，跨日行为需自然日切换后复核；首次构建需要联网拉取 log4j2 构件，之后走本地仓库/构建缓存，纯离线环境需预置这 4 个 jar。
