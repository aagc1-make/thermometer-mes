package com.ktg.mes.optimization.ws;

import javax.jws.WebService;

import org.springframework.stereotype.Service;

import com.ktg.mes.optimization.dto.OrderSummary;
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
        return OrderSummary.from(wmSalesOrderService.selectWmSalesOrderByOrderCode(orderCode));
    }
}
