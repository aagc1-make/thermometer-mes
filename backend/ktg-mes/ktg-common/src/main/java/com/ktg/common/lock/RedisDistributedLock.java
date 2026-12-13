package com.ktg.common.lock;

import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

/**
 * 基于 Redis SETNX 的分布式锁（LB-05）。
 *
 * <p>多实例部署时定时任务需要“三台机器同时跑、只执行一次”：
 * 用 {@code SET key token NX PX ttl} 抢占锁，释放时用 Lua 比对 token 再删除，
 * 避免误删其他实例续期后的锁。</p>
 *
 * @author ktg
 */
@Component
public class RedisDistributedLock
{
    /** 比对 token 后删除，保证只释放自己的锁 */
    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT = new DefaultRedisScript<>(
            "if redis.call('get', KEYS[1]) == ARGV[1] then return redis.call('del', KEYS[1]) else return 0 end",
            Long.class);

    @Autowired(required = false)
    private StringRedisTemplate stringRedisTemplate;

    /**
     * 尝试加锁。
     *
     * @param key       锁键
     * @param ttlMillis 锁自动过期时间（毫秒），防止实例崩溃后死锁
     * @return 加锁成功返回持有凭证 token；失败返回 null
     */
    public String tryLock(String key, long ttlMillis)
    {
        if (stringRedisTemplate == null)
        {
            return null;
        }
        String token = UUID.randomUUID().toString();
        Boolean success = stringRedisTemplate.opsForValue()
                .setIfAbsent(key, token, ttlMillis, TimeUnit.MILLISECONDS);
        return Boolean.TRUE.equals(success) ? token : null;
    }

    /**
     * 释放锁：仅当锁仍由本实例持有时删除。
     */
    public boolean unlock(String key, String token)
    {
        if (stringRedisTemplate == null || token == null)
        {
            return false;
        }
        Long result = stringRedisTemplate.execute(UNLOCK_SCRIPT, Collections.singletonList(key), token);
        return result != null && result > 0L;
    }
}
