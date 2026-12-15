package com.ktg.mes.optimization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import com.ktg.mes.optimization.rmi.OrderQueryRemoteImpl;
import com.ktg.mes.optimization.ws.OrderWebServiceImpl;
import com.ktg.mes.wm.domain.WmSalesOrder;
import com.ktg.mes.wm.mapper.WmSalesOrderMapper;
import com.ktg.mes.wm.service.impl.WmSalesOrderServiceImpl;

class OrderCodeLookupTest
{
    @Test
    void bothEndpointsUseExactLookupAndIgnoreBlankCodes()
    {
        WmSalesOrderMapper mapper = mock(WmSalesOrderMapper.class);
        WmSalesOrderServiceImpl service = new WmSalesOrderServiceImpl();
        ReflectionTestUtils.setField(service, "wmSalesOrderMapper", mapper);
        OrderQueryRemoteImpl rmi = new OrderQueryRemoteImpl(service);
        OrderWebServiceImpl soap = new OrderWebServiceImpl(service);

        assertNull(rmi.queryByOrderCode(null));
        assertNull(soap.queryByOrderCode("  "));
        verifyNoInteractions(mapper);

        WmSalesOrder order = new WmSalesOrder();
        order.setOrderCode("SO-0012");
        when(mapper.checkOrderCodeUnique(any())).thenAnswer(invocation -> {
            WmSalesOrder query = invocation.getArgument(0);
            return order.getOrderCode().equals(query.getOrderCode()) ? order : null;
        });

        assertNull(rmi.queryByOrderCode("SO-001"));
        assertNull(soap.queryByOrderCode("SO-%"));
        assertEquals("SO-0012", rmi.queryByOrderCode(" SO-0012 ").getOrderCode());
        assertEquals("SO-0012", soap.queryByOrderCode(" SO-0012 ").getOrderCode());
        verify(mapper, never()).selectWmSalesOrderList(any());
    }
}
