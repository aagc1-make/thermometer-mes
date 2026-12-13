# 测试文档 - 优化功能 Batch11（V1.0）

> 覆盖任务：COMP-02（POI SXSSF 10 万行流式导出）、COMP-05（POI 导入 + 模板校验 + 错误报告）、COMP-07（大文件异步导出任务）
> 测试时间：2026-12-13　测试人：莫贵赐　分支：sync/feat-20261206

## 1. 测试环境

| 项 | 值 |
| :--- | :--- |
| 宿主机 | Windows 10 / Docker Desktop，PowerShell 5 |
| 后端 | `ktg-mes-backend:3.8.2` × 3（18080/18082/18083） |
| 前端/网关 | `ktg-mes-ui:3.8.2`（Nginx，18000） |
| JDK / POI | 容器内 JDK 8，Apache POI 4.1.2（`poi-ooxml`） |
| 账号 | `admin / admin123`（测试前关闭验证码） |

## 2. 实现说明

- **COMP-02**：新增 `SxssfExportService`，使用 `SXSSFWorkbook(100)` 内存窗口 + `compressTempFiles`，把窗口外的行落临时文件，避免 10 万行全量驻留堆内存。提供两个端点：
  - `GET /mes/optimization/export/sxssf?rows=100000`：直接下载 xlsx，响应头回显 `X-Export-Rows`、`X-Export-Elapsed-Ms`；
  - `GET /mes/optimization/export/sxssf/benchmark?rows=100000`：返回耗时、文件大小、堆内存前后变化与 `within30s` 判定，用于验收留痕。
- **COMP-05**：新增 `PoiImportService`：
  - `GET /mes/optimization/import/template` 下载标准模板（仅表头）；
  - `POST /mes/optimization/import/orders`（multipart）逐行校验：模板列严格匹配、订单编号格式（与库内触发器一致：`2 位小写字母 + 8 位日期 + 5 位流水`，如 `dd2026121300001`）、编号库内唯一、文件内不重复、产品编码必须在 `md_item` 存在、数量/单价为数字且非负、日期为 `yyyy-MM-dd`；
  - 合法行调用 `IWmSalesOrderService.insertWmSalesOrder` 入库（自动生成订单行、金额按数量×单价重算、状态 `PREPARE`）；
  - 错误行汇总为 xlsx 错误报告（Excel 行号 / 订单编号 / 错误原因），存入 Redis 1 小时，接口返回 `errorReportId` 供下载。
- **COMP-07**：新增 `AsyncExportService`，复用 `mesTaskExecutor` 线程池后台生成 10 万行 Excel；`AsyncTaskRegistry` 改为 **Redis 存储任务状态**（1 小时 TTL），任意后端实例都能查询同一任务，避免 Nginx 轮询到其他实例时报“任务不存在”；结果文件 Base64 暂存 Redis，`GET /export/async/{taskId}/download` 下载。

## 3. 用例与结果

| 编号 | 用例 | 预期 | 实测 | 结论 |
| :--- | :--- | :--- | :--- | :--- |
| B11-01 | 10 万行 SXSSF 导出压测 | ≤30 秒、不 OOM、堆内存变化留痕 | `rows=100000`、`elapsedMs=4992`、`fileSizeBytes=5273997`、堆内存 `225MB→341MB`（Δ116MB）、最大堆 `1482MB`、`within30s=true` | 通过 |
| B11-02 | 同步下载 xlsx | 文件可下载且响应头带回行数/耗时 | 下载 5273997 字节；响应头 `X-Export-Rows: 100000`、`X-Export-Elapsed-Ms` 有值 | 通过 |
| B11-03 | 下载导入模板 | 标准表头 xlsx | `order-import-template.xlsx` 3566 字节 | 通过 |
| B11-04 | 导入混合数据（5 行） | 合法行入库、错误行有反馈 | `totalRows=5`、`successRows=2`、`failedRows=3`；失败原因：文件内编号重复、产品编码不存在、编号格式/数量/日期错误 | 通过 |
| B11-05 | 校验入库结果 | 合法行写入 `wm_sales_order` | `dd2026121399001/002` 状态 `PREPARE`，金额 `995.00/60.00`（数量×单价） | 通过 |
| B11-06 | 下载错误报告 | 错误行回写 Excel | `import-error-report.xlsx` 3738 字节，含行号/编号/原因 | 通过 |
| B11-07 | 异步导出提交 | 立即返回 taskId | 返回 `EXPORT-1797133590024` | 通过 |
| B11-08 | 异步进度轮询 | 进度递增、完成后 fileReady | `RUNNING 70%` → `RUNNING 100%` → `DONE 100% fileReady=True` | 通过 |
| B11-09 | 异步结果下载 | 可下载 10 万行文件 | 5273997 字节 xlsx | 通过 |

## 4. 关键输出

```json
// B11-01 10 万行 SXSSF 压测
{
  "rows": 100000,
  "elapsedMs": "4992",
  "fileSizeBytes": 5273997,
  "fileSizeKb": 5150,
  "heapUsedBeforeMb": "225",
  "heapUsedAfterMb": "341",
  "heapDeltaMb": "116",
  "maxHeapMb": "1482",
  "within30s": true
}
```

```json
// B11-04 导入结果
{
  "totalRows": 5,
  "successRows": 2,
  "failedRows": 3,
  "errors": [
    {"row": 4, "orderCode": "dd2026121399001", "message": "文件内订单编号重复"},
    {"row": 5, "orderCode": "IMP-BAD-ITEM", "message": "订单编号格式应为 2位小写字母+8位日期+5位流水（如 dd2026121300001）；产品编码不存在：NO-SUCH-ITEM"},
    {"row": 6, "orderCode": "dd20261213990", "message": "订单编号格式应为 2位小写字母+8位日期+5位流水（如 dd2026121300001）；订单数量必须为数字：abc；下单日期格式应为 yyyy-MM-dd：2026/12/05"}
  ],
  "errorReportId": "IMP-1797133886426",
  "message": "部分数据校验失败，请下载错误报告"
}
```

```text
# B11-07 / B11-08 异步导出轮询
TASK EXPORT-1797133590024
STATUS RUNNING 70% fileReady=False
STATUS RUNNING 100% fileReady=False
STATUS DONE 100% fileReady=True
DOWNLOAD 5273997 bytes
```

```sql
-- B11-05 入库核对
SELECT order_code, order_name, client_name, total_quantity, total_amount, status
FROM wm_sales_order WHERE order_code LIKE 'dd202612139900%';
-- dd2026121399001 | 导入测试客户A订单 | 导入测试客户A | 10.00 | 995.00 | PREPARE
-- dd2026121399002 | 导入测试客户B订单 | 导入测试客户B |  5.00 |  60.00 | PREPARE
```

## 5. 已知限制

1. COMP-07 结果文件当前暂存 Redis（1 小时），未落 MinIO：compose 尚无 MinIO 服务，且 `MinioUtil` 仅支持 MultipartFile 上传；接入 MinIO 后可将下载地址切换为对象存储 URL（归入 LB-01 收尾）。
2. 导入每行调用一次 `checkOrderCodeUnique`，适合演示与中小批量；十万行级导入建议改为一次性预载现有编号集合。
3. 导入测试产生的 2 条订单已在测试后清理，避免污染演示数据；错误报告与模板文件仍可从接口重新生成。

## 6. 结论

COMP-02 / COMP-05 / COMP-07 用例全部通过：10 万行导出 4.99 秒完成且堆内存可控，导入具备“合法入库 + 错误报告”闭环，异步导出具备进度轮询与结果下载能力，任务状态跨实例可见。
