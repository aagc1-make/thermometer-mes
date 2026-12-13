package com.ktg.mes.optimization.screen;

import java.util.LinkedHashMap;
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
    private static final String CACHE_NAME = "screen_summary";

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

    private Map<String, Object> load()
    {
        Map<String, Object> data = new LinkedHashMap<>(screenDataReader.read());
        List<Map<String, Object>> region = screenRegionService.aggregate();
        data.put("region", region);
        data.put("updatedAt", System.currentTimeMillis());
        return data;
    }
}
