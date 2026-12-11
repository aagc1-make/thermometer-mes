package com.ktg.mes.optimization.rmi;

import java.util.List;

import org.springframework.stereotype.Service;

import com.ktg.mes.optimization.dto.OrderSummary;
import com.ktg.mes.wm.domain.WmSalesOrder;
import com.ktg.mes.wm.service.IWmSalesOrderService;

/**
 * RMI 订单查询实现。
 *
 * <p>这里刻意不继承 UnicastRemoteObject，由 {@link RmiOrderExporter} 负责导出，
 * 避免 Spring 实例化时因 RemoteException 构造器导致启动失败。</p>
 */
@Service
public class OrderQueryRemoteImpl implements OrderQueryRemote
{
    private final IWmSalesOrderService wmSalesOrderService;

    public OrderQueryRemoteImpl(IWmSalesOrderService wmSalesOrderService)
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
