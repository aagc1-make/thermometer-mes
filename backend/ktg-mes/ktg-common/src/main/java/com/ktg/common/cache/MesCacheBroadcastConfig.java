package com.ktg.common.cache;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * 多级缓存失效广播订阅容器（CACHE-04）。
 *
 * <p>可用 mes.cache.broadcast-enabled=false 关闭；关闭后多实例只依赖 Redis L2 的删除，
 * 各实例 L1 到期后才更新。</p>
 */
@Configuration
@ConditionalOnProperty(prefix = "mes.cache", name = "broadcast-enabled", havingValue = "true", matchIfMissing = true)
public class MesCacheBroadcastConfig
{
    @Bean
    public RedisMessageListenerContainer mesCacheEvictContainer(RedisConnectionFactory connectionFactory,
            MesCacheInvalidationSubscriber subscriber)
    {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(subscriber, new ChannelTopic(MesCacheManager.EVICT_CHANNEL));
        return container;
    }
}
