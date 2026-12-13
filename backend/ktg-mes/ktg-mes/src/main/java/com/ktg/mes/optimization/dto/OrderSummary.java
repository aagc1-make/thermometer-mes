package com.ktg.mes.optimization.dto;

import java.io.Serializable;
import java.math.BigDecimal;
import java.text.SimpleDateFormat;
import java.util.Date;

import javax.xml.bind.annotation.XmlAccessType;
import javax.xml.bind.annotation.XmlAccessorType;
import javax.xml.bind.annotation.XmlRootElement;

import com.ktg.mes.wm.domain.WmSalesOrder;

/**
 * 订单摘要 DTO。
 *
 * <p>同时用于 RMI 序列化与 JAX-WS/JAXB 序列化，字段保持简单类型，
 * 避免把 WmSalesOrder 的完整对象图（订单行、分页参数等）暴露给远程客户端。</p>
 */
@XmlRootElement(name = "orderSummary")
@XmlAccessorType(XmlAccessType.FIELD)
public class OrderSummary implements Serializable
{
    private static final long serialVersionUID = 1L;

    private String orderCode;
    private String orderName;
    private String clientName;
    private String status;
    private BigDecimal totalQuantity;
    private BigDecimal totalAmount;
    private String orderDate;

    public OrderSummary()
    {
    }

    public static OrderSummary from(WmSalesOrder order)
    {
        if (order == null)
        {
            return null;
        }
        OrderSummary summary = new OrderSummary();
        summary.setOrderCode(order.getOrderCode());
        summary.setOrderName(order.getOrderName());
        summary.setClientName(order.getClientName());
        summary.setStatus(order.getStatus());
        summary.setTotalQuantity(order.getTotalQuantity());
        summary.setTotalAmount(order.getTotalAmount());
        summary.setOrderDate(formatDate(order.getOrderDate()));
        return summary;
    }

    private static String formatDate(Date date)
    {
        return date == null ? null : new SimpleDateFormat("yyyy-MM-dd").format(date);
    }

    public String getOrderCode()
    {
        return orderCode;
    }

    public void setOrderCode(String orderCode)
    {
        this.orderCode = orderCode;
    }

    public String getOrderName()
    {
        return orderName;
    }

    public void setOrderName(String orderName)
    {
        this.orderName = orderName;
    }

    public String getClientName()
    {
        return clientName;
    }

    public void setClientName(String clientName)
    {
        this.clientName = clientName;
    }

    public String getStatus()
    {
        return status;
    }

    public void setStatus(String status)
    {
        this.status = status;
    }

    public BigDecimal getTotalQuantity()
    {
        return totalQuantity;
    }

    public void setTotalQuantity(BigDecimal totalQuantity)
    {
        this.totalQuantity = totalQuantity;
    }

    public BigDecimal getTotalAmount()
    {
        return totalAmount;
    }

    public void setTotalAmount(BigDecimal totalAmount)
    {
        this.totalAmount = totalAmount;
    }

    public String getOrderDate()
    {
        return orderDate;
    }

    public void setOrderDate(String orderDate)
    {
        this.orderDate = orderDate;
    }
}
