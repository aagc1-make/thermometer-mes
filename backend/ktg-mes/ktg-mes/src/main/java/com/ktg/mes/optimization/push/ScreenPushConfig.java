package com.ktg.mes.optimization.push;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * 大屏推送订阅容器配置（UI-02）。
 *
 * <p>把 {@link ScreenEventSubscriber} 注册到 Redis 频道 {@link ScreenEventPublisher#CHANNEL}，
 * 容器由 Spring 管理连接与重连。</p>
 */
@Configuration
public class ScreenPushConfig
{
    @Bean
    public RedisMessageListenerContainer screenEventContainer(RedisConnectionFactory connectionFactory,
            ScreenEventSubscriber subscriber)
    {
        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);
        container.addMessageListener(subscriber, new ChannelTopic(ScreenEventPublisher.CHANNEL));
        return container;
    }
}
