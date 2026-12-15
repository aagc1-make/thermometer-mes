package com.ktg.mes.optimization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.math.BigDecimal;
import java.net.ServerSocket;
import java.rmi.Naming;
import java.rmi.registry.LocateRegistry;
import java.rmi.registry.Registry;
import java.rmi.server.UnicastRemoteObject;

import org.junit.jupiter.api.Test;

import com.ktg.mes.optimization.dto.OrderSummary;
import com.ktg.mes.optimization.rmi.OrderQueryRemote;
import com.ktg.mes.optimization.rmi.OrderQueryRemoteImpl;
import com.ktg.mes.wm.domain.WmSalesOrder;
import com.ktg.mes.wm.service.IWmSalesOrderService;

class OrderRmiTest
{
    @Test
    void queryThroughRmi() throws Exception
    {
        IWmSalesOrderService salesOrderService = mock(IWmSalesOrderService.class);
        WmSalesOrder order = new WmSalesOrder();
        order.setOrderCode("SO-RMI-001");
        order.setClientName("RMI 测试客户");
        order.setStatus("CONFIRMED");
        order.setTotalAmount(new BigDecimal("120.50"));
        when(salesOrderService.selectWmSalesOrderByOrderCode(order.getOrderCode())).thenReturn(order);

        OrderQueryRemoteImpl implementation = new OrderQueryRemoteImpl(salesOrderService);
        int port = freePort();
        Registry registry = LocateRegistry.createRegistry(port);
        OrderQueryRemote stub = (OrderQueryRemote) UnicastRemoteObject.exportObject(implementation, 0);
        try
        {
            Naming.rebind("rmi://127.0.0.1:" + port + "/OrderQueryService", stub);
            OrderQueryRemote client = (OrderQueryRemote) Naming.lookup(
                    "rmi://127.0.0.1:" + port + "/OrderQueryService");
            OrderSummary result = client.queryByOrderCode("SO-RMI-001");
            assertNotNull(result);
            assertEquals("SO-RMI-001", result.getOrderCode());
            assertEquals("RMI 测试客户", result.getClientName());
            assertNull(client.queryByOrderCode("SO-RMI-00"));
        }
        finally
        {
            UnicastRemoteObject.unexportObject(implementation, true);
            UnicastRemoteObject.unexportObject(registry, true);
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
