# 测试文档 - 优化功能 Batch20（V1.0）

> 覆盖任务：LB-01（无状态后端多实例收尾：文件统一走 MinIO 对象存储）
> 测试时间：2026-12-13 15:45~16:10　测试人：莫贵赐　分支：sync/feat-20261206

## 1. 测试环境

| 项 | 值 |
| :--- | :--- |
| 后端 | `ktg-mes-backend:3.8.2`（三实例重建，均 healthy） |
| 对象存储 | `ktg-minio`（MinIO，容器内 9000/9001，宿主机 9100/9101，卷 `minio-data`），启动 20s 后 healthy |
| 镜像来源 | 本机 Docker Hub 拉取被拒（`denied`），改用镜像站 `docker.1panel.live/minio/minio:latest` 拉取后重打 tag 为 `minio/minio:latest`；compose 支持 `MINIO_IMAGE` 覆盖 |
| 入口 | Nginx 18000（`/prod-api`），直连 18080 / 18082 / 18083 |
| 账号 | `admin / admin123` |

## 2. 实现说明

- `docker-compose.yml` 新增 `minio` 服务与 `minio-data` 卷，`backend` 通过 `depends_on: minio(healthy)` 等对象存储就绪后再启动。
- 三实例统一注入 `MINIO_ENABLED/MINIO_URL/MINIO_PUBLIC_URL/MINIO_ACCESS_KEY/MINIO_SECRET_KEY/MINIO_BUCKET`：
  - `MINIO_URL=http://minio:9000` 供容器内部 SDK 访问；
  - `MINIO_PUBLIC_URL=http://localhost:9100` 是返回给前端的访问前缀（容器内地址宿主机不可达）。
- `MinioConfig` 新增 `enabled` 与 `publicUrl` 两个绑定项，`getPublicUrl()` 在 publicUrl 为空时回退 `url`；未启用时启动日志打印 `MinIO disabled, uploads fall back to local disk`。
- `MinioUtil` 改用 `MinioConfig.getPublicUrl()` 拼接返回地址（原实现用内部 endpoint，返回给浏览器的 URL 不可用）。
- `CommonController` 的 `/common/upload`、`/common/uploads` 在 `minio.enabled=true` 时改走 `FileUploadUtils.uploadMinio`，返回 `storage=minio`、桶内对象键 `fileName`、公网地址 `url`；关闭开关时行为与原来完全一致（本地 `upload` 目录）。
- 头像上传（`SysProfileController`）保留本地路径，避免改动用户头像字段语义。

## 3. 用例与结果

| 编号 | 用例 | 预期 | 实测 | 结论 |
| :--- | :--- | :--- | :--- | :--- |
| B20-01 | MinIO 容器就绪 | 容器 Up 且健康 | `ktg-minio` `Up (healthy)`，宿主机 9100 健康检查 200，`docker exec ktg-minio curl …/minio/health/live` 退出码 0 | 通过 |
| B20-02 | 桶初始化 | 自动建桶并开公开只读 | 后端日志 `MinIO bucket [lx-mes] ready, public read enabled` | 通过 |
| B20-03 | 经 Nginx 上传 | 返回 MinIO 地址且 storage=minio | `{"storage":"minio","fileName":"2026/12/13/minio-probe_20261213155555A001.txt","url":"http://localhost:9100/lx-mes/2026/12/13/minio-probe_20261213155555A001.txt"}` | 通过 |
| B20-04 | 三实例共用同一桶 | 18082/18083 上传同样落桶 | backend2 返回 `…_20261213155609A002.txt`、backend3 返回 `…_20261213155609A001.txt`，均 `storage=minio`；桶内该目录对象数 3 | 通过 |
| B20-05 | 公网地址可读 | 返回的 URL 直接 200 | `GET http://localhost:9100/lx-mes/2026/12/13/minio-probe_20261213155555A001.txt` → `http_code=200`，内容 `MES LB-01 minio probe 2026-12-13` | 通过 |
| B20-06 | 对象确实落盘 | 容器数据目录可见对象 | `docker exec ktg-minio ls /data/lx-mes/2026/12/13` → `minio-probe_20261213155555A001.txt` | 通过 |
| B20-07 | MinIO 故障降级 | 上传给出明确错误，业务不受影响 | `docker stop ktg-minio` 后上传返回 `{"msg":"minio: Name or service not known","code":500}`（无堆栈），其他业务接口正常；`docker start` 后 12s 健康检查恢复 200 | 通过 |
| B20-08 | 登录态跨实例 | 同一 token 三实例均可用 | 同一 token 在 18000/18080/18082/18083 上传与业务接口均 200 | 通过 |

## 4. 关键输出

```text
// B20-02 桶初始化（ktg-mes-backend）
15:55:21.467 [main] [] INFO c.k.c.c.MinioConfig - [lambda$minioBucketInitializer$0,151]
 - MinIO bucket [lx-mes] ready, public read enabled
```

```text
// B20-03 经 Nginx 上传（18000 /prod-api/common/upload）
{"msg":"操作成功","code":200,
 "fileName":"2026/12/13/minio-probe_20261213155555A001.txt",
 "newFileName":"minio-probe_20261213155555A001.txt",
 "storage":"minio",
 "url":"http://localhost:9100/lx-mes/2026/12/13/minio-probe_20261213155555A001.txt",
 "originalFilename":"minio-probe.txt"}
```

```text
// B20-04 三实例分别上传（18082 / 18083 直连 /common/upload）
backend2: {"fileName":"2026/12/13/minio-probe_20261213155609A002.txt","storage":"minio","url":"http://localhost:9100/lx-mes/2026/12/13/minio-probe_20261213155609A002.txt"}
backend3: {"fileName":"2026/12/13/minio-probe_20261213155609A001.txt","storage":"minio","url":"http://localhost:9100/lx-mes/2026/12/13/minio-probe_20261213155609A001.txt"}
```

```text
// B20-05 / B20-06 公网读取与落盘
fetch_http=200
MES LB-01 minio probe 2026-12-13
$ docker exec ktg-minio ls /data/lx-mes/2026/12/13
minio-probe_20261213155555A001.txt
```

```text
// B20-07 MinIO 停机时上传
{"msg":"minio: Name or service not known","code":500}
minio_health=200        # docker start 后恢复
```

## 5. 结论

1. 三个无状态实例的文件上传已统一落到同一个 MinIO 桶，返回永久可读的公网地址，不再各写各的本地磁盘，LB-01 由“部分完成”转为“已完成”。
2. 对象存储不可用时上传给出明确错误提示，不影响其他业务接口；重新启动即恢复，无需重启后端。
3. 遗留说明：镜像经 1panel 镜像站获取（本机直连 Docker Hub 被拒）；头像上传仍落本地目录，属既有功能语义，不在 LB-01 范围内。
