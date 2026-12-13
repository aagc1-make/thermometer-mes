# MES 性能基线报告（BASE-05）

- 采集时间：2026-12-13 08:47:21
- 压测地址：http://127.0.0.1:8080
- 并发用户：10，持续：45 秒
- 执行机：JUSTYOUNG / 16 vCPU / 125 MB 脚本进程内存

## 汇总指标

| 指标 | 数值 |
| --- | --- |
| 总请求数 | 10972 |
| 吞吐 TPS | 243.82 |
| 平均响应 | 21.9 ms |
| P50 | 14.65 ms |
| P95 | 56.32 ms |
| P99 | 104.41 ms |
| 错误率 | 0 % |

## 分接口指标

| 接口 | 请求数 | 平均 ms | P95 ms | 失败数 |
| --- | --- | --- | --- | --- |
| /mes/dv/machinery/list?pageNum=1&pageSize=10 | 1881 | 22.01 | 50.24 | 0 |
| /mes/optimization/db/routing | 1984 | 42.8 | 89.56 | 0 |
| /mes/optimization/screen/region | 1794 | 11.66 | 30.26 | 0 |
| /mes/pro/feedback/list?pageNum=1&pageSize=10 | 1878 | 17.98 | 40.06 | 0 |
| /mes/pro/workorder/list?pageNum=1&pageSize=10 | 1685 | 16.38 | 33.51 | 0 |
| /mes/wm/wmstock/list?pageNum=1&pageSize=10 | 1750 | 18.11 | 40.61 | 0 |
