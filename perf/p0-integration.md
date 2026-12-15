# P0 集成验证记录

2026-12-13 在独立 Docker 内部网络中验证，未发布宿主端口。使用 JDK 21 构建的 ktg-admin.jar、三个后端实例、MySQL 8.0.46 一主两从、Redis、RabbitMQ、Memcached。MySQL 以临时空库启动，使用项目初始化脚本。测试环境省略 MinIO、Neo4j、Vue 静态页面及告警，登录用的验证码仅在临时库中关闭。测试执行时未改动已有业务库。

## Nginx 请求分布

使用项目的前端 Nginx 配置和入口脚本，分别启动三种策略。复用 `docker/lb/probe.py` 的并发和计时逻辑，将目标改为 `/prod-api/mes/optimization/health`，按响应头 `X-Upstream` 统计。每种策略使用 12 个不同 /24 的回环来源，每个来源串行 20 次。全部 720 次请求返回 HTTP 200 和业务码 200，没有上游重试。

| 策略 | 172.18.0.6 | 172.18.0.9 | 172.18.0.10 | 固定单节点的来源 | 请求/秒 | P95 毫秒 |
|---|---:|---:|---:|---:|---:|---:|
| round_robin | 80 | 80 | 80 | 0/12 | 1047.72 | 13.47 |
| least_conn | 68 | 85 | 87 | 0/12 | 2827.57 | 6.72 |
| ip_hash | 80 | 80 | 80 | 12/12 | 2926.54 | 5.99 |

这是单轮健康接口测试，受 JVM 预热和测试顺序影响，不能据此推断真实生产吞吐或算法优劣。另有 [模拟慢节点的可复现实验](lb-comparison.md)，执行 `python3 scripts/lb-compare.py` 可复测。

## 业务与中间件

| 验证 | 结果 |
|---|---|
| 首次部署 | 修复 MySQL 挂载脚本执行权限后启动成功，Flyway V1 至 V6 均成功 |
| 路由探针 | 四次普通读依次落到 1625e7ceb7f9、36d06ca2b9bd、1625e7ceb7f9、36d06ca2b9bd。主库读、事务读和 FOR UPDATE 均命中 eed9db2692f4 |
| 真实业务 | 库存流水列表与首页工单进度各调用两次。MySQL performance_schema 语句摘要显示两个从库各收到一次流水明细和一次工单列表查询，主库没有匹配的明细查询 |
| MQ 自检 | 开启 MQ 后环境检查返回 rabbitmq UP。该检查验证 TCP 连接，未测试消息全生命周期 |
| RMI 和 SOAP | 临时订单 SO-P0-0012 按完整单号查询成功，前缀 SO-P0-001 和含通配符的 SO-P0-% 均未返回订单 |

## 本地回归

- Maven 使用 JDK 21、Lombok 1.18.34，执行 `mvn -Dlombok.version=1.18.34 -pl ktg-admin -am test`。245 项中 244 项通过、1 项知识图谱测试跳过。后端打包通过。
- `pwsh -NoProfile -File scripts/tests/regression-core.test.ps1` 的 20 个正反校验通过。
- `python3 -B scripts/tests/test_mes_preflight.py` 的 3 个测试通过，覆盖重复初始化、自定义项目已有数据卷保护和错误配置。
- 未执行完整的前端镜像构建、浏览器操作或涉及所有可选服务的整套 PowerShell 回归。
