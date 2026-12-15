package com.ktg.mes.optimization.mq;

import java.time.Duration;

import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ktg.common.utils.StringUtils;
import com.ktg.mes.optimization.graph.GraphIncrementalSyncService;
import com.ktg.mes.optimization.mq.mapper.MqConsumeLogMapper;
import com.ktg.mes.wm.service.IWmSalesOrderService;

import lombok.extern.slf4j.Slf4j;

/**
 * 订单确认消费者（MQ-01 / MQ-02）。
 *
 * <p>幂等：Redis SETNX 占位 + 消费日志唯一键兜底；
 * 失败重试 3 次后由容器 reject，经 DLX 进入死信队列供人工补偿。</p>
 */
@Slf4j
@Component
public class OrderConfirmConsumer
{
    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private IWmSalesOrderService wmSalesOrderService;

    @Autowired
    private MqConsumeLogMapper consumeLogMapper;

    @Autowired
    private MqOutboxService outboxService;

    @Autowired
    private GraphIncrementalSyncService graphIncrementalSyncService;

    @RabbitListener(queues = MqConstants.ORDER_QUEUE, containerFactory = "mesListenerContainerFactory",
            autoStartup = "#{environment.getProperty('mes.mq.enabled', T(Boolean), false)}")
    public void onMessage(String body)
    {
        MqMessage message;
        try
        {
            message = objectMapper.readValue(body, MqMessage.class);
        }
        catch (Exception e)
        {
            // 消息体无法解析，重试没有意义，直接进死信
            throw new AmqpRejectAndDontRequeueException("订单消息格式错误", e);
        }

        String messageId = message.getMessageId();
        String idempotentKey = MqConstants.IDEMPOTENT_KEY_PREFIX + messageId;
        Boolean acquired = redisTemplate.opsForValue().setIfAbsent(idempotentKey, "1", Duration.ofSeconds(120));
        if (!Boolean.TRUE.equals(acquired))
        {
            MqConsumeLog existing = consumeLogMapper.selectByMessageId(messageId);
            if (existing != null && "DONE".equals(existing.getStatus()))
            {
                log.info("[mq] 重复消息已消费，跳过：{}", messageId);
                return;
            }
            // 另一线程正在处理，触发重试等待其完成
            throw new IllegalStateException("消息正在处理中：" + messageId);
        }

        try
        {
            if (Boolean.TRUE.equals(message.getSimulateFailure())
                    && "1".equals(redisTemplate.opsForValue().get(MqConstants.DEMO_FAIL_KEY)))
            {
                throw new IllegalStateException("演示死信：模拟下游处理失败");
            }
            consumeLogMapper.insertIgnore(messageId, MqConstants.ORDER_QUEUE, "RUNNING", "消费者开始处理");
            outboxService.markStatus(messageId, "RUNNING", "正在生成工单/质检/发货通知");

            String operator = StringUtils.isNotEmpty(message.getOperator()) ? message.getOperator() : "mq";
            wmSalesOrderService.confirmOrder(message.getOrderId(), operator);
            // GRAPH-02：Outbox 事件驱动图谱增量同步，入队失败不影响 MQ 主链路
            graphIncrementalSyncService.publishOrderById(message.getOrderId());

            consumeLogMapper.updateStatus(messageId, "DONE", "订单确认与下游单据生成完成");
            outboxService.markStatus(messageId, "DONE", "订单 " + message.getOrderId() + " 异步确认完成");
            log.info("[mq] 订单异步确认完成：messageId={}, orderId={}", messageId, message.getOrderId());
        }
        catch (Exception e)
        {
            redisTemplate.delete(idempotentKey);
            consumeLogMapper.updateStatus(messageId, "FAILED", truncate(e.getMessage()));
            outboxService.markStatus(messageId, "FAILED", truncate(e.getMessage()));
            throw e;
        }
    }

    private static String truncate(String value)
    {
        if (value == null)
        {
            return null;
        }
        return value.length() > 480 ? value.substring(0, 480) : value;
    }
}
