package com.ktg.mes.optimization.mq;

import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.ktg.mes.optimization.mq.mapper.MqConsumeLogMapper;
import com.ktg.mes.optimization.mq.mapper.MqOutboxMapper;

/**
 * MQ 可靠投递与状态查询（MQ-01 / MQ-02 / MQ-03）。
 *
 * <p>业务只写本地消息表（Outbox），由 {@link MqOutboxPublisher} 定时投递，
 * 保证“业务成功则消息最终一定发出”。</p>
 */
@Service
public class MqOutboxService
{
    @Autowired
    private MqOutboxMapper outboxMapper;

    @Autowired
    private MqConsumeLogMapper consumeLogMapper;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    /**
     * 提交订单异步确认消息：只落 Outbox，立即返回，接口耗时与下游无关。
     */
    public Map<String, Object> submitOrderConfirm(Long orderId, String operator)
    {
        MqMessage message = new MqMessage();
        message.setMessageId("ORDER-CONFIRM-" + orderId + "-" + System.currentTimeMillis());
        message.setOrderId(orderId);
        message.setOperator(operator);
        message.setCreatedAt(System.currentTimeMillis());

        MqOutbox outbox = new MqOutbox();
        outbox.setMessageId(message.getMessageId());
        outbox.setEventType("ORDER_CONFIRM");
        outbox.setExchange(MqConstants.ORDER_EXCHANGE);
        outbox.setRoutingKey(MqConstants.ORDER_ROUTING_KEY);
        outbox.setPayload(toJson(message));
        outbox.setStatus("NEW");
        outboxMapper.insert(outbox);

        markStatus(message.getMessageId(), "QUEUED", "消息已写入 Outbox，等待投递");

        Map<String, Object> data = new LinkedHashMap<>();
        data.put("messageId", message.getMessageId());
        data.put("orderId", orderId);
        data.put("status", "QUEUED");
        data.put("outboxId", outbox.getId());
        return data;
    }

    /**
     * 消息处理状态：优先读 Redis，未命中再查消费日志。
     */
    public Map<String, Object> status(String messageId)
    {
        String json = redisTemplate.opsForValue().get(MqConstants.STATUS_KEY_PREFIX + messageId);
        if (json != null)
        {
            try
            {
                @SuppressWarnings("unchecked")
                Map<String, Object> data = objectMapper.readValue(json, Map.class);
                return data;
            }
            catch (Exception ignore)
            {
                // 缓存内容异常时回落到数据库
            }
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("messageId", messageId);
        MqConsumeLog log = consumeLogMapper.selectByMessageId(messageId);
        if (log == null)
        {
            data.put("status", "UNKNOWN");
            data.put("message", "未找到该消息的处理记录");
        }
        else
        {
            data.put("status", log.getStatus());
            data.put("message", log.getDetail());
            data.put("updatedAt", log.getCreateTime());
        }
        return data;
    }

    public void markStatus(String messageId, String status, String message)
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("messageId", messageId);
        data.put("status", status);
        data.put("message", message);
        data.put("updatedAt", new Date());
        redisTemplate.opsForValue().set(MqConstants.STATUS_KEY_PREFIX + messageId, toJson(data));
    }

    public List<MqOutbox> recent(int limit)
    {
        return outboxMapper.selectRecent(Math.max(1, Math.min(limit, 50)));
    }

    public MqOutbox findByMessageId(String messageId)
    {
        return outboxMapper.selectByMessageId(messageId);
    }

    public Map<String, Object> summary()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        Map<String, Object> outbox = new LinkedHashMap<>();
        outbox.put("total", outboxMapper.countAll());
        outbox.put("new", outboxMapper.countByStatus("NEW"));
        outbox.put("sent", outboxMapper.countByStatus("SENT"));
        outbox.put("failed", outboxMapper.countByStatus("FAILED"));
        data.put("outbox", outbox);

        Map<String, Object> consume = new LinkedHashMap<>();
        consume.put("total", consumeLogMapper.countAll());
        consume.put("running", consumeLogMapper.countByStatus("RUNNING"));
        consume.put("done", consumeLogMapper.countByStatus("DONE"));
        consume.put("failed", consumeLogMapper.countByStatus("FAILED"));
        data.put("consume", consume);
        return data;
    }

    public int retryFailed()
    {
        return outboxMapper.resetAllFailed();
    }

    private String toJson(Object value)
    {
        try
        {
            return objectMapper.writeValueAsString(value);
        }
        catch (JsonProcessingException e)
        {
            throw new IllegalStateException("消息序列化失败", e);
        }
    }
}
