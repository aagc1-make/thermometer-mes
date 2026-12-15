package com.ktg.mes.optimization.monitor;

import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import java.util.stream.Collectors;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Component;

/** 进程内 HTTP 指标。按秒保留 60 个桶，无需存储每次请求或请求参数。 */
@Component
public class RequestMetrics
{
    private static final int WINDOW_SECONDS = 60;
    private final LongAdder total = new LongAdder();
    private final LongAdder serverErrors = new LongAdder();
    private final ConcurrentHashMap<String, LongAdder> paths = new ConcurrentHashMap<>();
    private final Bucket[] buckets = new Bucket[WINDOW_SECONDS];
    private final Clock clock;
    private final long slowMs;

    private static class Bucket
    {
        long second;
        long count;
        long elapsed;
        long slow;
        long max;
        String slowestPath = "";

        void merge(Bucket other)
        {
            count += other.count;
            elapsed += other.elapsed;
            slow += other.slow;
            if (other.max > max)
            {
                max = other.max;
                slowestPath = other.slowestPath;
            }
        }
    }

    @Autowired
    public RequestMetrics(Environment env)
    {
        this(Clock.systemUTC(), env.getProperty("mes.alert.http-slow-ms", Long.class, 1000L));
    }

    RequestMetrics(Clock clock, long slowMs)
    {
        this.clock = clock;
        this.slowMs = Math.max(1L, slowMs);
    }

    public void record(String path, int status, long durationMs)
    {
        total.increment();
        if (status >= 500)
        {
            serverErrors.increment();
        }
        String route = normalize(path);
        paths.computeIfAbsent(route, key -> new LongAdder()).increment();
        // 桶换秒和计数同锁，避免新秒首批请求并发 reset 造成漏记。
        synchronized (buckets)
        {
            long second = clock.millis() / 1000L;
            int slot = (int) Math.floorMod(second, (long) WINDOW_SECONDS);
            Bucket b = buckets[slot];
            if (b == null || b.second != second)
            {
                b = new Bucket();
                b.second = second;
                buckets[slot] = b;
            }
            b.count++;
            b.elapsed += Math.max(0L, durationMs);
            if (durationMs >= slowMs)
            {
                b.slow++;
            }
            if (durationMs > b.max)
            {
                b.max = durationMs;
                b.slowestPath = route;
            }
        }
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
        return window(10).count / 10L;
    }

    public long qpsLast60s()
    {
        return window(60).count / 60L;
    }

    public Map<String, Object> latency()
    {
        Bucket b = window(WINDOW_SECONDS);
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("windowSeconds", WINDOW_SECONDS);
        data.put("thresholdMs", slowMs);
        data.put("requests", b.count);
        data.put("slowCount", b.slow);
        data.put("avgMs", b.count == 0 ? 0D : ((double) b.elapsed / b.count));
        data.put("maxMs", b.max);
        data.put("slowestPath", b.slowestPath);
        return data;
    }

    public Map<String, Object> snapshot()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("totalRequests", totalRequests());
        data.put("serverErrors", serverErrors());
        data.put("qpsLast10s", qpsLast10s());
        data.put("qpsLast60s", qpsLast60s());
        data.put("topPaths", topPaths(10));
        data.put("latency", latency());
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

    private Bucket window(int seconds)
    {
        Bucket result = new Bucket();
        synchronized (buckets)
        {
            long now = clock.millis() / 1000L;
            for (Bucket b : buckets)
            {
                if (b != null && b.second > now - seconds && b.second <= now)
                {
                    result.merge(b);
                }
            }
        }
        return result;
    }

    private String normalize(String path)
    {
        if (path == null || path.isEmpty())
        {
            return "/";
        }
        int query = path.indexOf('?');
        return (query < 0 ? path : path.substring(0, query)).replaceAll("/\\d+", "/{id}");
    }
}
