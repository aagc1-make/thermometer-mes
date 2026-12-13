package com.ktg.mes.optimization.push;

import java.nio.charset.StandardCharsets;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

import com.ktg.mes.websocket.MesWebSocket;

/**
 * 大屏事件订阅者（UI-02）。
 *
 * <p>每个后端实例都订阅 {@link ScreenEventPublisher#CHANNEL}，
 * 收到事件后推送给本实例上的所有大屏 WebSocket 连接，实现“任意实例写库，所有大屏 2 秒内刷新”。</p>
 */
@Component
public class ScreenEventSubscriber implements MessageListener
{
    private static final Logger log = LoggerFactory.getLogger(ScreenEventSubscriber.class);

    @Override
    public void onMessage(Message message, byte[] pattern)
    {
        String json = new String(message.getBody(), StandardCharsets.UTF_8);
        int sessions = MesWebSocket.sessionCount();
        log.info("[screen-push] redis receive ts={} sessions={} payload={}", System.currentTimeMillis(), sessions, json);
        if (sessions > 0)
        {
            MesWebSocket.pushData(json);
            log.info("[screen-push] ws push done sessions={}", sessions);
        }
    }
}
