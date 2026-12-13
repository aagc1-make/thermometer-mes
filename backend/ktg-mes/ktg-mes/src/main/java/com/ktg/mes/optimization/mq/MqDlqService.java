package com.ktg.mes.optimization.mq;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.GetResponse;

import lombok.extern.slf4j.Slf4j;

/**
 * 死信队列查看与人工补偿（MQ-02）。
 */
@Slf4j
@Service
public class MqDlqService
{
    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Autowired
    private AmqpAdmin amqpAdmin;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    public Map<String, Object> info()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("queue", MqConstants.ORDER_DLQ);
        data.put("messageCount", messageCount());
        data.put("preview", peek(3));
        return data;
    }

    public int messageCount()
    {
        try
        {
            QueueInformation info = amqpAdmin.getQueueInfo(MqConstants.ORDER_DLQ);
            return info == null ? 0 : info.getMessageCount();
        }
        catch (Exception e)
        {
            log.warn("[mq] 查询死信队列失败：{}", e.getMessage());
            return -1;
        }
    }

    /**
     * 只读预览：取出后立即 requeue，不丢消息。
     */
    public List<String> peek(int max)
    {
        try
        {
            return rabbitTemplate.execute(channel -> {
                List<String> list = new ArrayList<>();
                while (list.size() < max)
                {
                    GetResponse response = channel.basicGet(MqConstants.ORDER_DLQ, false);
                    if (response == null)
                    {
                        break;
                    }
                    list.add(new String(response.getBody(), StandardCharsets.UTF_8));
                    channel.basicNack(response.getEnvelope().getDeliveryTag(), false, true);
                }
                return list;
            });
        }
        catch (Exception e)
        {
            log.warn("[mq] 预览死信失败：{}", e.getMessage());
            return new ArrayList<>();
        }
    }

    /**
     * 人工补偿：取出一条死信重新投递到业务交换机，并清除幂等占位。
     */
    public Map<String, Object> replayOne()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        String body;
        try
        {
            body = rabbitTemplate.execute(channel -> {
                GetResponse response = channel.basicGet(MqConstants.ORDER_DLQ, true);
                return response == null ? null : new String(response.getBody(), StandardCharsets.UTF_8);
            });
        }
        catch (Exception e)
        {
            data.put("replayed", false);
            data.put("message", "读取死信失败：" + e.getMessage());
            return data;
        }
        if (body == null)
        {
            data.put("replayed", false);
            data.put("message", "死信队列为空");
            return data;
        }

        try
        {
            MqMessage message = objectMapper.readValue(body, MqMessage.class);
            redisTemplate.delete(MqConstants.IDEMPOTENT_KEY_PREFIX + message.getMessageId());
            rabbitTemplate.convertAndSend(MqConstants.ORDER_EXCHANGE, MqConstants.ORDER_ROUTING_KEY, body);
            data.put("replayed", true);
            data.put("messageId", message.getMessageId());
            data.put("message", "已重新投递到 " + MqConstants.ORDER_EXCHANGE);
            return data;
        }
        catch (Exception e)
        {
            data.put("replayed", false);
            data.put("message", "重投失败：" + e.getMessage());
            return data;
        }
    }
}
