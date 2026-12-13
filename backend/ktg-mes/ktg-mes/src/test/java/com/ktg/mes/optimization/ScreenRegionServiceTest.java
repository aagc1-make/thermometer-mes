package com.ktg.mes.optimization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;

import com.ktg.common.cache.MesCacheManager;
import com.ktg.mes.optimization.screen.ScreenRegionService;
import com.ktg.mes.wm.domain.WmSalesOrder;
import com.ktg.mes.wm.service.IWmSalesOrderService;

class ScreenRegionServiceTest
{
    @Test
    void aggregateByProvince()
    {
        IWmSalesOrderService salesOrderService = mock(IWmSalesOrderService.class);
        when(salesOrderService.selectWmSalesOrderList(any())).thenReturn(Arrays.asList(
                order("广东省深圳市南山区", "SO-R-001"),
                order("江苏省南京市", "SO-R-002"),
                order("", "SO-R-003")));

        // 缓存层直接执行 loader，单测聚焦区域聚合逻辑
        MesCacheManager cacheManager = mock(MesCacheManager.class);
        when(cacheManager.get(anyString(), anyString(), anyLong(), any(Supplier.class)))
                .thenAnswer(invocation -> ((Supplier<?>) invocation.getArgument(3)).get());

        List<Map<String, Object>> result = new ScreenRegionService(salesOrderService, cacheManager).aggregate();

        assertEquals(3, result.size());
        assertEquals("广东", result.get(0).get("name"));
        assertEquals(1, result.get(0).get("value"));
        assertEquals("江苏", result.get(1).get("name"));
        assertEquals("其他", result.get(2).get("name"));
    }

    private WmSalesOrder order(String address, String code)
    {
        WmSalesOrder order = new WmSalesOrder();
        order.setOrderCode(code);
        order.setAddress(address);
        order.setTotalAmount(new BigDecimal("10.00"));
        return order;
    }
}
