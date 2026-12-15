package com.ktg.mes.optimization.mq;

import java.util.Date;
import java.util.List;

import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.ktg.mes.optimization.mq.mapper.MqOutboxMapper;

import lombok.extern.slf4j.Slf4j;

/**
 * Outbox 定时投递器（MQ-03）。
 *
 * <p>RabbitMQ 断网时投递失败只更新本地消息表的重试时间；
 * 恢复后下一轮扫描自动补发，业务侧无需感知。</p>
 */
@Slf4j
@Component
public class MqOutboxPublisher
{
    @Value("#{environment.getProperty('mes.mq.enabled', T(Boolean), false)}")
    private boolean mqEnabled;
    @Autowired
    private MqOutboxMapper outboxMapper;

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Autowired
    private MqOutboxService outboxService;

    @Scheduled(fixedDelay = 2000)
    public void scheduledPublish()
    {
        if (!mqEnabled)
        {
            return;
        }
        try
        {
            int sent = publishPending();
            if (sent > 0)
            {
                log.info("[mq] Outbox 本轮补发 {} 条", sent);
            }
        }
        catch (Exception e)
        {
            log.warn("[mq] Outbox 扫描异常：{}", e.getMessage());
        }
    }

    /**
     * 立即投递一轮，返回成功条数（供演示接口手工触发）。
     */
    public int publishPending()
    {
        if (!mqEnabled)
        {
            return 0;
        }
        List<MqOutbox> pending = outboxMapper.selectPending(20);
        int sent = 0;
        for (MqOutbox outbox : pending)
        {
            try
            {
                rabbitTemplate.convertAndSend(outbox.getExchange(), outbox.getRoutingKey(), outbox.getPayload());
                outboxMapper.markSent(outbox.getId());
                sent++;
            }
            catch (Exception e)
            {
                int retry = outbox.getRetryCount() == null ? 0 : outbox.getRetryCount();
                long delaySeconds = Math.min(30L, 1L << Math.min(retry + 1, 5));
                outboxMapper.markFailed(outbox.getId(), new Date(System.currentTimeMillis() + delaySeconds * 1000L),
                        truncate(e.getMessage()));
                outboxService.markStatus(outbox.getMessageId(), "RETRY_WAIT",
                        "投递失败，" + delaySeconds + " 秒后重试：" + truncate(e.getMessage()));
                log.warn("[mq] 投递失败 {}：{}", outbox.getMessageId(), e.getMessage());
            }
        }
        return sent;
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
