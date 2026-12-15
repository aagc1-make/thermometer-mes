package com.ktg.mes.optimization.screen;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.ktg.common.annotation.DataSource;
import com.ktg.common.cache.MesCacheManager;
import com.ktg.common.enums.DataSourceType;

/**
 * 大屏区域分布数据。
 *
 * <p>从客户订单的收货地址/客户名称中识别省份，聚合订单数与金额；
 * 识别不到省份的归入“其他”，保证地图数据完整。</p>
 *
 * <p>聚合结果属高频只读数据，走 Caffeine + Redis 两级缓存（CACHE-01）。</p>
 */
@Service
public class ScreenRegionService
{
    /** 缓存名 */
    static final String CACHE_NAME = "screen_region";

    /** 缓存有效期（秒），大屏聚合允许秒级延迟 */
    private static final long CACHE_TTL_SECONDS = 30L;

    private static final String[] PROVINCES = {
            "北京", "天津", "河北", "山西", "内蒙古", "辽宁", "吉林", "黑龙江",
            "上海", "江苏", "浙江", "安徽", "福建", "江西", "山东", "河南",
            "湖北", "湖南", "广东", "广西", "海南", "重庆", "四川", "贵州",
            "云南", "西藏", "陕西", "甘肃", "青海", "宁夏", "新疆", "台湾",
            "香港", "澳门"
    };

    private static final String REGION_SQL = buildSql();

    private final JdbcTemplate jdbc;

    private final MesCacheManager mesCacheManager;

    public ScreenRegionService(JdbcTemplate jdbc, MesCacheManager mesCacheManager)
    {
        this.jdbc = jdbc;
        this.mesCacheManager = mesCacheManager;
    }

    /**
     * 大屏区域聚合：缓存未命中时从从库读取（UI-05：大屏刷新不增加主库 QPS）。
     */
    @DataSource(DataSourceType.SLAVE)
    public List<Map<String, Object>> aggregate()
    {
        return mesCacheManager.get(CACHE_NAME, "all", CACHE_TTL_SECONDS, this::loadRegion);
    }

    private List<Map<String, Object>> loadRegion()
    {
        return jdbc.query(REGION_SQL, (rs, i) -> {
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("name", rs.getString(1));
            row.put("value", rs.getLong(2));
            row.put("amount", rs.getBigDecimal(3));
            return row;
        });
    }

    /** 仅由固定省份常量生成，按原先匹配顺序取第一个命中，返回至多 35 个地区。 */
    private static String buildSql()
    {
        StringBuilder sql = new StringBuilder("SELECT CASE ");
        for (String province : PROVINCES)
        {
            sql.append("WHEN INSTR(CONCAT_WS(' ', address, client_name), '").append(province)
                    .append("') > 0 THEN '").append(province).append("' ");
        }
        return sql.append("ELSE '其他' END AS province_name, COUNT(*) AS qty, COALESCE(SUM(total_amount), 0) ")
                .append("FROM wm_sales_order GROUP BY province_name ORDER BY qty DESC, MAX(order_id) DESC")
                .toString();
    }
}
