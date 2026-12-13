package com.ktg.common.cache;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * 多级缓存配置（CACHE-00 / CACHE-01）。
 *
 * <pre>
 * mes:
 *   cache:
 *     enabled: true                 # 总开关，关闭后所有查询直连数据库
 *     l1-max-size: 5000             # Caffeine 本地缓存最大条目数
 *     redis-enabled: true           # L2 是否使用 Redis
 *     memcached-enabled: true       # L2 是否使用 Memcached（CACHE-00）
 *     memcached-servers: 127.0.0.1:11211
 *     memcached-op-timeout-ms: 300  # 单次操作超时，超时即判定不可用并降级
 *     double-delete-delay-ms: 500   # 双删补偿延迟（CACHE-03）
 * </pre>
 *
 * @author ktg
 */
@Component
@ConfigurationProperties(prefix = "mes.cache")
public class MesCacheProperties
{
    /** 缓存总开关：关闭后业务直接回源数据库 */
    private boolean enabled = true;

    /** Caffeine 本地缓存最大条目数 */
    private long l1MaxSize = 5000;

    /** L2 是否启用 Redis */
    private boolean redisEnabled = true;

    /** L2 是否启用 Memcached */
    private boolean memcachedEnabled = true;

    /** Memcached 地址，多个用逗号分隔 */
    private String memcachedServers = "127.0.0.1:11211";

    /** Memcached 单次操作超时（毫秒），超过即判定不可用并触发降级 */
    private int memcachedOpTimeoutMs = 300;

    /** 底层存储不可用后的冷却时间（毫秒），冷却期内直接跳过该层 */
    private long providerRetryMs = 30000L;

    /** 双删补偿延迟（毫秒），事务提交后第二次删除的等待时间（CACHE-03） */
    private long doubleDeleteDelayMs = 500L;

    /** 默认 L2 提供者：redis / memcached，切换后业务无感知（CACHE-05 可插拔） */
    private String provider = "redis";

    /** 空值缓存时间（秒），防止缓存穿透（CACHE-02） */
    private long nullTtlSeconds = 60L;

    /** TTL 随机抖动比例（0.1 表示 ±10%），防止缓存雪崩（CACHE-02） */
    private double ttlJitterRatio = 0.1D;

    /** 缓存击穿保护：同一键并发回源只放行一个请求（CACHE-02） */
    private boolean singleFlightEnabled = true;

    /** 多实例 L1 失效广播开关（CACHE-04） */
    private boolean broadcastEnabled = true;

    public String getProvider()
    {
        return provider;
    }

    public void setProvider(String provider)
    {
        this.provider = provider;
    }

    public long getNullTtlSeconds()
    {
        return nullTtlSeconds;
    }

    public void setNullTtlSeconds(long nullTtlSeconds)
    {
        this.nullTtlSeconds = nullTtlSeconds;
    }

    public double getTtlJitterRatio()
    {
        return ttlJitterRatio;
    }

    public void setTtlJitterRatio(double ttlJitterRatio)
    {
        this.ttlJitterRatio = ttlJitterRatio;
    }

    public boolean isSingleFlightEnabled()
    {
        return singleFlightEnabled;
    }

    public void setSingleFlightEnabled(boolean singleFlightEnabled)
    {
        this.singleFlightEnabled = singleFlightEnabled;
    }

    public boolean isBroadcastEnabled()
    {
        return broadcastEnabled;
    }

    public void setBroadcastEnabled(boolean broadcastEnabled)
    {
        this.broadcastEnabled = broadcastEnabled;
    }

    public boolean isEnabled()
    {
        return enabled;
    }

    public void setEnabled(boolean enabled)
    {
        this.enabled = enabled;
    }

    public long getL1MaxSize()
    {
        return l1MaxSize;
    }

    public void setL1MaxSize(long l1MaxSize)
    {
        this.l1MaxSize = l1MaxSize;
    }

    public boolean isRedisEnabled()
    {
        return redisEnabled;
    }

    public void setRedisEnabled(boolean redisEnabled)
    {
        this.redisEnabled = redisEnabled;
    }

    public boolean isMemcachedEnabled()
    {
        return memcachedEnabled;
    }

    public void setMemcachedEnabled(boolean memcachedEnabled)
    {
        this.memcachedEnabled = memcachedEnabled;
    }

    public String getMemcachedServers()
    {
        return memcachedServers;
    }

    public void setMemcachedServers(String memcachedServers)
    {
        this.memcachedServers = memcachedServers;
    }

    public int getMemcachedOpTimeoutMs()
    {
        return memcachedOpTimeoutMs;
    }

    public void setMemcachedOpTimeoutMs(int memcachedOpTimeoutMs)
    {
        this.memcachedOpTimeoutMs = memcachedOpTimeoutMs;
    }

    public long getProviderRetryMs()
    {
        return providerRetryMs;
    }

    public void setProviderRetryMs(long providerRetryMs)
    {
        this.providerRetryMs = providerRetryMs;
    }

    public long getDoubleDeleteDelayMs()
    {
        return doubleDeleteDelayMs;
    }

    public void setDoubleDeleteDelayMs(long doubleDeleteDelayMs)
    {
        this.doubleDeleteDelayMs = doubleDeleteDelayMs;
    }
}
