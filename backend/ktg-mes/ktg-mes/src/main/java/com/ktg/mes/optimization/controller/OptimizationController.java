package com.ktg.mes.optimization.controller;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import com.ktg.common.cache.MesCacheManager;
import com.ktg.common.core.domain.AjaxResult;
import com.ktg.common.degrade.DegradeSwitch;
import com.ktg.mes.optimization.alert.AlertNotifyService;
import com.ktg.mes.optimization.cache.CacheDashboardService;
import com.ktg.mes.optimization.component.ComponentReuseService;
import com.ktg.mes.optimization.degrade.DegradeCoordinator;
import com.ktg.mes.optimization.async.AsyncTaskRegistry;
import com.ktg.mes.optimization.async.OrderAsyncTaskService;
import com.ktg.mes.optimization.db.DbFailoverProbeService;
import com.ktg.mes.optimization.db.DbRoutingProbeService;
import com.ktg.mes.optimization.db.ReplicaDelayMonitor;
import com.ktg.mes.optimization.diag.EnvSelfCheckService;
import com.ktg.mes.optimization.doc.AsyncExportService;
import com.ktg.mes.optimization.doc.JFreeChartService;
import com.ktg.mes.optimization.doc.PoiDocumentService;
import com.ktg.mes.optimization.doc.PoiImportService;
import com.ktg.mes.optimization.doc.SxssfExportService;
import com.ktg.mes.optimization.graph.BusinessGraphService;
import com.ktg.mes.optimization.graph.GraphIncrementalSyncService;
import com.ktg.mes.optimization.lock.DistributedJobDemo;
import com.ktg.mes.optimization.monitor.LogAggregationService;
import com.ktg.mes.optimization.monitor.LogAnalysisService;
import com.ktg.mes.optimization.monitor.MetricsService;
import com.ktg.mes.optimization.monitor.SlowSqlService;
import com.ktg.mes.optimization.screen.ScreenRegionService;
import com.ktg.mes.optimization.screen.ScreenSummaryService;
import com.ktg.mes.wm.domain.WmSalesOrder;
import com.ktg.mes.wm.service.IWmSalesOrderService;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;

/**
 * 优化功能演示接口：大屏区域数据、POI Word/PPT、JFreeChart、异步任务。
 */
@Api(tags = "优化功能演示（大屏/缓存/读写分离/导出/监控）")
@RestController
@RequestMapping("/mes/optimization")
@PreAuthorize("@ss.hasPermi('mes:wm:salesorder:list')")
public class OptimizationController
{
    @Autowired
    private IWmSalesOrderService wmSalesOrderService;

    @Autowired
    private ScreenRegionService screenRegionService;

    @Autowired
    private PoiDocumentService poiDocumentService;

    @Autowired
    private JFreeChartService jFreeChartService;

    @Autowired
    private OrderAsyncTaskService orderAsyncTaskService;

    @Autowired
    private AsyncTaskRegistry asyncTaskRegistry;

    @Autowired
    private DbRoutingProbeService dbRoutingProbeService;

    @Autowired
    private MesCacheManager mesCacheManager;

    @Autowired
    private EnvSelfCheckService envSelfCheckService;

    @Autowired
    private DegradeCoordinator degradeCoordinator;

    @Autowired
    private ReplicaDelayMonitor replicaDelayMonitor;

    @Autowired
    private DbFailoverProbeService dbFailoverProbeService;

    @Autowired
    private CacheDashboardService cacheDashboardService;

    @Autowired
    private ScreenSummaryService screenSummaryService;

    @Autowired
    private DistributedJobDemo distributedJobDemo;

    @Autowired
    private SxssfExportService sxssfExportService;

    @Autowired
    private PoiImportService poiImportService;

    @Autowired
    private AsyncExportService asyncExportService;

    @Autowired
    private MetricsService metricsService;

    @Autowired
    private SlowSqlService slowSqlService;

