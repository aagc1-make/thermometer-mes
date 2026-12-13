# MES 性能基线报告（BASE-05）

- 采集时间：2026-12-13 09:21:10
- 压测地址：http://127.0.0.1:8080
- 并发用户：10，持续：45 秒
- 执行机：JUSTYOUNG / 16 vCPU / 141 MB 脚本进程内存

## 汇总指标

| 指标 | 数值 |
| --- | --- |
| 总请求数 | 15305 |
| 吞吐 TPS | 340.11 |
| 平均响应 | 11.87 ms |
| P50 | 10.19 ms |
| P95 | 28.94 ms |
| P99 | 46.89 ms |
| 错误率 | 0 % |

## 分接口指标

| 接口 | 请求数 | 平均 ms | P95 ms | 失败数 |
| --- | --- | --- | --- | --- |
| /mes/dv/machinery/list?pageNum=1&pageSize=10 | 2493 | 4.25 | 6.61 | 0 |
| /mes/optimization/db/routing | 2516 | 25.94 | 44.65 | 0 |
| /mes/optimization/screen/region | 2599 | 4.33 | 6.39 | 0 |
| /mes/pro/feedback/list?pageNum=1&pageSize=10 | 2471 | 12.67 | 20.07 | 0 |
| /mes/pro/workorder/list?pageNum=1&pageSize=10 | 2692 | 12.15 | 19.38 | 0 |
| /mes/wm/wmstock/list?pageNum=1&pageSize=10 | 2534 | 12.03 | 19.59 | 0 |
