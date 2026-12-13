package com.ktg.common.cache;

import java.nio.charset.StandardCharsets;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 多实例缓存失效广播订阅者（CACHE-04）。
 *
 * <p>实例 A 修改数据后删除 L1/L2 并广播，实例 B/C 收到消息后清理各自的 Caffeine L1，
 * 保证三台机器在 100ms 级别内看不到旧值。</p>
 */
@Component
public class MesCacheInvalidationSubscriber implements MessageListener
{
    private static final Logger log = LoggerFactory.getLogger(MesCacheInvalidationSubscriber.class);

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @Autowired
    private MesCacheManager mesCacheManager;

    @Override
    public void onMessage(Message message, byte[] pattern)
    {
        try
        {
            String body = new String(message.getBody(), StandardCharsets.UTF_8);
            JsonNode node = MAPPER.readTree(body);
            if (mesCacheManager.getInstanceId().equals(node.path("origin").asText("")))
            {
                // 自己发出的广播，本地已经删过，直接忽略
                return;
            }
            String cacheName = node.path("cache").asText("");
            if (cacheName.isEmpty())
            {
                return;
            }
            boolean clearAll = node.path("clear").asBoolean(false);
            long begin = System.nanoTime();
            if (clearAll)
            {
                mesCacheManager.clearLocal(cacheName);
            }
            else
            {
                mesCacheManager.evictLocal(cacheName, node.path("key").asText(""));
            }
            log.info("[cache] 收到失效广播 cache={} key={} clear={} origin={} cost={}ms",
                    cacheName, node.path("key").asText("*"), clearAll, node.path("origin").asText(""),
                    (System.nanoTime() - begin) / 1_000_000);
        }
        catch (Exception e)
        {
            log.warn("[cache] 处理失效广播失败：{}", e.getMessage());
        }
    }
}
