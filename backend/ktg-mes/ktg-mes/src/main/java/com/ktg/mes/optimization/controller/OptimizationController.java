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

import com.ktg.common.cache.MesCacheManager;
import com.ktg.common.core.domain.AjaxResult;
import com.ktg.common.degrade.DegradeSwitch;
import com.ktg.mes.optimization.cache.CacheDashboardService;
import com.ktg.mes.optimization.degrade.DegradeCoordinator;
import com.ktg.mes.optimization.async.AsyncTaskRegistry;
import com.ktg.mes.optimization.async.OrderAsyncTaskService;
import com.ktg.mes.optimization.db.DbRoutingProbeService;
import com.ktg.mes.optimization.db.ReplicaDelayMonitor;
import com.ktg.mes.optimization.diag.EnvSelfCheckService;
import com.ktg.mes.optimization.doc.JFreeChartService;
import com.ktg.mes.optimization.doc.PoiDocumentService;
import com.ktg.mes.optimization.lock.DistributedJobDemo;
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
    private CacheDashboardService cacheDashboardService;

    @Autowired
    private ScreenSummaryService screenSummaryService;

    @Autowired
    private DistributedJobDemo distributedJobDemo;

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
