package com.ktg.mes.optimization.monitor;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.alibaba.druid.stat.DruidStatManagerFacade;

/**
 * 慢 SQL TopN（OPS-02）：读取 Druid StatFilter 已采集的 SQL 统计。
 *
 * <p>统计阈值由 `spring.datasource.druid.filter.stat.slow-sql-millis: 1000` 控制，
 * 同时开启 `log-slow-sql`，所以慢 SQL 既能在面板高亮，也会写日志。</p>
 */
@Service
public class SlowSqlService
{
    private static final long SLOW_MS = 1000L;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * 现场采样探针：主动执行一条 1~3 秒的 SQL，让 Druid 采集到真实慢 SQL。
     */
    public Map<String, Object> probe(double seconds)
    {
        double sleep = Math.max(1.0, Math.min(seconds, 3.0));
        long start = System.currentTimeMillis();
        jdbcTemplate.queryForObject("SELECT SLEEP(" + sleep + ")", Long.class);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("sleepSeconds", sleep);
        result.put("elapsedMs", System.currentTimeMillis() - start);
        result.put("message", "慢 SQL 已执行，可调用 /monitor/slow-sql 查看 TopN");
        return result;
    }

    public Map<String, Object> top(int limit)
    {
        int size = Math.max(1, Math.min(limit, 50));
        List<Map<String, Object>> slowList = new ArrayList<>();
        int totalSql = 0;
        try
        {
            List<Map<String, Object>> all = DruidStatManagerFacade.getInstance().getSqlStatDataList(null);
            if (all != null)
            {
                totalSql = all.size();
                for (Map<String, Object> stat : all)
                {
                    long maxMs = longValue(stat.get("MaxTimespan"));
                    long executeCount = longValue(stat.get("ExecuteCount"));
                    long totalMs = longValue(stat.get("TotalTime"));
                    long avgMs = executeCount == 0 ? 0 : totalMs / executeCount;
                    if (maxMs < SLOW_MS && avgMs < SLOW_MS)
                    {
                        continue;
                    }
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("sql", shorten(String.valueOf(stat.get("SQL"))));
                    item.put("executeCount", executeCount);
                    item.put("maxMs", maxMs);
                    item.put("avgMs", avgMs);
                    item.put("totalMs", totalMs);
                    item.put("errorCount", longValue(stat.get("ErrorCount")));
                    item.put("lastTime", String.valueOf(stat.get("LastTime")));
                    slowList.add(item);
                }
            }
        }
        catch (Exception ignore)
        {
            // Druid 统计未启用时返回空列表
        }

        slowList.sort(Comparator.comparingLong((Map<String, Object> item) -> (Long) item.get("maxMs")).reversed());
        List<Map<String, Object>> top = slowList.size() > size ? new ArrayList<>(slowList.subList(0, size)) : slowList;

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("thresholdMs", SLOW_MS);
        result.put("totalSql", totalSql);
        result.put("slowSqlCount", slowList.size());
        result.put("top", top);
        if (top.isEmpty())
        {
            result.put("message", "暂无超过 " + SLOW_MS + "ms 的慢 SQL");
        }
        return result;
    }

    private long longValue(Object value)
    {
        if (value instanceof Number)
        {
            return ((Number) value).longValue();
        }
        if (value == null)
        {
            return 0L;
        }
        try
        {
            return Long.parseLong(String.valueOf(value));
        }
        catch (NumberFormatException e)
        {
            return 0L;
        }
    }

    private String shorten(String sql)
    {
        String normalized = sql == null ? "" : sql.replaceAll("\\s+", " ").trim();
        return normalized.length() > 500 ? normalized.substring(0, 500) + "..." : normalized;
    }
}
