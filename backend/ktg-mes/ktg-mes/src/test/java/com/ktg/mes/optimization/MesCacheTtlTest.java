package com.ktg.mes.optimization;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.ObjectInputStream;
import java.io.ObjectOutputStream;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.data.redis.core.RedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import com.github.benmanes.caffeine.cache.Cache;
import com.ktg.common.cache.MesCacheManager;
import com.ktg.common.cache.MesCacheProperties;
import com.ktg.common.core.redis.RedisCache;
import net.spy.memcached.MemcachedClient;

/** 二级缓存回填一级时不能把短时大屏快照延长到固定的 60 秒。 */
class MesCacheTtlTest
{
    private static final String CACHE = "screen_summary";
    private static final String REDIS_KEY = "mes:cache:" + CACHE + ":all";
    private final MesCacheManager manager = new MesCacheManager();
    private final MesCacheProperties properties = new MesCacheProperties();
    private final RedisCache redis = mock(RedisCache.class);
    private Cache<String, ?> local;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void init()
    {
        properties.setTtlJitterRatio(0);
        properties.setMemcachedEnabled(false);
        redis.redisTemplate = mock(RedisTemplate.class);
        ReflectionTestUtils.setField(manager, "properties", properties);
        ReflectionTestUtils.setField(manager, "redisCache", redis);
        manager.init();
        local = (Cache<String, ?>) ReflectionTestUtils.getField(manager, "l1");
    }

    @AfterEach
    void destroy()
    {
        manager.destroy();
    }

    @Test
    void evictionBypassesRedisReadCooldown()
    {
        ReflectionTestUtils.setField(manager, "redisDownUntil", Long.MAX_VALUE);
        manager.evict(CACHE, "all");
        verify(redis).deleteObject(REDIS_KEY);
    }

    @Test
    void presenceLookupsParticipateInHitRate()
    {
        manager.put(CACHE, "all", "snapshot", 5);
        assertEquals("snapshot", manager.getIfPresent(CACHE, "all"));
        assertNull(manager.getIfPresent(CACHE, "absent"));
        assertEquals(2L, manager.stats().get("lookups"));
        assertEquals(1L, manager.stats().get("hits"));
    }

    @Test
    void broadcastDoesNotRepeatSharedRedisScan()
    {
        manager.clear(CACHE);
        manager.clearLocal(CACHE);
        verify(redis, times(1)).deleteByPrefix("mes:cache:" + CACHE + ":");
        verify(redis, never()).keys(anyString());
    }

    private long localExpiry()
    {
        Object entry = local.getIfPresent(CACHE + ":all");
        assertNotNull(entry);
        return (long) ReflectionTestUtils.getField(entry, "expireAt");
    }

    @Test
    void redisPromotionHonorsRemainingMillisecondsAndBusinessLimit()
    {
        when(redis.getCacheObject(REDIS_KEY)).thenReturn("snapshot");
        when(redis.redisTemplate.getExpire(REDIS_KEY, TimeUnit.MILLISECONDS)).thenReturn(1500L, 30000L);
        assertEquals("snapshot", manager.get(CACHE, "all", 5, () -> "db"));
        assertTrue(localExpiry() <= System.currentTimeMillis() + 1500L);
        local.invalidateAll();
        assertEquals("snapshot", manager.get(CACHE, "all", 5, () -> "db"));
        assertTrue(localExpiry() <= System.currentTimeMillis() + 5000L);
    }

    @Test
    void missingOrUnknownRedisExpiryDoesNotPopulateLocalCache()
    {
        when(redis.getCacheObject(REDIS_KEY)).thenReturn("snapshot");
        when(redis.redisTemplate.getExpire(REDIS_KEY, TimeUnit.MILLISECONDS)).thenReturn(-2L, -1L, 0L, null);
        for (int i = 0; i < 4; i++)
        {
            manager.get(CACHE, "all", 5, () -> "db");
            assertNull(local.getIfPresent(CACHE + ":all"));
        }
    }

    private MemcachedClient useMemcached()
    {
        properties.setRedisEnabled(false);
        properties.setMemcachedEnabled(true);
        properties.setProvider("memcached");
        MemcachedClient client = mock(MemcachedClient.class);
        ReflectionTestUtils.setField(manager, "memcached", client);
        return client;
    }

    @Test
    void memcachedRoundTripPreservesOriginalDeadline() throws Exception
    {
        MemcachedClient client = useMemcached();
        manager.put(CACHE, "all", "snapshot", 5);
        ArgumentCaptor<Object> captured = ArgumentCaptor.forClass(Object.class);
        verify(client).set(anyString(), eq(5), captured.capture());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ObjectOutputStream output = new ObjectOutputStream(bytes))
        {
            output.writeObject(captured.getValue());
        }
        Object remote;
        try (ObjectInputStream input = new ObjectInputStream(new ByteArrayInputStream(bytes.toByteArray())))
        {
            remote = input.readObject();
        }
        long deadline = (long) ReflectionTestUtils.getField(remote, "expireAt");
        local.invalidateAll();
        when(client.get(anyString())).thenReturn(remote);
        assertEquals("snapshot", manager.get(CACHE, "all", 5, () -> "db"));
        assertTrue(localExpiry() <= deadline);

        local.invalidateAll();
        ReflectionTestUtils.setField(remote, "expireAt", System.currentTimeMillis() - 1);
        assertEquals("db", manager.get(CACHE, "all", 5, () -> "db"));
    }

    @Test
    void legacyMemcachedValuesAreReadableWithoutInventingAnExpiry()
    {
        MemcachedClient client = useMemcached();
        when(client.get(anyString())).thenReturn("old-format");
        assertEquals("old-format", manager.get(CACHE, "all", 5, () -> "db"));
        assertNull(local.getIfPresent(CACHE + ":all"));
    }
}
