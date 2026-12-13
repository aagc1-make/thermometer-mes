# MES 性能基线报告（BASE-05）

- 采集时间：2026-12-13 09:06:24
- 压测地址：http://127.0.0.1:8080
- 并发用户：10，持续：45 秒
- 执行机：JUSTYOUNG / 16 vCPU / 145 MB 脚本进程内存

## 汇总指标

| 指标 | 数值 |
| --- | --- |
| 总请求数 | 15181 |
| 吞吐 TPS | 337.36 |
| 平均响应 | 11.67 ms |
| P50 | 9.62 ms |
| P95 | 28.56 ms |
| P99 | 47.36 ms |
| 错误率 | 0 % |

## 分接口指标

| 接口 | 请求数 | 平均 ms | P95 ms | 失败数 |
| --- | --- | --- | --- | --- |
| /mes/dv/machinery/list?pageNum=1&pageSize=10 | 2578 | 4.69 | 8.72 | 0 |
| /mes/optimization/db/routing | 2454 | 24.11 | 45.98 | 0 |
| /mes/optimization/screen/region | 2483 | 4.78 | 9.17 | 0 |
| /mes/pro/feedback/list?pageNum=1&pageSize=10 | 2508 | 12.59 | 23.53 | 0 |
| /mes/pro/workorder/list?pageNum=1&pageSize=10 | 2631 | 12.58 | 24.82 | 0 |
| /mes/wm/wmstock/list?pageNum=1&pageSize=10 | 2527 | 11.6 | 20.78 | 0 |
