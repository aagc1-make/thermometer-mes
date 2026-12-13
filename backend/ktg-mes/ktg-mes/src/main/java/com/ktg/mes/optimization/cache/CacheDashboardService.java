package com.ktg.mes.optimization.cache;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import com.ktg.common.cache.MesCacheManager;
import com.ktg.common.core.domain.entity.SysDictType;
import com.ktg.mes.optimization.screen.ScreenRegionService;
import com.ktg.system.service.ISysDictTypeService;

/**
 * 缓存命中率看板与预热（CACHE-06）。
 *
 * <p>看板数据：整体命中率（>=90% 正常、<70% 标红）、L1 键数、Redis 内存占用、热点 Key 排行；
 * 预热：应用启动后在后台线程预热大屏区域聚合与全部字典主数据，避免首个真实请求回源。</p>
 *
 * @author ktg
 */
@Service
public class CacheDashboardService implements ApplicationRunner
{
    private static final Logger log = LoggerFactory.getLogger(CacheDashboardService.class);

    /** 命中率健康阈值：>=90% 正常 */
    private static final double HEALTHY_RATE = 0.9D;

    /** 命中率告警阈值：<70% 标红 */
    private static final double CRITICAL_RATE = 0.7D;

    @Autowired
    private MesCacheManager mesCacheManager;

    @Autowired
    private ScreenRegionService screenRegionService;

    @Autowired
    private ISysDictTypeService sysDictTypeService;

    @Autowired(required = false)
    private StringRedisTemplate stringRedisTemplate;

    /** 启动预热开关 */
    @Value("${mes.cache.warmup-enabled:true}")
    private boolean warmupEnabled;

    @Override
    public void run(ApplicationArguments args)
    {
        if (!warmupEnabled)
        {
            log.info("[cache] 启动预热已关闭（mes.cache.warmup-enabled=false）");
            return;
        }
        Thread thread = new Thread(() -> {
            try
            {
                Map<String, Object> result = preheat();
                log.info("[cache] 启动预热完成：{}", result);
            }
            catch (Exception e)
            {
                log.warn("[cache] 启动预热失败（不影响业务）：{}", e.getMessage());
            }
        }, "mes-cache-warmup");
        thread.setDaemon(true);
        thread.start();
    }

    /**
     * 看板数据：命中率状态、键数量、内存与热点 Key。
     */
    public Map<String, Object> dashboard()
    {
        Map<String, Object> stats = mesCacheManager.stats();
        double hitRate = toDouble(stats.get("hitRate"));
        String status = hitRate >= HEALTHY_RATE ? "HEALTHY" : (hitRate >= CRITICAL_RATE ? "WARNING" : "CRITICAL");
        stats.put("status", status);
        stats.put("thresholds", mapOf("healthy", HEALTHY_RATE, "critical", CRITICAL_RATE));
        stats.put("redis", redisInfo());
        return stats;
    }

    /**
     * 手工/启动预热：先预热大屏区域聚合，再逐个预热字典类型数据。
     */
    public Map<String, Object> preheat()
    {
        long begin = System.currentTimeMillis();
        int dictCount = 0;
        // 1) 大屏区域聚合（CACHE-01 / UI-05 高频只读）
        int regionSize = 0;
        try
        {
            List<Map<String, Object>> region = screenRegionService.aggregate();
            regionSize = region == null ? 0 : region.size();
        }
        catch (Exception e)
        {
            log.warn("[cache] 预热大屏区域失败：{}", e.getMessage());
        }
        // 2) 字典主数据（CACHE-00 Memcached 高频主数据）
        try
        {
            List<SysDictType> types = sysDictTypeService.selectDictTypeAll();
            if (types != null)
            {
                for (SysDictType type : types)
                {
                    if (type.getDictType() == null)
                    {
                        continue;
                    }
                    sysDictTypeService.selectDictDataByType(type.getDictType());
                    dictCount++;
                }
            }
        }
        catch (Exception e)
        {
            log.warn("[cache] 预热字典失败：{}", e.getMessage());
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("warmed", true);
        result.put("regionProvinces", regionSize);
        result.put("dictTypes", dictCount);
        result.put("costMs", System.currentTimeMillis() - begin);
        result.put("hitRate", mesCacheManager.stats().get("hitRate"));
        log.info("[cache] 手动预热完成：dictTypes={} regionProvinces={} cost={}ms",
                dictCount, regionSize, System.currentTimeMillis() - begin);
        return result;
    }

    /**
     * Redis 内存与 Key 数量（L2 层运行态）。
     */
    private Map<String, Object> redisInfo()
    {
        Map<String, Object> info = new LinkedHashMap<>();
        if (stringRedisTemplate == null)
        {
            info.put("available", false);
            return info;
        }
        try
        {
            Properties memory = stringRedisTemplate.execute(
                    (RedisCallback<Properties>) connection -> connection.info("memory"));
            Long dbSize = stringRedisTemplate.execute((RedisCallback<Long>) connection -> connection.dbSize());
            info.put("available", true);
            info.put("usedMemory", memory == null ? null : memory.getProperty("used_memory_human"));
            info.put("keys", dbSize);
        }
        catch (Exception e)
        {
            info.put("available", false);
            info.put("error", e.getMessage());
        }
        return info;
    }

    private static double toDouble(Object value)
    {
        if (value instanceof Number)
        {
            return ((Number) value).doubleValue();
        }
        return 0D;
    }

    private static Map<String, Object> mapOf(Object... pairs)
    {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2)
        {
            map.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return map;
    }
}
