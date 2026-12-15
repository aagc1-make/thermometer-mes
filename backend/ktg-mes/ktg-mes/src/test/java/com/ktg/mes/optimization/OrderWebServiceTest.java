package com.ktg.mes.optimization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.ServerSocket;

import javax.xml.ws.Endpoint;

import org.apache.cxf.jaxws.JaxWsProxyFactoryBean;
import org.junit.jupiter.api.Test;

import com.ktg.mes.optimization.dto.OrderSummary;
import com.ktg.mes.optimization.ws.OrderWebService;
import com.ktg.mes.optimization.ws.OrderWebServiceImpl;
import com.ktg.mes.wm.domain.WmSalesOrder;
import com.ktg.mes.wm.service.IWmSalesOrderService;

class OrderWebServiceTest
{
    @Test
    void publishAndCallWebService() throws Exception
    {
        IWmSalesOrderService salesOrderService = mock(IWmSalesOrderService.class);
        WmSalesOrder order = new WmSalesOrder();
        order.setOrderCode("SO-WS-001");
        order.setClientName("WebService 测试客户");
        order.setStatus("CONFIRMED");
        order.setTotalAmount(new BigDecimal("88.00"));
        when(salesOrderService.selectWmSalesOrderByOrderCode(order.getOrderCode())).thenReturn(order);

        OrderWebServiceImpl implementation = new OrderWebServiceImpl(salesOrderService);
        int port = freePort();
        String address = "http://127.0.0.1:" + port + "/ws/order";
        Endpoint endpoint = Endpoint.publish(address, implementation);
        try
        {
            JaxWsProxyFactoryBean factory = new JaxWsProxyFactoryBean();
            factory.setAddress(address);
            factory.setServiceClass(OrderWebService.class);
            OrderWebService client = (OrderWebService) factory.create();
            OrderSummary result = client.queryByOrderCode("SO-WS-001");
            assertNotNull(result);
            assertEquals("SO-WS-001", result.getOrderCode());
            assertEquals("WebService 测试客户", result.getClientName());
            assertNull(client.queryByOrderCode("SO-WS-00"));
        }
        finally
        {
            endpoint.stop();
        }
    }

    private int freePort() throws IOException
    {
        try (ServerSocket socket = new ServerSocket(0))
        {
            return socket.getLocalPort();
        }
    }
}