    @Autowired
    private LogAnalysisService logAnalysisService;

    @Autowired
    private LogAggregationService logAggregationService;

    @Autowired
    private BusinessGraphService businessGraphService;

    @Autowired
    private GraphIncrementalSyncService graphIncrementalSyncService;

    @Autowired
    private AlertNotifyService alertNotifyService;

    @Autowired
    private ComponentReuseService componentReuseService;

    @GetMapping("/health")
    @PreAuthorize("permitAll()")
    public AjaxResult health()
    {
        return AjaxResult.success("OK");
    }

    /**
     * 环境自检（BASE-06）：一次请求输出 DB 主从、Redis、Memcached、RabbitMQ、Neo4j 连通状态
     */
    @ApiOperation("环境自检：DB 主从/Redis/Memcached/RabbitMQ/Neo4j 连通状态")
    @GetMapping("/env/check")
    public AjaxResult envCheck()
    {
        return AjaxResult.success(envSelfCheckService.check());
    }

    /**
     * 缓存命中率与运行状态（CACHE-00 / CACHE-01）：L1/L2 命中次数、回源次数、底层可用性
     */
    @ApiOperation("缓存运行统计：L1/L2 命中次数与回源次数")
    @GetMapping("/cache/stats")
    public AjaxResult cacheStats()
    {
        return AjaxResult.success(mesCacheManager.stats());
    }

