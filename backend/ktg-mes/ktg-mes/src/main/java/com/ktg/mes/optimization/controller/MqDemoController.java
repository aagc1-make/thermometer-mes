package com.ktg.mes.optimization.controller;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ktg.common.core.domain.AjaxResult;
import com.ktg.common.utils.SecurityUtils;
import com.ktg.mes.optimization.mq.MqConstants;
import com.ktg.mes.optimization.mq.MqDlqService;
import com.ktg.mes.optimization.mq.MqMessage;
import com.ktg.mes.optimization.mq.MqOutboxPublisher;
import com.ktg.mes.optimization.mq.MqOutboxService;

import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;

/**
 * 消息队列演示接口（MQ-01 ~ MQ-04）。
 */
@Api(tags = "消息队列演示（异步链路/幂等/Outbox/设备事件）")
@RestController
@RequestMapping("/mes/optimization/mq")
@PreAuthorize("@ss.hasPermi('mes:wm:salesorder:list')")
public class MqDemoController
{
    @Value("#{environment.getProperty('mes.mq.enabled', T(Boolean), false)}")
    private boolean mqEnabled;

    @Autowired
    private MqOutboxService outboxService;

    @Autowired
    private MqOutboxPublisher outboxPublisher;

    @Autowired
    private MqDlqService dlqService;

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private Environment environment;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    /**
     * MQ 配置自检：确认开关与 Broker 地址是否生效
     */
    @ApiOperation("MQ 配置自检：开关与 Broker 地址")
    @GetMapping("/config")
    public AjaxResult config()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("mqEnabled", mqEnabled);
        data.put("env.MES_MQ_ENABLED", System.getenv("MES_MQ_ENABLED"));
        data.put("property.mes.mq.enabled", environment.getProperty("mes.mq.enabled"));
        data.put("property.MES_MQ_ENABLED", environment.getProperty("MES_MQ_ENABLED"));
        data.put("spring.rabbitmq.host", environment.getProperty("spring.rabbitmq.host"));
        return AjaxResult.success(data);
    }

    /**
     * MQ-01：订单确认异步化，接口只写 Outbox 后立即返回
     */
    @ApiOperation("订单确认异步化：写 Outbox 后立即返回，下游异步生成工单/质检/发货")
    @PostMapping("/order/{orderId}/confirm")
    public AjaxResult confirmAsync(@PathVariable("orderId") Long orderId)
    {
        if (!mqEnabled)
        {
            return AjaxResult.error("RabbitMQ 未启用（mes.mq.enabled=false）");
        }
        long start = System.currentTimeMillis();
        Map<String, Object> data = outboxService.submitOrderConfirm(orderId, SecurityUtils.getUsername());
        data.put("elapsedMs", System.currentTimeMillis() - start);
        return AjaxResult.success(data);
    }

    /**
     * MQ-01 / MQ-02：查看消息处理状态
     */
    @ApiOperation("查询消息处理状态（QUEUED/RUNNING/DONE/FAILED）")
    @GetMapping("/status/{messageId}")
    public AjaxResult status(@PathVariable("messageId") String messageId)
    {
        return AjaxResult.success(outboxService.status(messageId));
    }

    /**
     * MQ-03：Outbox 积压与消费统计
     */
    @ApiOperation("Outbox 积压与消费统计")
    @GetMapping("/outbox")
    public AjaxResult outbox(@RequestParam(value = "limit", defaultValue = "10") int limit)
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("summary", outboxService.summary());
        data.put("recent", outboxService.recent(limit));
        return AjaxResult.success(data);
    }

    /**
     * MQ-03：手工触发一轮补发（断网恢复后演示用）
     */
    @ApiOperation("手工触发 Outbox 补发一轮")
    @PostMapping("/outbox/retry")
    public AjaxResult outboxRetry()
    {
        if (!mqEnabled)
        {
            return AjaxResult.error("RabbitMQ 未启用（mes.mq.enabled=false）");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("resetFailed", outboxService.retryFailed());
        data.put("sent", outboxPublisher.publishPending());
        data.put("summary", outboxService.summary());
        return AjaxResult.success(data);
    }

    /**
     * MQ-02：死信队列查看
     */
    @ApiOperation("死信队列查看（数量 + 只读预览）")
    @GetMapping("/dlq")
    public AjaxResult dlq()
    {
        return AjaxResult.success(dlqService.info());
    }

    /**
     * MQ-02：死信人工补偿
     */
    @ApiOperation("死信人工补偿：取一条重新投递")
    @PostMapping("/dlq/replay")
    public AjaxResult dlqReplay()
    {
        if (!mqEnabled)
        {
            return AjaxResult.error("RabbitMQ 未启用（mes.mq.enabled=false）");
        }
        return AjaxResult.success(dlqService.replayOne());
    }

    /**
     * MQ-04：设备事件投递到 iot.original.mes，消费者推送 WebSocket 大屏
     */
    @ApiOperation("设备事件投递：经 RabbitMQ 推送到 WebSocket 大屏")
    @PostMapping("/device/event")
    public AjaxResult deviceEvent(@RequestParam(value = "deviceCode", defaultValue = "EQ-001") String deviceCode,
            @RequestParam(value = "status", defaultValue = "RUNNING") String status,
            @RequestParam(value = "temperature", defaultValue = "36.5") double temperature)
    {
        if (!mqEnabled)
        {
            return AjaxResult.error("RabbitMQ 未启用（mes.mq.enabled=false）");
        }
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("deviceCode", deviceCode);
        event.put("status", status);
        event.put("temperature", temperature);
        event.put("ts", System.currentTimeMillis());
        try
        {
            String body = objectMapper.writeValueAsString(event);
            rabbitTemplate.convertAndSend(MqConstants.DEVICE_EXCHANGE, MqConstants.DEVICE_ROUTING_KEY, body);
            return AjaxResult.success(event);
        }
        catch (Exception e)
        {
            return AjaxResult.error("设备事件投递失败：" + e.getMessage());
        }
    }

    /**
     * MQ-02：发送一条必然失败的消息，用于演示重试 3 次后进入死信队列
     */
    @ApiOperation("演示死信：发送必然失败的消息，重试 3 次后进入 DLQ")
    @PostMapping("/demo/fail")
    public AjaxResult demoFail(@RequestParam(value = "orderId", defaultValue = "5") Long orderId)
    {
        if (!mqEnabled)
        {
            return AjaxResult.error("RabbitMQ 未启用（mes.mq.enabled=false）");
        }
        // 打开失败开关：消费者期间收到该消息必定抛异常，3 次重试后进死信
        stringRedisTemplate.opsForValue().set(MqConstants.DEMO_FAIL_KEY, "1", java.time.Duration.ofMinutes(10));
        MqMessage message = new MqMessage();
        message.setMessageId("FAIL-DEMO-" + System.currentTimeMillis());
        message.setOrderId(orderId);
        message.setOperator("demo");
        message.setCreatedAt(System.currentTimeMillis());
        message.setSimulateFailure(Boolean.TRUE);
        try
        {
            rabbitTemplate.convertAndSend(MqConstants.ORDER_EXCHANGE, MqConstants.ORDER_ROUTING_KEY,
                    objectMapper.writeValueAsString(message));
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("messageId", message.getMessageId());
            data.put("hint", "消息将重试 3 次后进入 " + MqConstants.ORDER_DLQ + "；修复后调用 /demo/fail/recover 再 /dlq/replay 补偿");
            return AjaxResult.success(data);
        }
        catch (Exception e)
        {
            return AjaxResult.error("投递失败：" + e.getMessage());
        }
    }

    /**
     * MQ-02：模拟故障修复，允许死信重投后成功消费
     */
    @ApiOperation("模拟故障修复：关闭失败开关，配合 /dlq/replay 演示人工补偿成功")
    @PostMapping("/demo/fail/recover")
    public AjaxResult demoFailRecover()
    {
        stringRedisTemplate.delete(MqConstants.DEMO_FAIL_KEY);
        return AjaxResult.success("失败开关已关闭，可执行 /dlq/replay 补偿");
    }

    /**
     * MQ-02：重复投递同一条消息，用于验证幂等只落一条消费记录
     */
    @ApiOperation("重复投递同一条 Outbox 消息（验证幂等）")
    @PostMapping("/demo/duplicate/{messageId}")
    public AjaxResult duplicate(@PathVariable("messageId") String messageId)
    {
        if (!mqEnabled)
        {
            return AjaxResult.error("RabbitMQ 未启用（mes.mq.enabled=false）");
        }
        com.ktg.mes.optimization.mq.MqOutbox outbox = outboxService.findByMessageId(messageId);
        if (outbox == null)
        {
            return AjaxResult.error("Outbox 中不存在该消息：" + messageId);
        }
        try
        {
            rabbitTemplate.convertAndSend(outbox.getExchange(), outbox.getRoutingKey(), outbox.getPayload());
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("messageId", messageId);
            data.put("hint", "已按原报文重复投递，消费日志应仍只有一条");
            return AjaxResult.success(data);
        }
        catch (Exception e)
        {
            return AjaxResult.error("重复投递失败：" + e.getMessage());
        }
    }
}
