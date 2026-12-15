package com.ktg.mes.optimization.screen;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.ktg.common.annotation.DataSource;
import com.ktg.common.enums.DataSourceType;

/** 从库只返回分组统计，避免将工单、报工、物料库存和设备明细载入应用。 */
@Service
public class ScreenDataReader
{
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Shanghai");
    private final JdbcTemplate jdbc;

    public ScreenDataReader(JdbcTemplate jdbc)
    {
        this.jdbc = jdbc;
    }

    /** 兼容既有销售订单汇总接口。 */
    @DataSource(DataSourceType.SLAVE)
    public Map<String, Object> read()
    {
        return jdbc.queryForObject("SELECT COUNT(*), COALESCE(SUM(total_amount), 0), "
                + "(SELECT COUNT(*) FROM dv_machinery) FROM wm_sales_order", (rs, i) -> {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("orderCount", rs.getLong(1));
            data.put("orderAmount", rs.getBigDecimal(2).setScale(2, RoundingMode.HALF_UP));
            data.put("machineryCount", rs.getLong(3));
            return data;
        });
    }

    @DataSource(DataSourceType.SLAVE)
    public Map<String, Object> production()
    {
        return production(Arrays.asList("workorder", "machinery", "stock", "feedback"));
    }

    /** 只执行受影响的聚合查询，结果可合并到已有快照。 */
    @DataSource(DataSourceType.SLAVE)
    public Map<String, Object> production(Collection<String> sections)
    {
        Map<String, Object> data = new LinkedHashMap<>();
        Map<String, Object> kpi = new LinkedHashMap<>();
        if (sections.contains("workorder"))
        {
            Map<String, Long> workorders = counts("SELECT status, COUNT(*) AS qty FROM pro_workorder "
                    + "WHERE status IS NULL OR status <> 'DELETED' GROUP BY status", "DRAFT");
            kpi.put("woTotal", workorders.values().stream().mapToLong(Long::longValue).sum());
            kpi.put("woDone", workorders.getOrDefault("FINISHED", 0L));
            data.put("workorders", workorders);
        }
        if (sections.contains("machinery"))
        {
            Map<String, Long> machines = counts("SELECT status, COUNT(*) AS qty FROM dv_machinery GROUP BY status", "UNKNOWN");
            long running = machines.getOrDefault("WORKING", 0L);
            long machineCount = machines.values().stream().mapToLong(Long::longValue).sum();
            kpi.put("machTotal", machineCount);
            kpi.put("machRun", running);
            kpi.put("machRate", percent(BigDecimal.valueOf(running), BigDecimal.valueOf(machineCount)));
            data.put("machines", machines);
        }
        if (sections.contains("stock"))
        {
            Map<String, Object> stock = jdbc.queryForMap("SELECT ROUND(COALESCE(SUM(quantity_onhand), 0), 2) AS stock, "
                    + "COUNT(DISTINCT COALESCE(NULLIF(warehouse_code, ''), warehouse_name, '')) AS stockWh "
                    + "FROM wm_material_stock WHERE quantity_onhand <> 0");
            kpi.put("stock", stock.get("stock"));
            kpi.put("stockWh", stock.get("stockWh"));
        }
        if (sections.contains("feedback"))
        {
            data.put("trend", feedback(kpi));
        }
        data.put("kpi", kpi);
        data.put("updatedAt", System.currentTimeMillis());
        return data;
    }

    private List<Map<String, Object>> feedback(Map<String, Object> kpi)
    {
        LocalDate today = LocalDate.now(BUSINESS_ZONE);
        // 14 天以外和无日期记录合并为一个空日期组，仍计入历史累计合格率。最多返回 15 行。
        List<Map<String, Object>> feedback = jdbc.queryForList(
                "SELECT CASE WHEN COALESCE(feedback_time, create_time) >= ? "
                + "AND COALESCE(feedback_time, create_time) < ? THEN DATE(COALESCE(feedback_time, create_time)) END AS production_day, "
                + "COALESCE(SUM(quantity_feedback), 0) AS reported, COALESCE(SUM(quantity_qualified), 0) AS qualified "
                + "FROM pro_feedback WHERE status = 'FINISHED' GROUP BY production_day",
                today.minusDays(13).toString(), today.plusDays(1).toString());
        return feedbackTrend(today, feedback, kpi);
    }

    private Map<String, Long> counts(String sql, String fallback)
    {
        Map<String, Long> counts = new LinkedHashMap<>();
        for (Map<String, Object> row : jdbc.queryForList(sql))
        {
            String status = (String) row.get("status");
            counts.merge(status == null || status.isEmpty() ? fallback : status,
                    ((Number) row.get("qty")).longValue(), Long::sum);
        }
        return counts;
    }

    private List<Map<String, Object>> feedbackTrend(LocalDate today, List<Map<String, Object>> rows,
            Map<String, Object> kpi)
    {
        BigDecimal total = BigDecimal.ZERO;
        BigDecimal qualified = BigDecimal.ZERO;
        Map<String, BigDecimal> days = new LinkedHashMap<>();
        for (Map<String, Object> row : rows)
        {
            BigDecimal quantity = new BigDecimal(row.get("qualified").toString());
            total = total.add(new BigDecimal(row.get("reported").toString()));
            qualified = qualified.add(quantity);
            if (row.get("production_day") != null)
            {
                days.put(row.get("production_day").toString(), quantity);
            }
        }
        kpi.put("rate", percent(qualified, total));
        kpi.put("unq", total.subtract(qualified).max(BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP));
        List<Map<String, Object>> trend = new ArrayList<>();
        for (int offset = 13; offset >= 0; offset--)
        {
            String day = today.minusDays(offset).toString();
            Map<String, Object> point = new LinkedHashMap<>();
            point.put("day", day);
            point.put("value", days.getOrDefault(day, BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP));
            trend.add(point);
        }
        return trend;
    }

    private BigDecimal percent(BigDecimal value, BigDecimal total)
    {
        return total.signum() <= 0 ? BigDecimal.ZERO : value.movePointRight(2).divide(total, 1, RoundingMode.HALF_UP);
    }
}
