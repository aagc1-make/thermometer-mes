# 测试文档 - 优化功能 Batch10（V1.0）

> 覆盖任务：API-01（OpenAPI/Swagger）、SEC-01（企业级安全加固）、COMP-01（TraceId 与异步日志，部分完成）、COMP-03（Jackson 全局规范）
> 测试时间：2026-12-13　测试人：莫贵赐　分支：sync/feat-20261206

## 1. 测试环境

| 项 | 值 |
| :--- | :--- |
| 宿主机 | Windows 10 / Docker Desktop，PowerShell 5 |
| 后端 | `ktg-mes-backend:3.8.2` × 3（18080/18082/18083） |
| 前端/网关 | `ktg-mes-ui:3.8.2`（Nginx，18000） |
| 安全组件 | Spring Security + JWT、Springfox OAS3、Logback 1.2 |
| 账号 | `admin / admin123`（测试前关闭验证码） |

## 2. 实现说明

- **API-01**：沿用项目已引入的 Springfox OAS3（`swagger.enabled=true`，`SwaggerConfig`），为 `OptimizationController` 增加 `@Api(tags=...)` 与全部演示接口的 `@ApiOperation`，使 screen/graph/export/monitor 类接口出现在在线文档并可携带 JWT 调试。
- **SEC-01**：
  - 移除 `SecurityConfig` 中 `/druid/**` 的匿名放行（Druid 监控页需鉴权，且 `statViewServlet.enabled=false` 时本身 404）；
  - `SecurityHeadersFilter`：统一注入 `X-Content-Type-Options`、`X-Frame-Options`、`X-XSS-Protection`、`Referrer-Policy`、`Permissions-Policy`；
  - `MaskingMessageConverter` + logback `%maskedMsg`：日志中的 `password/pwd/token/authorization/secretKey/accessKey/Bearer` 统一替换为 `***`；
  - 敏感配置环境变量化：`application-druid.yml` 被 Git 忽略，仓库内 `application-druid.example.yml` 仅保留 `${MES_DB_*}` 占位。
- **COMP-01（部分）**：`TraceIdFilter` 为每个请求生成/透传 16 位 TraceId 写入 MDC，logback pattern 输出 `[traceId]` 并在响应头回传 `X-Trace-Id`；日志改用 Logback `AsyncAppender` 异步落盘，保留按天滚动、60 天、`sys-error.log` 单独错误文件。本地 Maven 仓库无 `log4j-core`，暂未替换为 Log4j2。
- **COMP-03**：`ApplicationConfig` 统一 Jackson：时间格式 `yyyy-MM-dd HH:mm:ss`；`Long` 包装类型序列化为字符串（主键防 JS 精度丢失），原始 `long`（分页 total）保持数字。

## 3. 用例与结果

| 编号 | 用例 | 预期 | 实测 | 结论 |
| :--- | :--- | :--- | :--- | :--- |
| B10-01 | 访问 `/prod-api/v3/api-docs` | 包含优化接口 | 149 条路径，其中 14 条 `/mes/optimization/*`（cache/screen/db/doc/chart/degrade/env） | 通过 |
| B10-02 | 访问 Swagger UI | 页面可打开 | `/prod-api/swagger-ui/index.html` 200（3129 字节） | 通过 |
| B10-03 | 未带 token 访问 `/druid/index.html` | 被拦截或不可用 | 404（匿名放行已移除且 statViewServlet 关闭） | 通过 |
| B10-04 | 响应安全头 | 包含 nosniff/frame/xss/referrer | `X-Content-Type-Options: nosniff`、`X-Frame-Options: SAMEORIGIN`、`X-XSS-Protection: 1; mode=block`、`Referrer-Policy`、`X-Trace-Id: e2b5ad633b3f41ce` | 通过 |
| B10-05 | 日志脱敏 | 敏感字段替换为 *** | 启动自检日志输出 `[sec] 安全响应头已启用；日志脱敏自检 password=*** token=***` | 通过 |
| B10-06 | TraceId 串联 | 请求日志带 traceId | 设备列表请求日志 `[http-nio-8080-exec-14] [4c90f5d344ae4c69] ... [cache] MISS cache=dv_machinery_list` | 通过 |
| B10-07 | 时间格式统一 | `yyyy-MM-dd HH:mm:ss` | `"createTime":"2026-10-24 09:38:51"`、`"updateTime":"2026-12-13 10:44:02"` | 通过 |
| B10-08 | Long 精度 | 主键字符串、total 数字 | `"machineryId":"9911"`，`"total":5` | 通过 |

## 4. 关键输出

```
# B10-01 Swagger 路径（节选）
/dev-api/mes/optimization/cache/dashboard
/dev-api/mes/optimization/cache/preheat
/dev-api/mes/optimization/db/replica
/dev-api/mes/optimization/db/routing
/dev-api/mes/optimization/screen/region
/dev-api/mes/optimization/screen/summary
...

# B10-04 响应头
X-Content-Type-Options: nosniff
X-Frame-Options: SAMEORIGIN
X-XSS-Protection: 1; mode=block
Referrer-Policy: strict-origin-when-cross-origin
X-Trace-Id: e2b5ad633b3f41ce

# B10-05 脱敏自检
11:39:36.236 [main] [] INFO SecurityHeadersFilter - [sec] 安全响应头已启用；日志脱敏自检 password=*** token=***

# B10-06 TraceId
11:41:02.890 [http-nio-8080-exec-14] [4c90f5d344ae4c69] INFO MesCacheManager - [cache] MISS cache=dv_machinery_list ...
```

```json
// B10-07 / B10-08 设备列表响应（节选）
{"total":5,"rows":[{"createTime":"2026-10-24 09:38:51","updateTime":"2026-12-13 10:44:02",
 "machineryId":"9911","machineryTypeId":"9901"}]}
```

## 5. 已知限制

1. COMP-01 未替换为 Log4j2：本地 `.m2` 仅有 `log4j-api/log4j-to-slf4j`，无 `log4j-core`；已用 Logback AsyncAppender 达到异步落盘 + TraceId + 60 天滚动 + 错误单独文件的效果。
2. Swagger 在线文档沿用 Springfox（项目既有技术栈），未新增 Knife4j 依赖，避免离线构建失败。
3. `/actuator/health` 未引入（无 actuator 依赖），探活使用业务端点 `/mes/optimization/health`，安全口径由 Spring Security 统一控制。

## 6. 结论

API-01 / SEC-01 / COMP-03 用例全部通过，COMP-01 除“Log4j2 替换”外的链路能力（TraceId、异步、滚动、错误分离）全部落地；在线接口文档已覆盖大屏、缓存、读写分离、导出与监控类接口。
