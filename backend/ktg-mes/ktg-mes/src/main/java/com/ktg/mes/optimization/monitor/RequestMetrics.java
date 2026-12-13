package com.ktg.mes.optimization.monitor;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLongArray;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.Collectors;

import org.springframework.stereotype.Component;

/**
 * 轻量 HTTP 指标采集（OPS-01）：总请求数、5xx 数、近 10s/60s QPS、Top 接口。
 *
 * <p>不引入 actuator/micrometer，避免离线构建新增依赖；按秒分桶实现滑动窗口。</p>
 */
@Component
public class RequestMetrics
{
    private static final int WINDOW_SECONDS = 60;

    private final LongAdder total = new LongAdder();

    private final LongAdder serverErrors = new LongAdder();

    private final LongAdder[] buckets = new LongAdder[WINDOW_SECONDS];

    private final AtomicLongArray bucketSecond = new AtomicLongArray(WINDOW_SECONDS);

    private final ConcurrentHashMap<String, LongAdder> paths = new ConcurrentHashMap<>();

    public RequestMetrics()
    {
        for (int i = 0; i < WINDOW_SECONDS; i++)
        {
            buckets[i] = new LongAdder();
        }
    }

    public void record(String path, int status, long durationMs)
    {
        total.increment();
        if (status >= 500)
        {
            serverErrors.increment();
        }
        long second = System.currentTimeMillis() / 1000L;
        int slot = (int) (second % WINDOW_SECONDS);
        if (bucketSecond.get(slot) != second)
        {
            bucketSecond.set(slot, second);
            buckets[slot].reset();
        }
        buckets[slot].increment();
        paths.computeIfAbsent(normalize(path), key -> new LongAdder()).increment();
    }

    public long totalRequests()
    {
        return total.sum();
    }

    public long serverErrors()
    {
        return serverErrors.sum();
    }

    public long qpsLast10s()
    {
        return windowCount(10) / 10L;
    }

    public long qpsLast60s()
    {
        return windowCount(60) / 60L;
    }

    public Map<String, Object> snapshot()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("totalRequests", totalRequests());
        data.put("serverErrors", serverErrors());
        data.put("qpsLast10s", qpsLast10s());
        data.put("qpsLast60s", qpsLast60s());
        data.put("topPaths", topPaths(10));
        return data;
    }

    public Map<String, Long> topPaths(int limit)
    {
        return paths.entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue().sum(), a.getValue().sum()))
                .limit(limit)
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().sum(),
                        (a, b) -> a, LinkedHashMap::new));
    }

    private long windowCount(int seconds)
    {
        long now = System.currentTimeMillis() / 1000L;
        long from = now - seconds + 1;
        long count = 0;
        for (int slot = 0; slot < WINDOW_SECONDS; slot++)
        {
            long second = bucketSecond.get(slot);
            if (second >= from && second <= now)
            {
                count += buckets[slot].sum();
            }
        }
        return count;
    }

    private String normalize(String path)
    {
        if (path == null || path.isEmpty())
        {
            return "/";
        }
        return path.replaceAll("/\\d+", "/{id}");
    }
}
