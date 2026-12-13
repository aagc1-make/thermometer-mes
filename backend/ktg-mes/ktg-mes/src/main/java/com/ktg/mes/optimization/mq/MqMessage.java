package com.ktg.mes.optimization.mq;

/**
 * 订单确认消息体（MQ-01）。
 */
public class MqMessage
{
    private String messageId;

    private Long orderId;

    private String operator;

    private Long createdAt;

    /** 演示死信时置为 true，消费者收到后主动抛异常 */
    private Boolean simulateFailure;

    public String getMessageId()
    {
        return messageId;
    }

    public void setMessageId(String messageId)
    {
        this.messageId = messageId;
    }

    public Long getOrderId()
    {
        return orderId;
    }

    public void setOrderId(Long orderId)
    {
        this.orderId = orderId;
    }

    public String getOperator()
    {
        return operator;
    }

    public void setOperator(String operator)
    {
        this.operator = operator;
    }

    public Long getCreatedAt()
    {
        return createdAt;
    }

    public void setCreatedAt(Long createdAt)
    {
        this.createdAt = createdAt;
    }

    public Boolean getSimulateFailure()
    {
        return simulateFailure;
    }

    public void setSimulateFailure(Boolean simulateFailure)
    {
        this.simulateFailure = simulateFailure;
    }
}
