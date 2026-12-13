# 优化功能测试文档 · Batch3（负载均衡：LB-01 / LB-02）

| 项目 | 内容 |
| --- | --- |
| 被测系统 | 红外测温枪 MES（ktg-mes 3.8.2） |
| 测试范围 | WBS v1.2「阶段1」LB-01 无状态后端多实例、LB-02 Nginx 核心代理 |
| 文档版本 | V1.0 |
| 测试日期 | 2026-12-13 |
| 测试结论 | LB-02 通过（轮询 + WebSocket 101 实测）；LB-01 部分通过（三实例与共享会话达标，MinIO 文件存储未接入） |

## 1. 测试环境

| 项 | 值 |
| --- | --- |
| 后端实例 | `8080`（主实例，RMI 1099）/ `8082` / `8083`，同 jar 三进程，各自独立工作目录 `target/run-*` |
| 端口说明 | 本机 `8081` 被 VMware NAT（`vmnat.exe`）占用，故第三实例改用 `8083` |
| Nginx | `nginx:alpine`（1.31.11）容器 `ktg-lb`，用户自定义网络 `ktg-lb-net`，发布 `80` |
| 配置文件 | [docker/lb/nginx.conf](file:///e:/ktg/program/thermometer-mes-linkage/docker/lb/nginx.conf) |
| 数据库/缓存 | 容器一主两从（13306/13307/13308）+ 容器 Redis（6379），见 Batch2 V1.1 |

启动命令：

```bash
docker compose up -d mysql-master mysql-slave1 mysql-slave2 redis memcached
java -Xmx512m -jar ktg-admin.jar --server.port=8080
java -Xmx512m -jar ktg-admin.jar --server.port=8082 --mes.rmi.enabled=false
java -Xmx512m -jar ktg-admin.jar --server.port=8083 --mes.rmi.enabled=false
docker network create ktg-lb-net
docker run -d --name ktg-lb --network ktg-lb-net -p 80:80 \
  -v <项目目录>/docker/lb/nginx.conf:/etc/nginx/nginx.conf:ro nginx:alpine
```

## 2. 用例与结果

### 2.1 LB-01 无状态后端多实例

| 用例 | 步骤 | 预期 | 结果 |
| --- | --- | --- | --- |
| L01-01 | 三实例 `/mes/optimization/health` | 均返回 200，互不影响 | 通过 |
| L01-02 | 经 Nginx `POST /login` 取 token | 返回 token，落任一实例 | 通过（upstream=8083） |
| L01-03 | 同一 token 连续 6 次 `GET /getInfo` | 全部 200，且分布在三个实例 | 通过 |
| L01-04 | 文件存储 | 文件走 MinIO | **未通过**：仍落本地 `upload`，`MinioUtil` 未接上传链路 |

`getInfo` 分布（Nginx `X-Upstream` 响应头）：

```
getInfo 1 -> 8082
getInfo 2 -> 8080
getInfo 3 -> 8083
getInfo 4 -> 8082
getInfo 5 -> 8080
getInfo 6 -> 8083
```

结论：会话不依赖单实例本地内存（JWT + Redis），三实例可任意摘挂。

### 2.2 LB-02 Nginx 核心代理

| 用例 | 步骤 | 预期 | 结果 |
| --- | --- | --- | --- |
| L02-01 | 连续 6 次 `GET /mes/optimization/health` | upstream 在三实例间轮询 | 通过（8083→8082→8080 循环） |
| L02-02 | `ws://127.0.0.1/websocket/mes` 握手 | HTTP 101 Switching Protocols | 通过 |
| L02-03 | 发送 `heartbeat-iot` | 返回 `OK`，连接保持 Open | 通过（保持 5s 后主动关闭） |
| L02-04 | 长连接超时配置 | `proxy_read_timeout 3600s`，支撑 1 小时挂机 | 通过（配置核对；1 小时实测待 UI-02 大屏推送完成后补录屏） |

Nginx 访问日志（`upstream=` 为实际处理实例）：

```
"GET /mes/optimization/health HTTP/1.1" 200 upstream=192.168.65.254:8083
"GET /mes/optimization/health HTTP/1.1" 200 upstream=192.168.65.254:8082
"GET /mes/optimization/health HTTP/1.1" 200 upstream=192.168.65.254:8080
"POST /login HTTP/1.1"                 200 upstream=192.168.65.254:8083
"GET /websocket/mes HTTP/1.1"          101 upstream=192.168.65.254:8082 rt=5.149
```

## 3. 问题记录

| 编号 | 现象 | 定位 | 处理 |
| --- | --- | --- | --- |
| I-13 | 8081 端口起不来，日志报 `Port 8081 already in use` | 本机 VMware NAT 服务 `vmnat.exe`（PID 5256）长期占用 8081 | 第三实例改用 8083，并在配置注释中写明 |
| I-14 | 每次请求约 12~15s 后 499 | Docker Desktop 把 `host.docker.internal` 解析成 IPv6+IPv4，nginx 先试 IPv6 超时 | upstream 加 `resolve` + `resolver 127.0.0.11 ipv6=off`，并让容器加入自定义网络（默认 bridge 没有 127.0.0.11 的 DNS） |
| I-15 | 多实例启动后日志互相覆盖 | `logback.xml` 的 `log.path=logs` 是相对路径 | 三个实例各用独立工作目录（`target/run-8080/8082/8083`） |
| I-16 | 第二、三实例 RMI 绑定冲突 | `LocateRegistry` 固定 1099，只能被一个实例占用 | 从实例加 `--mes.rmi.enabled=false`，RMI 演示只在主实例进行 |

## 4. 遗留事项

1. **MinIO 未接入**：`MinioUtil` / `MinioConfig` 已存在，但文件上传仍写本地 `upload/`，多实例下需挂共享存储或改走 MinIO（LB-01 因此记「部分完成」）。
2. **LB-03 / LB-04**：算法切换（least_conn / ip_hash）、`limit_req` 限流、`max_fails` 自动摘除属后续条目，`nginx.conf` 已预留注释说明改动位置。
3. **UI-02 联动**：大屏 2 秒内跳动依赖 Redis Pub/Sub + WebSocket 推送链路，完成后补「挂机 1 小时不断开」录屏。
