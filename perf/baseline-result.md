# MES 性能基线报告（BASE-05）

- 采集时间：2026-12-13 07:00:14
- 压测地址：http://127.0.0.1:8080
- 并发用户：10，持续：45 秒
- 执行机：JUSTYOUNG / 16 vCPU / 137 MB 脚本进程内存

## 汇总指标

| 指标 | 数值 |
| --- | --- |
| 总请求数 | 13944 |
| 吞吐 TPS | 309.87 |
| 平均响应 | 13.52 ms |
| P50 | 11.9 ms |
| P95 | 25.53 ms |
| P99 | 41.52 ms |
| 错误率 | 0 % |

## 分接口指标

| 接口 | 请求数 | 平均 ms | P95 ms | 失败数 |
| --- | --- | --- | --- | --- |
| /mes/dv/machinery/list?pageNum=1&pageSize=10 | 2348 | 13.39 | 22.39 | 0 |
| /mes/optimization/db/routing | 2157 | 21.66 | 41.08 | 0 |
| /mes/optimization/screen/region | 2490 | 8.27 | 13.75 | 0 |
| /mes/pro/feedback/list?pageNum=1&pageSize=10 | 2278 | 13.62 | 22.26 | 0 |
| /mes/pro/workorder/list?pageNum=1&pageSize=10 | 2282 | 13.11 | 20.48 | 0 |
| /mes/wm/wmstock/list?pageNum=1&pageSize=10 | 2389 | 12.1 | 20.25 | 0 |
