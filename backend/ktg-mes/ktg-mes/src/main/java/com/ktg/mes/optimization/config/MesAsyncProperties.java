package com.ktg.mes.optimization.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 异步线程池配置项（课程：消息队列前置技术——多线程机制）。
 */
@ConfigurationProperties(prefix = "mes.async")
public class MesAsyncProperties
{
    /** 核心线程数 */
    private int corePoolSize = 4;

    /** 最大线程数 */
    private int maxPoolSize = 8;

    /** 队列容量 */
    private int queueCapacity = 100;

    /** 空闲线程存活秒数 */
    private int keepAliveSeconds = 60;

    public int getCorePoolSize()
    {
        return corePoolSize;
    }

    public void setCorePoolSize(int corePoolSize)
    {
        this.corePoolSize = corePoolSize;
    }

    public int getMaxPoolSize()
    {
        return maxPoolSize;
    }

    public void setMaxPoolSize(int maxPoolSize)
    {
        this.maxPoolSize = maxPoolSize;
    }

    public int getQueueCapacity()
    {
        return queueCapacity;
    }

    public void setQueueCapacity(int queueCapacity)
    {
        this.queueCapacity = queueCapacity;
    }

    public int getKeepAliveSeconds()
    {
        return keepAliveSeconds;
    }

    public void setKeepAliveSeconds(int keepAliveSeconds)
    {
        this.keepAliveSeconds = keepAliveSeconds;
    }
}
