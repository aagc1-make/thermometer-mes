package com.ktg.mes.optimization.ws;

import javax.jws.WebMethod;
import javax.jws.WebParam;
import javax.jws.WebService;

import com.ktg.mes.optimization.dto.OrderSummary;

/**
 * WebService 订单查询接口（课程：Web Service 服务化）。
 *
 * <p>使用 JAX-WS 标准注解，CXF 自动发布在 /ws/order?wsdl。</p>
 */
@WebService(targetNamespace = "http://ws.optimization.mes.ktg.com/", name = "OrderWebService")
public interface OrderWebService
{
    @WebMethod(operationName = "queryByOrderCode")
    OrderSummary queryByOrderCode(@WebParam(name = "orderCode") String orderCode);
}
