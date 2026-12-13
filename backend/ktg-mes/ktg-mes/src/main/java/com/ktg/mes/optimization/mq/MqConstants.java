package com.ktg.mes.optimization.mq;

/**
 * MQ 相关常量（MQ-01 ~ MQ-04）。
 */
public final class MqConstants
{
    /** 订单确认业务交换机 */
    public static final String ORDER_EXCHANGE = "mes.order.exchange";

    /** 订单确认消费队列 */
    public static final String ORDER_QUEUE = "mes.order.confirm.queue";

    /** 订单确认路由键 */
    public static final String ORDER_ROUTING_KEY = "order.confirm";

    /** 订单死信交换机 */
    public static final String ORDER_DLX = "mes.order.dlx";

    /** 订单死信队列 */
    public static final String ORDER_DLQ = "mes.order.dlq";

    /** 订单死信路由键 */
    public static final String ORDER_DLQ_ROUTING_KEY = "order.dead";

    /** 设备事件交换机（沿用项目已声明的 amq.topic） */
    public static final String DEVICE_EXCHANGE = "amq.topic";

    /** 设备事件队列 */
    public static final String DEVICE_QUEUE = "iot.original.mes";

    /** 设备事件路由键 */
    public static final String DEVICE_ROUTING_KEY = "iot.origin";

    /** 订单任务状态缓存键前缀 */
    public static final String STATUS_KEY_PREFIX = "mes:mq:order:status:";

    /** 消费幂等锁前缀 */
    public static final String IDEMPOTENT_KEY_PREFIX = "mes:mq:idem:";

    /** 死信演示开关：存在该键时，模拟失败消息才会抛异常 */
    public static final String DEMO_FAIL_KEY = "mes:mq:demo:fail";

    private MqConstants()
    {
    }
}
