# 优化功能测试文档 · Batch6（大屏：UI-02 秒级数据推送链路）

| 项目 | 内容 |
| --- | --- |
| 被测系统 | 红外测温枪 MES（ktg-mes 3.8.2） |
| 测试范围 | WBS v1.2「阶段1」UI-02 业务事件 -> Redis Pub/Sub -> WebSocket 秒级推送 |
| 文档版本 | V1.0 |
| 测试日期 | 2026-12-13 |
| 测试结论 | **通过**。设备台账写入后，8080 与 8082 两个 WebSocket 客户端分别在 51ms / 57ms 收到推送事件，远小于 2s 验收线；8083 实例无大屏连接时仍记录订阅接收日志，证明 Pub/Sub 广播到全部实例；前端生产构建通过，大屏由 30s 轮询升级为“推送即刷新（300ms 合并）+30s 兜底轮询”。 |

## 1. 测试环境

| 项 | 值 |
| --- | --- |
| 后端实例 | `8080`（主实例，RMI 1099）/ `8082`（RMI 1101）/ `8083`（RMI 关闭） |
| 构建命令 | `mvn -B -pl ktg-admin -am -Dmaven.test.skip=true -Dlombok.version=1.18.34 clean package` |
| 前端构建 | `npm run build:prod`（Node 17+ 需 `NODE_OPTIONS=--openssl-legacy-provider`） |
| 中间件 | Redis（6379，Pub/Sub 频道 `mes:screen:event`）、MySQL 一主两从 |
| 验证脚本 | `ui02-ws-verify.js`（Node 原生 http upgrade，双实例订阅 + 一次写入） |
| 证据文件 | [perf/ui02-push-verify.txt](file:///e:/ktg/program/thermometer-mes-linkage/perf/ui02-push-verify.txt) |

## 2. 实现说明

| 位置 | 改动 |
| --- | --- |
| `ScreenEventPublisher`（新增） | 业务写成功后把 `{type, action, ts, time, data}` 序列化为 JSON 投递到 Redis 频道 `mes:screen:event`；发布异常只 WARN，不阻断业务 |
| `ScreenPushConfig`（新增） | 注册 `RedisMessageListenerContainer` 订阅上述频道，由 Spring 管理连接与重连 |
| `ScreenEventSubscriber`（新增） | 每个实例收到广播后记录 `[screen-push] redis receive`，并调用 `MesWebSocket.pushData` 推给本机大屏连接；无连接时只记录不推送 |
| `MesWebSocket` | 新增 `sessionCount()`，供订阅端判断是否有在线大屏 |
| `WmProductSalesController` | 销售出库（发货）新增/修改/删除/执行出库后发布 `sales` 事件 |
| `DvMachineryController` | 设备台账新增/修改/删除/导入后发布 `machinery` 事件 |
| `screen/index.vue` | 挂载时连接 `ws(s)://<host>/websocket/mes`，25s 心跳；收到事件后 300ms 合并触发 `loadAll()`；断线 3s 自动重连；顶栏显示“推送：已连接/重连中”；销毁时释放连接 |
| `vue.config.js` | 开发服务器新增 `/websocket` 代理（`ws: true`），与生产 Nginx 的 `/websocket/` 配置一致 |

链路：`业务写库 → ScreenEventPublisher → Redis(mes:screen:event) → 三实例订阅 → MesWebSocket → 大屏 loadAll()`。任一实例写入，所有实例上的大屏都会收到，解决了 CACHE-04 之前 L1 不广播、大屏 30s 才刷新一次的问题。

## 3. 用例与结果

| 用例 | 步骤 | 预期 | 结果 |
| --- | --- | --- | --- |
| UI02-01 | 两个 WS 客户端分别连接 8080、8082 的 `/websocket/mes` | 握手 101 | 通过：`8080=101`、`8082=101` |
| UI02-02 | 在 8080 修改设备台账，观察两个客户端 | 两个实例都收到事件且 <2s | 通过：均收到 `machinery/edit`，发布到接收 51ms / 57ms |
| UI02-03 | 观察三个实例日志 | 每个实例都有订阅接收记录 | 通过：8080/8082 记录接收并 `ws push done sessions=1`，8083 记录 `sessions=0`（无大屏连接） |
| UI02-04 | 观察日志时间戳 | 发布→接收毫秒级 | 通过：发布 `.103`，8080 接收 `.148`，8083 接收 `.153` |
| UI02-05 | 前端生产构建 | 构建成功 | 通过：`DONE Build complete`（仅体积告警） |
| UI02-06 | 断开 WS 后重启实例 | 3s 内自动重连 | 代码实现；现场演示可用（断线重连与轮询降级细化归 UI-03） |

关键日志：

```
# 8080（接收请求并发布）
10:02:31.103 [http-nio-8080-exec-19] INFO ScreenEventPublisher - [screen-push] publish type=machinery action=edit ts=1797127351103 ...
10:02:31.148 [screenEventContainer-2] INFO ScreenEventSubscriber - [screen-push] redis receive ts=1797127351148 sessions=1 ...
10:02:31.154 [screenEventContainer-2] INFO ScreenEventSubscriber - [screen-push] ws push done sessions=1

# 8083（未承载写请求，仍收到广播；无大屏连接）
10:02:31.153 [screenEventContainer-2] INFO ScreenEventSubscriber - [screen-push] redis receive ts=1797127351153 sessions=0 ...
```

验证脚本输出：

| 订阅实例 | 握手 | 消息 | 写入完成后收到（ms） | 发布 → 接收（ms） |
| --- | --- | --- | --- | --- |
| 8080 | 101 | machinery/edit | -8 | 51 |
| 8082 | 101 | machinery/edit | -2 | 57 |

> “写入完成后收到”为负值是因为事件在 HTTP 响应返回前已发布，属正常现象；实际考核指标为“发布 → 接收”，51/57ms 远小于 2s。

## 4. 已知限制

1. **推送只带事件、不带数据**：大屏收到事件后重新拉取聚合接口（300ms 合并），保证数据口径与 REST 一致；若后续追求极致 QPS，可改为推送增量数据（UI-05）。
2. **WebSocket 未鉴权**：`/websocket/mes` 沿用原有点位推送端点，未校验 JWT；大屏为公有看板，风险可接受，若接入内网需补握手鉴权。
3. **断线重连为固定 3s 重试**：指数退避与 HTTP 轮询降级属 UI-03 范围。
4. **Nginx 下 1 小时挂机**：LB-02 的 `/websocket/` Upgrade + 3600s 超时已配置，长稳录屏待答辩前补。
5. **录屏证据**：本次以时间戳日志（脚本 + 三个实例日志）作为 UI-02 验收证据，录屏可在答辩前按同一操作补录。

## 5. 测试结论

UI-02 通过：业务写入后事件经 Redis Pub/Sub 广播到全部三个实例，在线大屏在 51~57ms 内收到推送并刷新，满足“2 秒内自动跳动”；前端连接、心跳、重连与销毁逻辑完整，生产构建通过。WBS 状态更新为“已完成”。
