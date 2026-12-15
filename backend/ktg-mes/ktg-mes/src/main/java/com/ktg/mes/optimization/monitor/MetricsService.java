package com.ktg.mes.optimization.monitor;

import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryUsage;
import java.lang.management.RuntimeMXBean;
import java.lang.management.ThreadMXBean;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.alibaba.druid.pool.DruidDataSource;
import com.alibaba.druid.stat.DruidDataSourceStatManager;

/**
 * 运行指标聚合（OPS-01）：JVM、HTTP QPS、Druid 连接池，支持 JSON 与 Prometheus 文本两种输出。
 *
 * <p>课程要求“Actuator + Prometheus + Grafana”；本项目离线依赖中无 actuator/micrometer，
 * 因此用 JDK MXBean + Druid 统计自建指标端点，Prometheus 仍可直接抓取。</p>
 */
@Service
public class MetricsService
{
    @Autowired
    private RequestMetrics requestMetrics;

    public Map<String, Object> snapshot()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("jvm", jvm());
        data.put("http", requestMetrics.snapshot());
        data.put("druid", druid());
        data.put("timestamp", System.currentTimeMillis());
        return data;
    }

    public String prometheus()
    {
        Map<String, Object> jvm = jvm();
        StringBuilder text = new StringBuilder();
        line(text, "mes_jvm_heap_used_bytes", "JVM heap used bytes", jvm.get("heapUsedBytes"));
        line(text, "mes_jvm_heap_max_bytes", "JVM heap max bytes", jvm.get("heapMaxBytes"));
        line(text, "mes_jvm_non_heap_used_bytes", "JVM non-heap used bytes", jvm.get("nonHeapUsedBytes"));
        line(text, "mes_jvm_threads_live", "Live thread count", jvm.get("threadsLive"));
        line(text, "mes_jvm_gc_count_total", "GC collection count", jvm.get("gcCount"));
        line(text, "mes_jvm_gc_time_ms_total", "GC collection time in ms", jvm.get("gcTimeMs"));
        line(text, "mes_jvm_uptime_seconds", "JVM uptime seconds", jvm.get("uptimeSeconds"));

        line(text, "mes_http_requests_total", "HTTP requests total", requestMetrics.totalRequests());
        line(text, "mes_http_server_errors_total", "HTTP 5xx responses", requestMetrics.serverErrors());
        line(text, "mes_http_qps_10s", "HTTP QPS over last 10s", requestMetrics.qpsLast10s());
        line(text, "mes_http_qps_60s", "HTTP QPS over last 60s", requestMetrics.qpsLast60s());

        Map<String, Object> latency = requestMetrics.latency();
        line(text, "mes_http_duration_avg_ms_60s", "Average request duration in ms over 60s", latency.get("avgMs"));
        line(text, "mes_http_duration_max_ms_60s", "Maximum request duration in ms over 60s", latency.get("maxMs"));
        line(text, "mes_http_slow_requests_60s", "Requests at or over latency threshold in 60s", latency.get("slowCount"));

        for (Map<String, Object> pool : druid())
        {
            String name = String.valueOf(pool.get("name")).replace("\"", "");
            text.append("mes_druid_active_connections{pool=\"").append(name).append("\"} ")
                    .append(pool.get("active")).append('\n');
            text.append("mes_druid_idle_connections{pool=\"").append(name).append("\"} ")
                    .append(pool.get("idle")).append('\n');
            text.append("mes_druid_wait_threads{pool=\"").append(name).append("\"} ")
                    .append(pool.get("waitThreads")).append('\n');
            text.append("mes_druid_connect_count_total{pool=\"").append(name).append("\"} ")
                    .append(pool.get("connectCount")).append('\n');
            text.append("mes_druid_error_count_total{pool=\"").append(name).append("\"} ")
                    .append(pool.get("errorCount")).append('\n');
        }
        return text.toString();
    }

    public List<Map<String, Object>> druid()
    {
        List<Map<String, Object>> pools = new ArrayList<>();
        try
        {
            Set<?> instances = DruidDataSourceStatManager.getDruidDataSourceInstances();
            for (Object item : instances)
            {
                if (!(item instanceof DruidDataSource))
                {
                    continue;
                }
                DruidDataSource dataSource = (DruidDataSource) item;
                Map<String, Object> pool = new LinkedHashMap<>();
                pool.put("name", safeName(dataSource));
                pool.put("active", dataSource.getActiveCount());
                pool.put("idle", dataSource.getPoolingCount());
                pool.put("maxActive", dataSource.getMaxActive());
                pool.put("waitThreads", dataSource.getWaitThreadCount());
                pool.put("connectCount", dataSource.getConnectCount());
                pool.put("errorCount", dataSource.getErrorCount());
                pools.add(pool);
            }
        }
        catch (Exception ignore)
        {
            // Druid 统计未初始化时返回空列表，不影响其他指标
        }
        return pools;
    }

    private Map<String, Object> jvm()
    {
        Runtime runtime = Runtime.getRuntime();
        MemoryUsage heap = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
        MemoryUsage nonHeap = ManagementFactory.getMemoryMXBean().getNonHeapMemoryUsage();
        ThreadMXBean threads = ManagementFactory.getThreadMXBean();
        RuntimeMXBean runtimeBean = ManagementFactory.getRuntimeMXBean();

        long gcCount = 0;
        long gcTime = 0;
        for (GarbageCollectorMXBean gc : ManagementFactory.getGarbageCollectorMXBeans())
        {
            gcCount += gc.getCollectionCount() < 0 ? 0 : gc.getCollectionCount();
            gcTime += gc.getCollectionTime() < 0 ? 0 : gc.getCollectionTime();
        }

        Map<String, Object> jvm = new LinkedHashMap<>();
        jvm.put("heapUsedBytes", heap.getUsed());
        jvm.put("heapMaxBytes", runtime.maxMemory());
        jvm.put("nonHeapUsedBytes", nonHeap.getUsed());
        jvm.put("threadsLive", threads.getThreadCount());
        jvm.put("threadsPeak", threads.getPeakThreadCount());
        jvm.put("gcCount", gcCount);
        jvm.put("gcTimeMs", gcTime);
        jvm.put("uptimeSeconds", runtimeBean.getUptime() / 1000L);
        return jvm;
    }

    private String safeName(DruidDataSource dataSource)
    {
        try
        {
            String url = dataSource.getUrl();
            if (url != null && url.contains("//"))
            {
                String rest = url.substring(url.indexOf("//") + 2);
                int slash = rest.indexOf('/');
                String hostPort = slash > 0 ? rest.substring(0, slash) : rest;
                int question = hostPort.indexOf('?');
                return question > 0 ? hostPort.substring(0, question) : hostPort;
            }
        }
        catch (Exception ignore)
        {
            // 取不到 URL 时退回身份哈希
        }
        return "druid-" + System.identityHashCode(dataSource);
    }

    private void line(StringBuilder text, String name, String help, Object value)
    {
        text.append("# HELP ").append(name).append(' ').append(help).append('\n');
        text.append("# TYPE ").append(name).append(" gauge\n");
        text.append(name).append(' ').append(value).append('\n');
    }
}
