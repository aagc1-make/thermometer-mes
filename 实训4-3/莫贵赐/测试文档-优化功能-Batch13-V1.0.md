# 测试文档 - 优化功能 Batch13（V1.0）

> 覆盖任务：GRAPH-00（约束索引）、GRAPH-01（业务图谱模型）、GRAPH-03（可视化与故障回退）、GRAPH-04（全量迁移对账）、GRAPH-05（知识/业务图谱隔离）
> 测试时间：2026-12-13　测试人：莫贵赐　分支：sync/feat-20261206

## 1. 测试环境

| 项 | 值 |
| :--- | :--- |
| 宿主机 | Windows 10 / Docker Desktop，PowerShell 5 |
| Neo4j | `neo4j:5-community`，HTTP 7474 / Bolt 7687，`neo4j-data` 卷持久化 |
| 后端 | `ktg-mes-backend:3.8.2` × 3（18080/18082/18083），`MES_NEO4J_URL=http://neo4j:7474` |
| 前端 | `ktg-mes-ui:3.8.2`（Nginx，18000） |
| 数据库 | MySQL 8.0 一主两从，业务数据 2 订单 / 2 工单 / 19 批次 / 4 质检 / 2 发货 |
| 账号 | `admin / admin123`（测试前关闭验证码） |

## 2. 实现说明

- **GRAPH-00**：新增 `BusinessGraphClient`，复用 `mes.ai.graph.*` 配置走 Neo4j 5 的 `/db/{database}/query/v2` HTTP 接口（离线仓库无 neo4j-java-driver）；`POST /graph/schema` 创建 6 个唯一约束 + 3 个索引。
- **GRAPH-01 / 04**：`BusinessGraphService.importAll()` 从 MySQL 读取销售订单、生产工单、批次、物料、质检、发货，按以下模型写入 Neo4j：
  - `(:MesSalesOrder)-[:GENERATES_WORKORDER]->(:MesWorkorder)`
  - `(:MesWorkorder)-[:PRODUCES_ITEM]->(:MesItem)`
  - `(:MesWorkorder)-[:PRODUCES_BATCH]->(:MesBatch)`
  - `(:MesBatch)-[:OF_ITEM]->(:MesItem)`
  - `(:MesSalesOrder)-[:HAS_OQC]->(:MesOqc)-[:INSPECTS_ITEM]->(:MesItem)`
  - `(:MesSalesOrder)-[:HAS_SHIPMENT]->(:MesShipment)`

  导入完成后分别统计 MySQL 行数与 Neo4j `count(n)`，输出 `reconciled` 对账结论。
- **GRAPH-03**：`GET /graph/overview` 输出力导向图需要的 `nodes/edges`；新增静态页 `ktg-mes-ui/public/graph-dashboard.html`（Canvas 力导向布局、拖拽、点击高亮、批次溯源、全量导入按钮）。Neo4j 抛异常时 `overview` 与 `batchFlow` 自动改查 MySQL，返回同构 JSON 并带 `fallbackReason`。
- **GRAPH-05**：业务节点统一使用 `Mes*` 标签，全量导入只删除 `Mes*` 节点，不触碰知识库图；知识库检索仍使用原有 `Kb*` 标签与命名空间。

## 3. 用例与结果

