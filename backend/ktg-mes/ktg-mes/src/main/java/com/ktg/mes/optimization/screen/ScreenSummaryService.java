package com.ktg.mes.optimization.screen;

import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Service;

import com.ktg.common.cache.MesCacheManager;

/**
 * 大屏聚合接口（UI-05）：区域分布 + 订单/设备汇总。
 *
 * <p>聚合结果走 Caffeine + Redis 两级缓存（15 秒），未命中时由 {@link ScreenDataReader}
 * 从从库读取，满足“大屏刷新时主库 QPS 不升高”的验收要求。</p>
 */
@Service
public class ScreenSummaryService
{
    static final String CACHE_NAME = "screen_summary";
    static final String PRODUCTION_CACHE = "screen_production";

    /** 大屏数据允许 15 秒延迟 */
    private static final long CACHE_TTL_SECONDS = 15L;

    private final MesCacheManager mesCacheManager;

    private final ScreenDataReader screenDataReader;

    private final ScreenRegionService screenRegionService;

    public ScreenSummaryService(MesCacheManager mesCacheManager, ScreenDataReader screenDataReader,
            ScreenRegionService screenRegionService)
    {
        this.mesCacheManager = mesCacheManager;
        this.screenDataReader = screenDataReader;
        this.screenRegionService = screenRegionService;
    }

    public Map<String, Object> summary()
    {
        return mesCacheManager.get(CACHE_NAME, "all", CACHE_TTL_SECONDS, this::load);
    }

    public Map<String, Object> production()
    {
        return mesCacheManager.get(PRODUCTION_CACHE, "all", 5L, screenDataReader::production);
    }

    private static final List<String> SECTIONS = Arrays.asList("workorder", "feedback", "stock", "machinery");

    public Map<String, Object> production(String requested)
    {
        if (requested == null)
        {
            return production();
        }
        Set<String> sections = new LinkedHashSet<>(Arrays.asList(requested.split(",", -1)));
        if (!SECTIONS.containsAll(sections))
        {
            throw new IllegalArgumentException("无效的大屏生产分区");
        }
        if (sections.size() == SECTIONS.size())
        {
            return production();
        }
        // 单区事件复用独立缓存；组合刷新一次查询所选分区，避免组合键和交叉失效。
        if (sections.size() == 1)
        {
            String section = sections.iterator().next();
            return mesCacheManager.get(PRODUCTION_CACHE, section, 5L,
                    () -> screenDataReader.production(Collections.singleton(section)));
        }
        return screenDataReader.production(sections);
    }

    /** 业务成功后先通知缓存失效，再发送 WebSocket 刷新事件。 */
    public void invalidate(String event)
    {
        if (SECTIONS.contains(event))
        {
            mesCacheManager.evictAfterCommit(PRODUCTION_CACHE, "all");
            mesCacheManager.evictAfterCommit(PRODUCTION_CACHE, event);
        }
        if ("sales".equals(event))
        {
            mesCacheManager.evictAfterCommit(ScreenRegionService.CACHE_NAME, "all");
        }
        if ("sales".equals(event) || "machinery".equals(event))
        {
            mesCacheManager.evictAfterCommit(CACHE_NAME, "all");
        }
    }

    private Map<String, Object> load()
    {
        Map<String, Object> data = new LinkedHashMap<>(screenDataReader.read());
        List<Map<String, Object>> region = screenRegionService.aggregate();
        data.put("region", region);
        data.put("updatedAt", System.currentTimeMillis());
        return data;
    }
}