    /**
     * 读写分离探针（DB-01 / DB-02）：连续 4 次读请求应在两个从节点之间轮询，
     * 主库读、事务内读、FOR UPDATE 锁查询必须固定落 master
     */
    @ApiOperation("读写分离路由探针：主库/从库轮询/事务/FOR UPDATE 落库验证")
    @GetMapping("/db/routing")
    public AjaxResult dbRouting()
    {
        List<Map<String, Object>> slaveReads = new ArrayList<>();
        for (int i = 0; i < 4; i++)
        {
            slaveReads.add(dbRoutingProbeService.readFromSlave());
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("master", dbRoutingProbeService.readFromMaster());
        data.put("slaveReads", slaveReads);
        data.put("transactionRead", dbRoutingProbeService.readInTransaction());
        data.put("forUpdate", dbRoutingProbeService.selectForUpdate());
        return AjaxResult.success(data);
    }

    /**
     * 降级总闸（BASE-03）：GET 查看状态，POST 一键开关缓存/读写分离/图库/MQ
     */
    @ApiOperation("降级总闸状态查询")
    @GetMapping("/degrade")
    public AjaxResult degrade()
    {
        return AjaxResult.success(DegradeSwitch.snapshot());
    }

    @ApiOperation("降级总闸开关：一键关闭缓存/读写分离/图库/MQ")
    @PostMapping("/degrade")
    public AjaxResult setDegrade(@RequestParam(required = false) Boolean cache,
            @RequestParam(required = false) Boolean slaveRead,
            @RequestParam(required = false) Boolean graph,
            @RequestParam(required = false) Boolean mq)
    {
        return AjaxResult.success(degradeCoordinator.update(cache, slaveRead, graph, mq));
    }

    /**
     * 缓存命中率看板（CACHE-06）：整体命中率、键数、Redis 内存、热点 Key，命中率低于 70% 前端标红
     */
    @ApiOperation("缓存命中率看板：命中率/键数/内存/热点 Key")
    @GetMapping("/cache/dashboard")
    public AjaxResult cacheDashboard()
    {
        return AjaxResult.success(cacheDashboardService.dashboard());
    }

    /**
     * 手工触发缓存预热（CACHE-06）
     */
    @ApiOperation("手工触发缓存预热")
    @PostMapping("/cache/preheat")
    public AjaxResult cachePreheat()
    {
        return AjaxResult.success(cacheDashboardService.preheat());
    }

    /**
     * 从库延迟监控与降级状态（DB-03）
     */
    @ApiOperation("从库延迟监控状态")
    @GetMapping("/db/replica")
    public AjaxResult replicaStatus()
    {
        return AjaxResult.success(replicaDelayMonitor.snapshot());
    }

    /**
     * 立即执行一次从库延迟检测（DB-03 现场演示用）
     */
    @ApiOperation("立即执行一次从库延迟检测")
    @PostMapping("/db/replica/check")
    public AjaxResult replicaCheck()
    {
        return AjaxResult.success(replicaDelayMonitor.check());
    }

    /**
     * 主库写探针（DB-04）：主库可用时写入成功并回显半同步状态；
     * 主库宕机时返回明确中文提示，不抛堆栈
     */
    @ApiOperation("主库写探针：写入 mes_db_write_probe 验证主库可写/半同步状态")
    @PostMapping("/db/write-probe")
    public AjaxResult dbWriteProbe(@RequestParam(value = "source", required = false) String source)
    {
        return AjaxResult.success(dbFailoverProbeService.writeProbe(source));
    }

    /**
     * 主从故障演练状态（DB-04）：主库连通性 + 半同步状态 + 从库健康 + 最近写探针
     */
    @ApiOperation("主从故障演练状态：主库连通/半同步状态/从库健康/最近写探针")
    @GetMapping("/db/failover/status")
    public AjaxResult dbFailoverStatus()
    {
        return AjaxResult.success(dbFailoverProbeService.status());
    }

    /**
     * 定时任务分布式锁状态（LB-05）：本实例执行次数与 Redis 记录的最后执行实例
     */
    @ApiOperation("定时任务分布式锁状态：本实例执行次数与最后执行实例")
    @GetMapping("/job/lock")
    public AjaxResult jobLock()
    {
        return AjaxResult.success(distributedJobDemo.status());
    }

    /**
     * 大屏聚合接口（UI-05）：缓存 + 从库读取，刷新不增加主库 QPS
     */
    @ApiOperation("大屏聚合数据：订单/设备/区域（缓存+从库）")
    @GetMapping("/screen/summary")
    public AjaxResult screenSummary()
    {
        return AjaxResult.success(screenSummaryService.summary());
    }

    // 生产汇总沿用原报工列表的权限，销售地图继续独立按销售权限校验。
    @PreAuthorize("@ss.hasPermi('mes:pro:feedback:list')")
    @ApiOperation("大屏生产指标、14 天合格产量、工单及设备状态")
    @GetMapping("/screen/production")
    public AjaxResult screenProduction(@RequestParam(value = "sections", required = false) String sections)
    {
        try
        {
            return AjaxResult.success(screenSummaryService.production(sections));
        }
        catch (IllegalArgumentException ex)
        {
            return AjaxResult.error(400, "sections 仅支持 workorder、feedback、stock、machinery，多个分区使用逗号分隔");
        }
    }

    @ApiOperation("大屏区域分布")
    @GetMapping("/screen/region")
    public AjaxResult region()
    {
        return AjaxResult.success(screenRegionService.aggregate());
    }

    @ApiOperation("导出订单 Word（POI）")
    @GetMapping("/doc/word")
    public ResponseEntity<byte[]> word()
    {
        byte[] data = poiDocumentService.buildOrderWord(orders());
        return download(data, "orders.docx",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document");
    }

    @ApiOperation("导出订单 PPT（POI）")
    @GetMapping("/doc/ppt")
    public ResponseEntity<byte[]> ppt()
    {
        byte[] data = poiDocumentService.buildOrderPpt(orders());
        return download(data, "orders.pptx",
                "application/vnd.openxmlformats-officedocument.presentationml.presentation");
    }

    /**
     * SXSSF 流式导出（COMP-02）：10 万行 xlsx 下载，响应头回显行数与耗时便于留痕
     */
    @ApiOperation("SXSSF 流式导出：10 万行 xlsx 下载（响应头带回行数/耗时）")
    @GetMapping("/export/sxssf")
    public ResponseEntity<byte[]> exportSxssf(@RequestParam(value = "rows", defaultValue = "100000") int rows)
    {
        long start = System.currentTimeMillis();
        byte[] data = sxssfExportService.exportOrders(rows, null);
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"));
        headers.setContentDispositionFormData("attachment", "orders-sxssf.xlsx");
        headers.add("X-Export-Rows", String.valueOf(Math.min(rows, SxssfExportService.MAX_ROWS)));
        headers.add("X-Export-Elapsed-Ms", String.valueOf(System.currentTimeMillis() - start));
        return new ResponseEntity<>(data, headers, HttpStatus.OK);
    }

    /**
     * SXSSF 导出压测（COMP-02）：返回耗时、文件大小、堆内存变化
     */
    @ApiOperation("SXSSF 导出压测：耗时/文件大小/堆内存变化")
    @GetMapping("/export/sxssf/benchmark")
    public AjaxResult exportSxssfBenchmark(@RequestParam(value = "rows", defaultValue = "100000") int rows)
    {
        return AjaxResult.success(sxssfExportService.benchmark(rows));
    }

    /**
     * 提交大文件异步导出任务（COMP-07）
     */
    @ApiOperation("提交大文件异步导出任务，返回 taskId 供前端轮询")
    @PostMapping("/export/async")
    public AjaxResult submitAsyncExport(@RequestParam(value = "rows", defaultValue = "100000") int rows)
    {
        String taskId = asyncExportService.submit(rows);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("taskId", taskId);
        data.put("rows", Math.min(rows, SxssfExportService.MAX_ROWS));
        return AjaxResult.success(data);
    }

    /**
     * 轮询异步导出进度（COMP-07）
     */
    @ApiOperation("查询异步导出进度与文件就绪状态")
    @GetMapping("/export/async/{taskId}")
    public AjaxResult asyncExportStatus(@PathVariable("taskId") String taskId)
    {
        Map<String, Object> task = asyncExportService.status(taskId);
        return task == null ? AjaxResult.error("任务不存在") : AjaxResult.success(task);
    }

    /**
     * 下载异步导出结果（COMP-07）
     */
    @ApiOperation("下载异步导出结果文件")
    @GetMapping("/export/async/{taskId}/download")
    public ResponseEntity<byte[]> downloadAsyncExport(@PathVariable("taskId") String taskId)
    {
        byte[] data = asyncExportService.download(taskId);
        if (data == null)
        {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        return download(data, taskId + ".xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    }

    /**
     * 下载订单导入模板（COMP-05）
     */
    @ApiOperation("下载订单导入模板（仅表头）")
    @GetMapping("/import/template")
    public ResponseEntity<byte[]> importTemplate()
    {
        return download(poiImportService.buildTemplate(), "order-import-template.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    }

    /**
     * 导入订单（COMP-05）：合法行入库，错误行生成可下载的错误报告
     */
    @ApiOperation("导入订单：合法行入库，错误行回写错误报告")
    @PostMapping("/import/orders")
    public AjaxResult importOrders(@RequestParam("file") MultipartFile file)
    {
        if (file == null || file.isEmpty())
        {
            return AjaxResult.error("请上传 Excel 文件");
        }
        return AjaxResult.success(poiImportService.importOrders(file));
    }

    /**
     * 下载导入错误报告（COMP-05）
     */
    @ApiOperation("下载导入错误报告")
    @GetMapping("/import/error-report/{reportId}")
    public ResponseEntity<byte[]> downloadErrorReport(@PathVariable("reportId") String reportId)
    {
        byte[] data = poiImportService.loadErrorReport(reportId);
        if (data == null)
        {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        return download(data, "import-error-report.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    }

    @ApiOperation("订单金额图表（JFreeChart）")
    @GetMapping("/chart/orders.png")
    public ResponseEntity<byte[]> chart()
    {
        byte[] data = jFreeChartService.buildOrderAmountChart(orders());
        return download(data, "orders.png", "image/png");
    }

    @PostMapping("/async/order/{orderId}")
    public AjaxResult submitAsync(@PathVariable("orderId") Long orderId)
    {
        return AjaxResult.success(orderAsyncTaskService.submitOrderPostProcess(orderId));
    }

    @GetMapping("/async/status/{taskId}")
    public AjaxResult asyncStatus(@PathVariable("taskId") String taskId)
    {
        Map<String, Object> task = asyncTaskRegistry.get(taskId);
        return task == null ? AjaxResult.error("任务不存在") : AjaxResult.success(task);
    }

    /**
     * Prometheus 抓取端点（OPS-01）：JVM / HTTP QPS / Druid 连接池
     */
    @ApiOperation("Prometheus 指标：JVM / HTTP QPS / Druid 连接池")
    @GetMapping(value = "/metrics", produces = "text/plain;charset=UTF-8")
    public ResponseEntity<String> prometheusMetrics()
    {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType("text/plain; version=0.0.4; charset=UTF-8"));
        return new ResponseEntity<>(metricsService.prometheus(), headers, HttpStatus.OK);
    }

    /**
     * JSON 版指标（OPS-01）：便于前端或现场直接查看
     */
    @ApiOperation("JSON 指标：JVM / HTTP QPS / Druid 连接池")
    @GetMapping("/monitor/metrics")
    public AjaxResult monitorMetrics()
    {
        return AjaxResult.success(metricsService.snapshot());
    }

    /**
     * 慢 SQL TopN（OPS-02）：阈值 1000ms
     */
    @ApiOperation("慢 SQL TopN：读取 Druid StatFilter 统计，阈值 1000ms")
    @GetMapping("/monitor/slow-sql")
    public AjaxResult slowSql(@RequestParam(value = "top", defaultValue = "10") int top)
    {
        return AjaxResult.success(slowSqlService.top(top));
    }

    /**
     * 慢 SQL 采样探针（OPS-02 演示用）：执行 1~3 秒查询，供现场验证采集链路
     */
    @ApiOperation("慢 SQL 采样探针：执行 1~3 秒查询后查看 TopN")
    @PostMapping("/monitor/slow-sql/probe")
    public AjaxResult slowSqlProbe(@RequestParam(value = "seconds", defaultValue = "1.2") double seconds)
    {
        return AjaxResult.success(slowSqlService.probe(seconds));
    }

    /**
     * 告警通道状态（OPS-05）：Webhook/SMTP 邮件配置、阈值、发送/抑制统计与最近告警
     */
    @ApiOperation("告警通知状态：Webhook/SMTP 邮件配置/阈值/发送统计/最近告警")
    @GetMapping("/alert/status")
    public AjaxResult alertStatus()
    {
        return AjaxResult.success(alertNotifyService.status());
    }

    /**
     * 告警通道联调（OPS-05）：向 Webhook 和/或 SMTP 邮件发送测试通知
     */
    @ApiOperation("告警联调：向 Webhook / SMTP 邮件发送测试通知（可传 url 或 mailTo 演练）")
    @PostMapping("/alert/test")
    public AjaxResult alertTest(@RequestParam(value = "url", required = false) String url,
            @RequestParam(value = "mailTo", required = false) String mailTo,
            @RequestParam(value = "title", required = false) String title,
            @RequestParam(value = "content", required = false) String content)
    {
        return AjaxResult.success(alertNotifyService.test(url, mailTo, title, content));
    }

    /**
     * 立即执行告警巡检（OPS-05）：从库延迟 + 慢 SQL 阈值判定并触达
     */
    @ApiOperation("立即执行告警巡检：从库延迟 + 慢 SQL 阈值判定并触达")
    @PostMapping("/alert/check")
    public AjaxResult alertCheck()
    {
        return AjaxResult.success(alertNotifyService.checkNow());
    }

    /**
     * 组件复用清单（COMP-04）：逐项调用 Guava/Lang3/IO/Collections4/Codec 并回显输入输出与耗时
     */
    @ApiOperation("组件复用清单：Guava/Lang3/IO/Collections4/Codec 逐项调用证据")
    @GetMapping("/component/demo")
    public AjaxResult componentDemo()
    {
        return AjaxResult.success(componentReuseService.demo());
    }

    /**
     * 令牌桶限流（COMP-04）：重接口每次调用取 1 个许可，超限即拒绝
     */
    @ApiOperation("组件复用-令牌桶限流：尝试获取 1 个导出许可")
    @GetMapping("/component/rate-limit")
    public AjaxResult componentRateLimit()
    {
        return AjaxResult.success(componentReuseService.rateLimit());
    }

    /**
     * 布隆过滤器预判（COMP-04）：不存在的订单号在回源数据库前被拦截
     */
    @ApiOperation("组件复用-布隆过滤器：订单号存在性预判（不存在的直接拦截）")
    @GetMapping("/component/bloom")
    public AjaxResult componentBloom(@RequestParam(value = "orderId", defaultValue = "1") String orderId)
    {
        return AjaxResult.success(componentReuseService.lookupOrder(orderId));
    }

    /**
     * 布隆过滤器状态（COMP-04）：容量/误判率/已写入元素数/拦截统计
     */
    @ApiOperation("组件复用-布隆过滤器状态：容量/误判率/元素数/拦截统计")
    @GetMapping("/component/bloom/status")
    public AjaxResult componentBloomStatus()
    {
        return AjaxResult.success(componentReuseService.bloomStatus());
    }

    /**
     * 日志检索（OPS-03）：按 traceId / 关键字 / 级别过滤
     */
    @ApiOperation("日志检索：按 traceId / 关键字 / 级别过滤（聚合三实例）")
    @GetMapping("/monitor/logs/search")
    public AjaxResult searchLogs(@RequestParam(value = "traceId", required = false) String traceId,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "level", required = false) String level,
            @RequestParam(value = "limit", defaultValue = "50") int limit)
    {
        return AjaxResult.success(logAggregationService.search(traceId, keyword, level, limit));
    }

    /**
     * 单实例日志检索（OPS-03）：供其他实例内网聚合调用
     */
    @ApiOperation("单实例日志检索（供内网聚合调用）")
    @GetMapping("/monitor/logs/local-search")
    public AjaxResult searchLocalLogs(@RequestParam(value = "traceId", required = false) String traceId,
            @RequestParam(value = "keyword", required = false) String keyword,
            @RequestParam(value = "level", required = false) String level,
            @RequestParam(value = "limit", defaultValue = "50") int limit)
    {
        return AjaxResult.success(logAnalysisService.search(traceId, keyword, level, limit));
    }

    /**
     * 日志 TopN（OPS-03）：错误消息 TopN 或 traceId 活跃度 TopN（聚合三实例）
     */
    @ApiOperation("日志 TopN：错误消息或 traceId 出现次数排行（聚合三实例）")
    @GetMapping("/monitor/logs/top")
    public AjaxResult topLogs(@RequestParam(value = "type", defaultValue = "error") String type,
            @RequestParam(value = "top", defaultValue = "10") int top)
    {
        if ("traceId".equalsIgnoreCase(type))
        {
            return AjaxResult.success(logAggregationService.topTraces(top));
        }
        return AjaxResult.success(logAggregationService.topErrors(top));
    }

    @ApiOperation("单实例错误 TopN（供内网聚合调用）")
    @GetMapping("/monitor/logs/local-top-errors")
    public AjaxResult localTopErrors(@RequestParam(value = "top", defaultValue = "10") int top)
    {
        return AjaxResult.success(logAnalysisService.topErrors(top));
    }

    @ApiOperation("单实例 traceId TopN（供内网聚合调用）")
    @GetMapping("/monitor/logs/local-top-traces")
    public AjaxResult localTopTraces(@RequestParam(value = "top", defaultValue = "10") int top)
    {
        return AjaxResult.success(logAnalysisService.topTraces(top));
    }

    /**
     * 图谱状态（GRAPH-00）：是否配置、是否在线、各类节点数量
     */
    @ApiOperation("业务知识图谱状态：Neo4j 连通性与节点数量")
    @GetMapping("/graph/status")
    public AjaxResult graphStatus()
    {
        return AjaxResult.success(businessGraphService.status());
    }

    /**
     * 创建图谱约束与索引（GRAPH-00）
     */
    @ApiOperation("创建业务图谱唯一约束与索引")
    @PostMapping("/graph/schema")
    public AjaxResult graphSchema()
    {
        return AjaxResult.success(businessGraphService.ensureSchema());
    }

    /**
     * 全量导入业务图谱（GRAPH-01 / GRAPH-04）
     */
    @ApiOperation("业务图谱全量导入：订单-工单-批次-物料-质检-发货")
    @PostMapping("/graph/import")
    public AjaxResult graphImport()
    {
        return AjaxResult.success(businessGraphService.importAll());
    }

    /**
     * 图谱总览（GRAPH-03）：nodes / edges，Neo4j 不可用时自动回退 MySQL
     */
    @ApiOperation("业务图谱总览：节点与关系（Neo4j 不可用自动回退 MySQL）")
    @GetMapping("/graph/overview")
    public AjaxResult graphOverview()
    {
        return AjaxResult.success(businessGraphService.overview());
    }

    /**
     * 批次全链路查询（GRAPH-01）：批次 → 工单 → 订单 → 质检
     */
    @ApiOperation("批次全链路查询：批次/工单/订单/质检")
    @GetMapping("/graph/batch/{batchCode}")
    public AjaxResult graphBatch(@PathVariable("batchCode") String batchCode)
    {
        return AjaxResult.success(businessGraphService.batchFlow(batchCode));
    }

    /**
     * 增量同步状态（GRAPH-02）：事件计数、水位、最近事件与 Neo4j 连通性
     */
    @ApiOperation("图谱增量同步状态：事件计数/水位/最近事件/Neo4j 连通性")
    @GetMapping("/graph/incremental/status")
    public AjaxResult graphIncrementalStatus()
    {
        return AjaxResult.success(graphIncrementalSyncService.status());
    }

    /**
     * 增量同步补跑（GRAPH-02）：Neo4j 恢复后按时间窗口补发事件并立即消费
     */
    @ApiOperation("图谱增量补跑：重置失败事件 + 按时间窗口补扫 + 立即消费")
    @PostMapping("/graph/incremental/sync")
    public AjaxResult graphIncrementalSync(
            @RequestParam(value = "lookbackSeconds", defaultValue = "1800") int lookbackSeconds)
    {
        return AjaxResult.success(graphIncrementalSyncService.syncNow(lookbackSeconds));
    }

    /**
     * 手工投递增量事件（GRAPH-02 演示用）
     */
    @ApiOperation("手工投递图谱增量事件：ORDER_CONFIRMED / WORKORDER_CREATED")
    @PostMapping("/graph/incremental/event")
    public AjaxResult graphIncrementalEvent(@RequestParam(value = "type") String type,
            @RequestParam(value = "code") String code)
    {
        return AjaxResult.success(graphIncrementalSyncService.publishEvent(type, code));
    }

    private List<WmSalesOrder> orders()
    {
        List<WmSalesOrder> list = wmSalesOrderService.selectWmSalesOrderList(new WmSalesOrder());
        return list == null ? Collections.emptyList() : list;
    }

    private ResponseEntity<byte[]> download(byte[] data, String filename, String contentType)
    {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.parseMediaType(contentType));
        headers.setContentDispositionFormData("attachment", filename);
        return new ResponseEntity<>(data, headers, HttpStatus.OK);
    }
}