| 编号 | 用例 | 预期 | 实测 | 结论 |
| :--- | :--- | :--- | :--- | :--- |
| B13-01 | 创建约束与索引 | 约束幂等、可重复执行 | `POST /graph/schema` 返回 `applied=9`（6 唯一约束 + 3 索引） | 通过 |
| B13-02 | 全量导入 | 节点/关系与 MySQL 对账一致 | 耗时 2620ms；MySQL 与 Neo4j 计数均为 订单 2、工单 2、批次 19、物料 17、质检 4、发货 2；`reconciled=true` | 通过 |
| B13-03 | 关系数量 | 7 类关系全部生成 | `GENERATES_WORKORDER=2`、`PRODUCES_ITEM=2`、`PRODUCES_BATCH=2`、`OF_ITEM=19`、`HAS_OQC=2`、`INSPECTS_ITEM=4`、`HAS_SHIPMENT=2`，合计 33 | 通过 |
| B13-04 | 批次链路查询 | Cypher 查出批次流转 | `GET /graph/batch/pc2026112200001`：批次 → 工单 `gd2026112200001` → 订单 `dd2026112200001` → 质检 `zj2026112200001`，物料 `TG-FG-001 红外测温枪整机` | 通过 |
| B13-05 | 图谱总览 | 返回可视化节点/关系 | `source=neo4j`，46 节点 / 33 关系 | 通过 |
| B13-06 | Neo4j 宕机回退 | 降级结构同构、前端不报错 | `docker stop ktg-neo4j` 后同批次查询返回 `source=mysql-fallback`，工单/订单/质检字段完全一致，`fallbackReason` 提示已回退；总览回退为 46 节点 / 31 关系 | 通过 |
| B13-07 | 持久化与隔离 | 重启不丢数据、不污染知识库 | 重启 Neo4j 后 `/graph/status` 仍为在线且节点计数不变；业务节点仅 `Mes*` 标签，删除范围只含 `Mes*` | 通过 |
| B13-08 | 可视化页面 | 页面可访问、能加载图谱 | `graph-dashboard.html` 已打进前端镜像（13495 字节），`http://localhost:18000/graph-dashboard.html` 返回 200；页面读取 Cookie `Admin-Token` 或手工粘贴 token 后调用 `/graph/overview`，渲染力导向图 | 通过 |

## 4. 关键输出

```json
// B13-02 全量导入对账
{
  "elapsedMs": "2620",
  "mysqlCounts": {"MesSalesOrder": 2, "MesWorkorder": 2, "MesBatch": 19,
                  "MesItem": 17, "MesOqc": 4, "MesShipment": 2},
  "neo4jCounts": {"MesSalesOrder": "2", "MesWorkorder": "2", "MesBatch": "19",
                  "MesItem": "17", "MesOqc": "4", "MesShipment": "2"},
  "relations": {"GENERATES_WORKORDER": "2", "PRODUCES_ITEM": "2", "PRODUCES_BATCH": "2",
                "OF_ITEM": "19", "HAS_OQC": "2", "INSPECTS_ITEM": "4", "HAS_SHIPMENT": "2"},
  "reconciled": true
}
```

```json
// B13-04 批次链路（Neo4j）
{
  "source": "neo4j",
  "batchCode": "pc2026112200001",
  "itemCode": "TG-FG-001",
  "workorderCode": "gd2026112200001",
  "workorderName": "123-红外测温枪整机",
  "salesOrderCode": "dd2026112200001",
  "itemGraphCode": "TG-FG-001",
  "itemName": "红外测温枪整机",
  "oqcCodes": ["zj2026112200001"]
}
```

```json
// B13-06 Neo4j 停机后的同构回退
{
  "source": "mysql-fallback",
  "batchCode": "pc2026112200001",
  "itemCode": "TG-FG-001",
  "workorderCode": "gd2026112200001",
  "workorderName": "123-红外测温枪整机",
  "salesOrderCode": "dd2026112200001",
  "itemGraphCode": "TG-FG-001",
  "itemName": "红外测温枪整机",
  "oqcCodes": ["zj2026112200001"],
  "fallbackReason": "Neo4j 不可用（ConnectException: Connect timed out），已回退 MySQL"
}
```

## 5. 已知限制

1. **GRAPH-02 增量 ETL 未实现**：当前依赖手工触发 `POST /graph/import` 全量导入；增量同步计划随 MQ-03 Outbox 一起落地（工单新增 5 秒内生成节点）。
2. 业务模型受现有数据约束：部分工单 `batch_code` 为空、部分批次未关联工单，因此 `PRODUCES_BATCH` 目前只有 2 条；模型本身支持后续数据补齐。
3. 图谱回退只保证“读”可用；Neo4j 恢复后需重新执行全量导入或等待增量任务（GRAPH-02）。
4. 可视化页为静态页，鉴权依赖浏览器 Cookie `Admin-Token` 或手工粘贴 token；正式前端菜单入口未挂载，答辩时通过 `/graph-dashboard.html` 直接访问。

## 6. 结论

GRAPH-00 / 01 / 03 / 04 / 05 用例全部通过：约束索引幂等创建，全量导入与 MySQL 对账完全一致，批次链路可查，Neo4j 宕机时读接口自动回退 MySQL 且结构同构，业务标签与知识库隔离，力导向图页面已随前端镜像发布。
