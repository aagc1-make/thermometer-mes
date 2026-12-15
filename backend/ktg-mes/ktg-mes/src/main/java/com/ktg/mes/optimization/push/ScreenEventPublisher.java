package com.ktg.mes.optimization.push;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ktg.mes.optimization.screen.ScreenSummaryService;

/**
 * 大屏业务事件发布器（UI-02）。
 *
 * <p>业务写操作成功后把事件投递到 Redis 频道 {@link #CHANNEL}，
 * 三个实例各自订阅（见 {@link ScreenPushConfig}），收到后通过
 * {@link com.ktg.mes.websocket.MesWebSocket} 推送给本机大屏连接。</p>
 *
 * <p>发布失败只打 WARN，绝不阻断业务。</p>
 */
@Component
public class ScreenEventPublisher
{
    private static final Logger log = LoggerFactory.getLogger(ScreenEventPublisher.class);

    /** 大屏事件频道（Redis Pub/Sub） */
    public static final String CHANNEL = "mes:screen:event";

    private static final DateTimeFormatter FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    @Autowired
    private ScreenSummaryService screenSummaryService;

    /**
     * 发布大屏事件。
     *
     * @param type   业务类型，如 sales / machinery / workorder / feedback
     * @param action 动作，如 add / edit / execute / remove
     * @param data   附带数据（单据号、状态等），可为 null
     */
    public void publish(String type, String action, Map<String, Object> data)
    {
        boolean transactional = TransactionSynchronizationManager.isSynchronizationActive();
        if (transactional && "changed".equals(action))
        {
            // 同一事务可能包含多条库存明细。每个分区只注册一次失效及发布。
            for (TransactionSynchronization sync : TransactionSynchronizationManager.getSynchronizations())
            {
                if (sync instanceof PendingChange && type.equals(((PendingChange) sync).type))
                {
                    return;
                }
            }
        }
        // MQ 设备遥测只影响事件条，不会修改设备台账。
        if (!"device".equals(type))
        {
            try
            {
                screenSummaryService.invalidate(type);
            }
            catch (RuntimeException e)
            {
                log.warn("[screen-push] 缓存失效失败，继续推送 type={}：{}", type, e.getMessage());
            }
        }
        // 失效回调已先注册。事务回滚时不发消息，避免客户端读取未提交的数据。
        if (transactional)
        {
            TransactionSynchronizationManager.registerSynchronization(
                    new PendingChange(type, () -> send(type, action, data)));
            return;
        }
        send(type, action, data);
    }

    private static class PendingChange implements TransactionSynchronization
    {
        private final String type;
        private final Runnable send;

        PendingChange(String type, Runnable send)
        {
            this.type = type;
            this.send = send;
        }

        @Override
        public void afterCommit()
        {
            send.run();
        }
    }

    private void send(String type, String action, Map<String, Object> data)
    {
        try
        {
            long ts = System.currentTimeMillis();
            Map<String, Object> event = new LinkedHashMap<>();
            event.put("type", type);
            event.put("action", action);
            event.put("ts", ts);
            event.put("time", FMT.format(LocalDateTime.now()));
            event.put("data", data);

            String json = MAPPER.writeValueAsString(event);
            stringRedisTemplate.convertAndSend(CHANNEL, json);
            log.info("[screen-push] publish type={} action={} ts={} payload={}", type, action, ts, json);
        }
        catch (Exception e)
        {
            log.warn("[screen-push] 事件发布失败 type={} action={}：{}", type, action, e.getMessage());
        }
    }

    /**
     * 便捷方法：单个键值对数据。
     */
    public void publish(String type, String action, String key, Object value)
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put(key, value);
        publish(type, action, data);
    }
}
