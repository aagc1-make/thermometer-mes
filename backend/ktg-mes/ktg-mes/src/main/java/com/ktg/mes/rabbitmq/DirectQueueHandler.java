package com.ktg.mes.rabbitmq;

import java.util.Map;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ktg.mes.optimization.push.ScreenEventPublisher;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 直连队列 处理器
 *
 * <p>MQ-04：设备事件从 RabbitMQ 进入后，交给 {@link ScreenEventPublisher}
 * 走 Redis Pub/Sub 广播到三个实例，再推给各自的大屏 WebSocket 连接。</p>
 *
 * @author raft
 */
@Slf4j
@Component
public class DirectQueueHandler {

    @Autowired
    private ScreenEventPublisher screenEventPublisher;

    @Autowired
    private ObjectMapper objectMapper;

    @RabbitListener(queues = "iot.original.mes",
            autoStartup = "#{environment.getProperty('mes.mq.enabled', T(Boolean), false)}")
    public void directHandlerRegister_origin(String message) {
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> data = objectMapper.readValue(message, Map.class);
            screenEventPublisher.publish("device", "mq", data);
        } catch (Exception e) {
            log.warn("[mq] 设备事件处理失败：{}", e.getMessage());
        }
    }
}
