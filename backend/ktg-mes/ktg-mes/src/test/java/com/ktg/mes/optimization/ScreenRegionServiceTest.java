package com.ktg.mes.optimization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;

import com.ktg.common.cache.MesCacheManager;
import com.ktg.mes.optimization.screen.ScreenRegionService;

class ScreenRegionServiceTest
{
    @Test
    void provinceAggregationUsesAddressAndCustomerWithFallback() throws Exception
    {
        JdbcTemplate jdbc = mock(JdbcTemplate.class);
        when(jdbc.query(anyString(), any(RowMapper.class))).thenAnswer(call -> {
            String sql = call.getArgument(0);
            assertTrue(sql.contains("CONCAT_WS(' ', address, client_name)"));
            assertTrue(sql.contains("THEN '广东'"));
            assertTrue(sql.contains("THEN '江苏'"));
            assertTrue(sql.contains("ELSE '其他'"));
            assertTrue(sql.contains("GROUP BY province_name ORDER BY qty DESC"));
            ResultSet row = mock(ResultSet.class);
            when(row.getString(1)).thenReturn("广东");
            when(row.getLong(2)).thenReturn(2L);
            when(row.getBigDecimal(3)).thenReturn(new BigDecimal("30.00"));
            RowMapper<?> mapper = call.getArgument(1);
            return Collections.singletonList(mapper.mapRow(row, 0));
        });
        MesCacheManager cache = mock(MesCacheManager.class);
        when(cache.get(anyString(), anyString(), anyLong(), any(Supplier.class)))
                .thenAnswer(call -> ((Supplier<?>) call.getArgument(3)).get());
        List<Map<String, Object>> result = new ScreenRegionService(jdbc, cache).aggregate();
        assertEquals(1, result.size());
        assertEquals("广东", result.get(0).get("name"));
        assertEquals(2L, result.get(0).get("value"));
        assertEquals(new BigDecimal("30.00"), result.get(0).get("amount"));
    }
}
