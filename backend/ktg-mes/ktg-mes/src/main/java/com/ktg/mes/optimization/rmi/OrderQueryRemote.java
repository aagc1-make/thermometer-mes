package com.ktg.mes.optimization.rmi;

import java.rmi.Remote;
import java.rmi.RemoteException;

import com.ktg.mes.optimization.dto.OrderSummary;

/**
 * RMI 远程订单查询接口（课程：Java RMI 远程对象访问）。
 */
public interface OrderQueryRemote extends Remote
{
    /**
     * 按订单编号查询订单摘要。
     */
    OrderSummary queryByOrderCode(String orderCode) throws RemoteException;
}
