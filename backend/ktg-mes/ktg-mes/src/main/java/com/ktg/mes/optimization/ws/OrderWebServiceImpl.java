package com.ktg.mes.optimization.ws;

import java.util.List;

import javax.jws.WebService;

import org.springframework.stereotype.Service;

import com.ktg.mes.optimization.dto.OrderSummary;
import com.ktg.mes.wm.domain.WmSalesOrder;
import com.ktg.mes.wm.service.IWmSalesOrderService;

/**
 * WebService 订单查询实现。
 */
@Service
@WebService(
        serviceName = "order",
        portName = "OrderPort",
        targetNamespace = "http://ws.optimization.mes.ktg.com/",
        endpointInterface = "com.ktg.mes.optimization.ws.OrderWebService")
public class OrderWebServiceImpl implements OrderWebService
{
    private final IWmSalesOrderService wmSalesOrderService;

    public OrderWebServiceImpl(IWmSalesOrderService wmSalesOrderService)
    {
        this.wmSalesOrderService = wmSalesOrderService;
    }

    @Override
    public OrderSummary queryByOrderCode(String orderCode)
    {
        if (orderCode == null || orderCode.trim().isEmpty())
        {
            return null;
        }
        WmSalesOrder query = new WmSalesOrder();
        query.setOrderCode(orderCode.trim());
        List<WmSalesOrder> list = wmSalesOrderService.selectWmSalesOrderList(query);
        if (list == null || list.isEmpty())
        {
            return null;
        }
        return OrderSummary.from(list.get(0));
    }
}
