package com.ktg.mes.optimization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.*;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.ktg.common.cache.MesCacheManager;
import com.ktg.mes.optimization.screen.ScreenDataReader;
import com.ktg.mes.optimization.screen.ScreenSummaryService;

class ScreenProductionTest
{
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final ScreenDataReader reader = new ScreenDataReader(jdbc);

    private Map<String, Object> row(Object... pairs)
    {
        Map<String, Object> row = new HashMap<>();
        for (int i = 0; i < pairs.length; i += 2)
        {
            row.put((String) pairs[i], pairs[i + 1]);
        }
        return row;
    }

    @Test
    void groupsStatusesAndIncludesOlderFeedbackOnlyInLifetimeTotals()
    {
        String today = LocalDate.now(ZoneId.of("Asia/Shanghai")).toString();
        when(jdbc.queryForList(contains("FROM pro_workorder"))).thenReturn(Arrays.asList(
                row("status", "FINISHED", "qty", 4), row("status", null, "qty", 2), row("status", "DRAFT", "qty", 1)));
        when(jdbc.queryForList(contains("FROM dv_machinery"))).thenReturn(Arrays.asList(
                row("status", "WORKING", "qty", 2), row("status", "IDLE", "qty", 1)));
        when(jdbc.queryForMap(contains("quantity_onhand <> 0"))).thenReturn(row("stock", 42, "stockWh", 2));
        when(jdbc.queryForList(contains("status = 'FINISHED'"), anyString(), anyString())).thenReturn(Arrays.asList(
                row("production_day", null, "reported", 100, "qualified", 80),
                row("production_day", today, "reported", 20, "qualified", 19)));
        Map<String, Object> data = reader.production();
        assertEquals(row("FINISHED", 4L, "DRAFT", 3L), data.get("workorders"));
        assertEquals(row("woTotal", 7L, "woDone", 4L, "stock", 42, "stockWh", 2,
                "machTotal", 3L, "machRun", 2L, "machRate", new BigDecimal("66.7"),
                "rate", new BigDecimal("82.5"), "unq", new BigDecimal("21.00")), data.get("kpi"));
        List<?> trend = (List<?>) data.get("trend");
        assertEquals(14, trend.size());
        assertEquals(row("day", today, "value", new BigDecimal("19.00")), trend.get(13));
        assertEquals(new BigDecimal("0.00"), ((Map<?, ?>) trend.get(0)).get("value"));
    }

    @Test
    void emptyDataHasFourteenZeroDaysAndNoDivisionByZero()
    {
        when(jdbc.queryForMap(anyString())).thenReturn(row("stock", 0, "stockWh", 0));
        Map<String, Object> data = reader.production();
        Map<?, ?> kpi = (Map<?, ?>) data.get("kpi");
        assertEquals(BigDecimal.ZERO, kpi.get("rate"));
        assertEquals(BigDecimal.ZERO, kpi.get("machRate"));
        assertEquals(14, ((List<?>) data.get("trend")).size());
    }

    @Test
    void salesInvalidateRegionsButMachineChangesDoNot()
    {
        MesCacheManager cache = mock(MesCacheManager.class);
        ScreenSummaryService service = new ScreenSummaryService(cache, reader, null);
        service.invalidate("machinery");
        verify(cache, never()).evictAfterCommit("screen_region", "all");
        service.invalidate("sales");
        verify(cache).evictAfterCommit("screen_region", "all");
        verify(cache).evictAfterCommit("screen_production", "all");
        verify(cache).evictAfterCommit("screen_production", "machinery");
        verify(cache, times(2)).evictAfterCommit("screen_summary", "all");
    }

    @Test
    void partialRefreshOnlyQueriesRequestedSectionsAndRejectsUnknownOnes()
    {
        MesCacheManager cache = mock(MesCacheManager.class);
        ScreenSummaryService service = new ScreenSummaryService(cache, reader, null);
        when(jdbc.queryForMap(contains("quantity_onhand <> 0"))).thenReturn(row("stock", 21, "stockWh", 3));
        when(jdbc.queryForList(contains("FROM dv_machinery"))).thenReturn(Arrays.asList(
                row("status", "IDLE", "qty", 2)));
        Map<String, Object> value = service.production("machinery,stock,stock");
        assertEquals(row("stock", 21, "stockWh", 3, "machTotal", 2L, "machRun", 0L,
                "machRate", new BigDecimal("0.0")), value.get("kpi"));
        assertEquals(row("IDLE", 2L), value.get("machines"));
        assertEquals(3, value.size());
        assertThrows(IllegalArgumentException.class, () -> service.production("stock,sales"));
        assertThrows(IllegalArgumentException.class, () -> service.production("stock,"));
        verify(jdbc).queryForMap(contains("quantity_onhand <> 0"));
        verify(jdbc).queryForList(contains("FROM dv_machinery"));
        verifyNoMoreInteractions(jdbc);
    }
}
