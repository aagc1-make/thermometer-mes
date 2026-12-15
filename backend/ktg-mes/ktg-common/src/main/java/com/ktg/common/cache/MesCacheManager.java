package com.ktg.common.cache;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Lazy;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.DigestUtils;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import com.ktg.common.core.redis.RedisCache;
import com.ktg.common.degrade.DegradeSwitch;

import net.spy.memcached.AddrUtil;
import net.spy.memcached.ConnectionFactoryBuilder;
import net.spy.memcached.MemcachedClient;

/**
 * MES 多级缓存管理器（CACHE-00 / CACHE-01）。
 *
 * <p>读取顺序：Caffeine(L1) → L2（Redis 或 Memcached）→ 业务加载器（回源数据库）。
 * 写入时反向回填，任意一层不可用时只打 WARN 并跳过该层，业务继续回源数据库，不抛异常。</p>
 *
 * <p>日志约定：命中打 {@code [cache] HIT ...}，回源打 {@code [cache] MISS ... -> 回源DB}，
 * 底层不可用打 {@code [cache] 降级 ...}，便于现场用 grep 取证。</p>
 *
 * @author ktg
 */
@Component
public class MesCacheManager
{
    private static final Logger log = LoggerFactory.getLogger(MesCacheManager.class);

    private static final String REDIS_PREFIX = "mes:cache:";

    /** 多实例 L1 失效广播频道（CACHE-04） */
    public static final String EVICT_CHANNEL = "mes:cache:evict";

    /** 空值占位符：用于缓存穿透防护，命中后直接返回 null 且不回源（CACHE-02） */
    private static final String NULL_MARKER = "###MES_CACHE_NULL###";

    /** L2 存储位置 */
    public enum L2
    {
        /** 二级缓存使用 Redis（CACHE-01 两级缓存） */
        REDIS,
        /** 二级缓存使用 Memcached（CACHE-00 课程指定缓存工具） */
        MEMCACHED
    }

    @Autowired
    private MesCacheProperties properties;

    @Autowired
    private RedisCache redisCache;

    /** L1 本地缓存 */
    private Cache<String, L1Entry> l1;

    /** Memcached 客户端 */
    private MemcachedClient memcached;

    /** Memcached 不可用截止时间（0 表示可用） */
    private volatile long memcachedDownUntil = 0L;

    /** Redis 不可用截止时间（0 表示可用） */
    private volatile long redisDownUntil = 0L;

    /** 按缓存名统计 */
    private final ConcurrentMap<String, CacheCounter> counters = new ConcurrentHashMap<>();

    /** 记录写入过 Memcached 的键，便于按缓存名批量失效 */
    private final ConcurrentMap<String, Set<String>> memcachedKeys = new ConcurrentHashMap<>();

    /** 热点键访问计数（CACHE-06 看板），最多跟踪 2000 个键，防止内存膨胀 */
    private final ConcurrentMap<String, LongAdder> keyAccess = new ConcurrentHashMap<>();

    private static final int HOT_KEY_MAX = 2000;

    /** 双删补偿线程（CACHE-03），守护线程，不阻塞应用退出 */
    private ScheduledExecutorService doubleDeleteScheduler;

    /** 当前实例标识，用于广播时忽略自身消息 */
    private final String instanceId = UUID.randomUUID().toString();

    /** 击穿保护：同一键只允许一个线程回源（CACHE-02） */
    private final ConcurrentMap<String, Object> loadLocks = new ConcurrentHashMap<>();

    /** 失效广播发布者（CACHE-04），Redis 不可用时不阻断业务 */
    @Autowired(required = false)
    @Lazy
    private StringRedisTemplate stringRedisTemplate;

    private static final ObjectMapper MAPPER = new ObjectMapper();

    @PostConstruct
    public void init()
    {
        final AtomicInteger seq = new AtomicInteger();
        doubleDeleteScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread thread = new Thread(r, "mes-cache-double-delete-" + seq.incrementAndGet());
            thread.setDaemon(true);
            return thread;
        });
        l1 = Caffeine.newBuilder()
                .maximumSize(properties.getL1MaxSize())
                .recordStats()
                .expireAfter(new Expiry<String, L1Entry>()
                {
                    @Override
                    public long expireAfterCreate(String key, L1Entry value, long currentTime)
                    {
                        return Math.max(0L, TimeUnit.MILLISECONDS.toNanos(value.expireAt - System.currentTimeMillis()));
                    }

                    @Override
                    public long expireAfterUpdate(String key, L1Entry value, long currentTime, long currentDuration)
                    {
                        return expireAfterCreate(key, value, currentTime);
                    }

                    @Override
                    public long expireAfterRead(String key, L1Entry value, long currentTime, long currentDuration)
                    {
                        return currentDuration;
                    }
                })
                .build();

        if (!cacheActive())
        {
            log.warn("[cache] mes.cache.enabled=false，多级缓存已关闭，所有查询直接回源数据库");
            return;
        }
        if (properties.isMemcachedEnabled())
        {
            initMemcached();
        }
        else
        {
            log.info("[cache] Memcached 层未启用（mes.cache.memcached-enabled=false）");
        }
        log.info("[cache] 多级缓存初始化完成：L1=Caffeine(maxSize={})，L2=Redis({}) + Memcached({})",
                properties.getL1MaxSize(),
                properties.isRedisEnabled() ? "on" : "off",
                properties.isMemcachedEnabled() ? properties.getMemcachedServers() : "off");
    }

    private void initMemcached()
    {
        try
        {
            ConnectionFactoryBuilder builder = new ConnectionFactoryBuilder();
            builder.setProtocol(ConnectionFactoryBuilder.Protocol.BINARY);
            builder.setOpTimeout(properties.getMemcachedOpTimeoutMs());
            memcached = new MemcachedClient(builder.build(), AddrUtil.getAddresses(properties.getMemcachedServers()));
            if (canReachMemcached())
            {
                log.info("[cache] Memcached 已连通：{}（opTimeout={}ms）", properties.getMemcachedServers(),
                        properties.getMemcachedOpTimeoutMs());
            }
            else
            {
                markMemcachedDown("启动时连通性探测失败");
            }
        }
        catch (Exception e)
        {
            markMemcachedDown("客户端初始化失败：" + e.getMessage());
        }
    }

    @PreDestroy
    public void destroy()
    {
        if (doubleDeleteScheduler != null)
        {
            doubleDeleteScheduler.shutdownNow();
        }
        if (memcached != null)
        {
            memcached.shutdown();
        }
    }

    /**
     * 读取缓存，未命中时回源（L2 由 mes.cache.provider 决定，默认 Redis）。
     */
    public <T> T get(String cacheName, String key, long ttlSeconds, Supplier<T> loader)
    {
        return get(cacheName, key, ttlSeconds, defaultL2(), loader);
    }

    /**
     * 读取缓存，未命中时回源并回填。
     *
     * <p>CACHE-02 防护：空结果缓存 {@link #NULL_MARKER} 防穿透；同键并发只放行一个回源防击穿；
     * 写入 TTL 加随机抖动防雪崩。</p>
     *
     * @param cacheName 缓存名（用于统计与批量失效）
     * @param key       业务键
     * @param ttlSeconds 存活时间（秒）
     * @param l2        二级缓存位置
     * @param loader    回源逻辑（数据库查询），返回 null 时按穿透防护缓存空值
     */
    public <T> T get(String cacheName, String key, long ttlSeconds, L2 l2, Supplier<T> loader)
    {
        if (!cacheActive())
        {
            return loader.get();
        }
        CacheCounter counter = counter(cacheName);
        counter.lookups.increment();
        String fullKey = cacheName + ":" + key;
        recordAccess(fullKey);

        Object value = getIfPresentInternal(cacheName, fullKey, counter, true, ttlSeconds);
        if (value != null)
        {
            return unwindNull(cacheName, key, value);
        }

        long begin = System.nanoTime();
        if (!properties.isSingleFlightEnabled())
        {
            return loadAndFill(cacheName, key, ttlSeconds, l2, loader, begin);
        }
        Object lock = loadLocks.computeIfAbsent(fullKey, k -> new Object());
        try
        {
            synchronized (lock)
            {
                // 双检：等锁期间可能已被其他线程回填（CACHE-02 击穿保护）
                Object cached = getIfPresentInternal(cacheName, fullKey, counter, false, ttlSeconds);
                if (cached != null)
                {
                    log.info("[cache] 击穿保护 cache={} key={} 复用并发回填结果", cacheName, key);
                    return unwindNull(cacheName, key, cached);
                }
                return loadAndFill(cacheName, key, ttlSeconds, l2, loader, begin);
            }
        }
        finally
        {
            loadLocks.remove(fullKey, lock);
        }
    }

    private <T> T loadAndFill(String cacheName, String key, long ttlSeconds, L2 l2, Supplier<T> loader, long begin)
    {
        counter(cacheName).dbLoads.increment();
        T loaded = loader.get();
        log.info("[cache] MISS cache={} key={} -> 回源DB cost={}ms", cacheName, key, costMillis(begin));
        if (loaded == null)
        {
            putNull(cacheName, key, l2);
        }
        else
        {
            put(cacheName, key, loaded, ttlSeconds, l2);
        }
        return loaded;
    }

    /** 空值占位符命中：返回 null 且不再回源（CACHE-02 穿透防护） */
    private <T> T unwindNull(String cacheName, String key, Object value)
    {
        if (isNullMarker(value))
        {
            log.info("[cache] NULL-HIT cache={} key={}（空值命中，不回源）", cacheName, key);
            return null;
        }
        return cast(value);
    }

    /**
     * 仅查缓存不回源（字典标签翻译等场景使用）。
     */
    public Object getIfPresent(String cacheName, String key)
    {
        if (!cacheActive())
        {
            return null;
        }
        recordAccess(cacheName + ":" + key);
        CacheCounter counter = counter(cacheName);
        counter.lookups.increment();
        Object value = getIfPresentInternal(cacheName, cacheName + ":" + key, counter, true, 60);
        return isNullMarker(value) ? null : value;
    }

    /** 记录一次键访问，供热点 Key 排行使用（CACHE-06） */
    private void recordAccess(String fullKey)
    {
        LongAdder adder = keyAccess.get(fullKey);
        if (adder == null)
        {
            if (keyAccess.size() >= HOT_KEY_MAX)
            {
                return;
            }
            keyAccess.putIfAbsent(fullKey, new LongAdder());
            adder = keyAccess.get(fullKey);
        }
        if (adder != null)
        {
            adder.increment();
        }
    }

    private Object getIfPresentInternal(String cacheName, String fullKey, CacheCounter counter, boolean infoLog, long ttlSeconds)
    {
        L1Entry entry = l1.getIfPresent(fullKey);
        if (entry != null && entry.expireAt > System.currentTimeMillis())
        {
            counter.l1Hits.increment();
            logHit(infoLog, "L1(Caffeine)", cacheName, fullKey);
            return entry.value;
        }

        long now = System.currentTimeMillis();
        long limit = now + TimeUnit.SECONDS.toMillis(ttlSeconds);
        Object value = getFromRedis(fullKey);
        if (value != null)
        {
            counter.redisHits.increment();
            try
            {
                // 不能让迟到的 L2 命中重新获得完整 TTL。余期未知时不提升到本机。
                Long remaining = redisCache.redisTemplate.getExpire(REDIS_PREFIX + fullKey, TimeUnit.MILLISECONDS);
                if (remaining != null && remaining > 0)
                {
                    promote(fullKey, value, Math.min(limit, now + remaining));
                }
            }
            catch (RuntimeException ex)
            {
                log.debug("[cache] 无法读取 Redis 余期，跳过 L1 回填", ex);
            }
            logHit(infoLog, "L2(Redis)", cacheName, fullKey);
            return value;
        }

        value = getFromMemcached(fullKey);
        if (value instanceof L1Entry)
        {
            L1Entry stored = (L1Entry) value;
            if (stored.expireAt <= System.currentTimeMillis())
            {
                return null;
            }
            value = stored.value;
            promote(fullKey, value, Math.min(limit, stored.expireAt));
        }
        // 兼容升级前没有过期时间的裸值，仅在本次读取使用。
        if (value != null)
        {
            counter.memcachedHits.increment();
            logHit(infoLog, "L2(Memcached)", cacheName, fullKey);
        }
        return value;
    }

    private void promote(String fullKey, Object value, long expireAt)
    {
        if (expireAt > System.currentTimeMillis())
        {
            l1.put(fullKey, new L1Entry(value, expireAt));
        }
    }

    private void logHit(boolean infoLog, String level, String cacheName, String fullKey)
    {
        if (infoLog)
        {
            log.info("[cache] HIT  {} cache={} key={}", level, cacheName, keyOf(fullKey));
        }
        else
        {
            log.debug("[cache] HIT  {} cache={} key={}", level, cacheName, keyOf(fullKey));
        }
    }

    /**
     * 只写缓存（L2 由 mes.cache.provider 决定）。
     */
    public void put(String cacheName, String key, Object value, long ttlSeconds)
    {
        put(cacheName, key, value, ttlSeconds, defaultL2());
    }

    /**
     * 只写缓存；value 为 null 时等价于失效该键。
     */
    public void put(String cacheName, String key, Object value, long ttlSeconds, L2 l2)
    {
        if (!cacheActive())
        {
            return;
        }
        if (value == null)
        {
            evict(cacheName, key);
            return;
        }
        String fullKey = cacheName + ":" + key;
        long effectiveTtl = jitter(ttlSeconds);
        putL1(fullKey, value, effectiveTtl);
        if (l2 == L2.MEMCACHED)
        {
            putMemcached(fullKey, value, effectiveTtl);
        }
        else
        {
            putRedis(fullKey, value, effectiveTtl);
        }
    }

    /**
     * 空结果也写缓存，避免同一个不存在的键反复穿透到数据库（CACHE-02）。
     */
    private void putNull(String cacheName, String key, L2 l2)
    {
        long ttl = jitter(properties.getNullTtlSeconds());
        String fullKey = cacheName + ":" + key;
        putL1(fullKey, NULL_MARKER, ttl);
        if (l2 == L2.MEMCACHED)
        {
            putMemcached(fullKey, NULL_MARKER, ttl);
        }
        else
        {
            putRedis(fullKey, NULL_MARKER, ttl);
        }
        log.info("[cache] 穿透防护 cache={} key={} 空值已缓存 {}s", cacheName, key, ttl);
    }

    private boolean isNullMarker(Object value)
    {
        return NULL_MARKER.equals(value);
    }

    /**
     * TTL 随机抖动（CACHE-02 雪崩防护）：同一批缓存不会在同一秒集体过期。
     */
    private long jitter(long ttlSeconds)
    {
        double ratio = properties.getTtlJitterRatio();
        if (ttlSeconds <= 0 || ratio <= 0)
        {
            return ttlSeconds;
        }
        double factor = 1 + ThreadLocalRandom.current().nextDouble(-ratio, ratio);
        return Math.max(1L, Math.round(ttlSeconds * factor));
    }

    /**
     * 缓存是否生效：配置开关与降级总闸同时为真（BASE-03）。
     */
    private boolean cacheActive()
    {
        return properties.isEnabled() && DegradeSwitch.isCacheEnabled();
    }

    /**
     * 默认 L2 提供者（CACHE-05）：mes.cache.provider=memcached 时切到 Memcached，业务代码无需改动。
     */
    public L2 defaultL2()
    {
        return "memcached".equalsIgnoreCase(properties.getProvider()) ? L2.MEMCACHED : L2.REDIS;
    }

    /**
     * 失效单个键（L1 与两层 L2 一起清理，并广播到其他实例，避免脏数据）。
     */
    public void evict(String cacheName, String key)
    {
        if (!cacheActive()) return;
        deleteRedis(cacheName + ":" + key);
        deleteMemcached(cacheName + ":" + key);
        evictLocal(cacheName, key);
        broadcast(cacheName, key, false);
    }

    /**
     * 按缓存名批量失效（本地 + 广播到其他实例）。
     */
    public void clear(String cacheName)
    {
        if (!cacheActive()) return;
        // 共享 Redis 仅由发起端扫描一次，广播接收端不再重复扫描或误删后续回填。
        if (properties.isRedisEnabled())
        {
            try
            {
                redisCache.deleteByPrefix(REDIS_PREFIX + cacheName + ":");
            }
            catch (RuntimeException ex)
            {
                log.warn("[cache] 清理 Redis 缓存失败 cache={}：{}", cacheName, ex.getMessage());
            }
        }
        clearLocal(cacheName);
        broadcast(cacheName, "*", true);
    }

    /**
     * 仅清理本机缓存（广播消息处理时调用，避免回环广播）。
     */
    public void evictLocal(String cacheName, String key)
    {
        if (!cacheActive())
        {
            return;
        }
        String fullKey = cacheName + ":" + key;
        l1.invalidate(fullKey);
    }

    /**
     * 仅批量清理本机缓存（广播消息处理时调用）。
     */
    public void clearLocal(String cacheName)
    {
        if (!cacheActive())
        {
            return;
        }
        String prefix = cacheName + ":";
        for (Iterator<String> it = l1.asMap().keySet().iterator(); it.hasNext();)
        {
            if (it.next().startsWith(prefix))
            {
                it.remove();
            }
        }
        // 每个实例只知道自己写过的 Memcached 键，订阅端仍须清理这部分。
        Set<String> tracked = memcachedKeys.get(cacheName);
        if (tracked != null)
        {
            for (String key : tracked)
            {
                deleteMemcached(key);
            }
        }
        log.info("[cache] 缓存已清理 cache={}", cacheName);
    }

    /**
     * 发布失效广播（CACHE-04）：其他实例收到后只清自己的 Caffeine L1，L2 已由发起方删除。
     */
    private void broadcast(String cacheName, String key, boolean clearAll)
    {
        if (!properties.isBroadcastEnabled() || stringRedisTemplate == null)
        {
            return;
        }
        try
        {
            Map<String, Object> message = new LinkedHashMap<>();
            message.put("cache", cacheName);
            message.put("key", key);
            message.put("clear", clearAll);
            message.put("origin", instanceId);
            stringRedisTemplate.convertAndSend(EVICT_CHANNEL, MAPPER.writeValueAsString(message));
            log.info("[cache] 失效广播 cache={} key={} clear={}", cacheName, key, clearAll);
        }
        catch (Exception e)
        {
            log.warn("[cache] 失效广播失败 cache={} key={}：{}", cacheName, key, e.getMessage());
        }
    }

    public String getInstanceId()
    {
        return instanceId;
    }

    // ==================== CACHE-03 双删一致性 ====================

    /**
     * 事务提交后对单个键执行双删（CACHE-03）：提交后立即删除 L1+L2，再延迟补偿删除一次。
     *
     * <p>延迟删除用于清理“先读后写”并发窗口内被其他请求回填的旧值；
     * 无事务上下文时（如自动提交）等价于立即双删。</p>
     *
     * @param cacheName 缓存名
     * @param key       业务键
     */
    public void evictAfterCommit(String cacheName, String key)
    {
        runAfterCommit(() -> doubleDelete(cacheName, key));
    }

    /**
     * 事务提交后按缓存名执行双删（CACHE-03），用于列表类缓存整体失效。
     *
     * @param cacheName 缓存名
     */
    public void clearAfterCommit(String cacheName)
    {
        runAfterCommit(() -> doubleClear(cacheName));
    }

    private void runAfterCommit(Runnable action)
    {
        if (!cacheActive())
        {
            return;
        }
        if (TransactionSynchronizationManager.isSynchronizationActive())
        {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization()
            {
                @Override
                public void afterCommit()
                {
                    action.run();
                }
            });
            return;
        }
        action.run();
    }

    private void doubleDelete(String cacheName, String key)
    {
        evict(cacheName, key);
        log.info("[cache] 双删 cache={} key={} 第1次（提交后立即删除 L1+L2）", cacheName, key);
        scheduleSecondDelete(cacheName, key, false);
    }

    private void doubleClear(String cacheName)
    {
        clear(cacheName);
        log.info("[cache] 双删 cache={} key=* 第1次（提交后立即清理 L1+L2）", cacheName);
        scheduleSecondDelete(cacheName, "*", true);
    }

    private void scheduleSecondDelete(String cacheName, String key, boolean clearAll)
    {
        long delay = properties.getDoubleDeleteDelayMs();
        if (doubleDeleteScheduler == null || delay <= 0)
        {
            return;
        }
        doubleDeleteScheduler.schedule(() -> {
            if (clearAll)
            {
                clear(cacheName);
            }
            else
            {
                evict(cacheName, key);
            }
            log.info("[cache] 双删 cache={} key={} 第2次（延迟 {}ms 补偿删除）", cacheName, key, delay);
        }, delay, TimeUnit.MILLISECONDS);
    }

    /**
     * 缓存运行状态与命中率，供 /mes/optimization/cache/stats 查询。
     */
    public Map<String, Object> stats()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("enabled", cacheActive());
        data.put("configEnabled", properties.isEnabled());
        data.put("provider", properties.getProvider());
        data.put("l1", mapOf(
                "type", "Caffeine",
                "size", l1 == null ? 0 : l1.estimatedSize(),
                "maxSize", properties.getL1MaxSize(),
                "hitRate", l1 == null ? 0D : round(l1.stats().hitRate())));
        data.put("l2", mapOf(
                "redis", properties.isRedisEnabled() ? (redisAvailable() ? "UP" : "DEGRADED") : "DISABLED",
                "memcached", properties.isMemcachedEnabled() ? (memcachedAvailable() ? "UP" : "DEGRADED") : "DISABLED",
                "memcachedServers", properties.getMemcachedServers()));

        Map<String, Object> cacheStats = new LinkedHashMap<>();
        long lookups = 0L;
        long hits = 0L;
        for (Map.Entry<String, CacheCounter> entry : counters.entrySet())
        {
            CacheCounter counter = entry.getValue();
            cacheStats.put(entry.getKey(), counter.toMap());
            lookups += counter.lookups.sum();
            hits += counter.l1Hits.sum() + counter.redisHits.sum() + counter.memcachedHits.sum();
        }
        data.put("caches", cacheStats);
        // CACHE-06：整体命中率、L1 键数量与热点 Key 排行
        data.put("hitRate", lookups == 0L ? 0D : round((double) hits / lookups));
        data.put("lookups", lookups);
        data.put("hits", hits);
        data.put("keyCount", l1 == null ? 0 : l1.estimatedSize());
        data.put("hotKeys", hotKeys(10));
        return data;
    }

    /** 热点 Key 排行（CACHE-06） */
    public List<Map<String, Object>> hotKeys(int topN)
    {
        List<Map<String, Object>> list = new ArrayList<>();
        keyAccess.entrySet().stream()
                .sorted((a, b) -> Long.compare(b.getValue().sum(), a.getValue().sum()))
                .limit(Math.max(1, topN))
                .forEach(entry -> {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("key", entry.getKey());
                    item.put("access", entry.getValue().sum());
                    list.add(item);
                });
        return list;
    }

    // ==================== L1 ====================

    private void putL1(String fullKey, Object value, long ttlSeconds)
    {
        if (ttlSeconds <= 0)
        {
            return;
        }
        l1.put(fullKey, new L1Entry(value, System.currentTimeMillis() + ttlSeconds * 1000L));
    }

    // ==================== Redis ====================

    private Object getFromRedis(String fullKey)
    {
        if (!properties.isRedisEnabled() || !redisAvailable())
        {
            return null;
        }
        try
        {
            return redisCache.getCacheObject(REDIS_PREFIX + fullKey);
        }
        catch (Exception e)
        {
            markRedisDown(e.getMessage());
            return null;
        }
    }

    private void putRedis(String fullKey, Object value, long ttlSeconds)
    {
        if (!properties.isRedisEnabled() || !redisAvailable())
        {
            return;
        }
        try
        {
            redisCache.setCacheObject(REDIS_PREFIX + fullKey, value, (int) ttlSeconds, TimeUnit.SECONDS);
        }
        catch (Exception e)
        {
            markRedisDown(e.getMessage());
        }
    }

    private void deleteRedis(String fullKey)
    {
        // 读降级期间仍尝试失效，防止恢复后读到旧值。
        if (!properties.isRedisEnabled())
        {
            return;
        }
        try
        {
            redisCache.deleteObject(REDIS_PREFIX + fullKey);
        }
        catch (Exception e)
        {
            markRedisDown(e.getMessage());
        }
    }

    private boolean redisAvailable()
    {
        return redisDownUntil == 0L || System.currentTimeMillis() >= redisDownUntil;
    }

    private void markRedisDown(String reason)
    {
        redisDownUntil = System.currentTimeMillis() + properties.getProviderRetryMs();
        log.warn("[cache] 降级：Redis 不可用（{}），{}ms 内跳过 L2-Redis，业务直接回源数据库",
                reason, properties.getProviderRetryMs());
    }

    // ==================== Memcached ====================

    private Object getFromMemcached(String fullKey)
    {
        if (!memcachedUsable())
        {
            return null;
        }
        long begin = System.nanoTime();
        try
        {
            Object value = memcached.get(memcachedKey(fullKey));
            long cost = costMillis(begin);
            if (cost > properties.getMemcachedOpTimeoutMs())
            {
                markMemcachedDown("读取耗时 " + cost + "ms 超过阈值");
                return null;
            }
            if (value == null && !canReachMemcached())
            {
                markMemcachedDown("连通性探测失败");
                return null;
            }
            return value;
        }
        catch (Exception e)
        {
            markMemcachedDown(e.getMessage());
            return null;
        }
    }

    private void putMemcached(String fullKey, Object value, long ttlSeconds)
    {
        if (!memcachedUsable())
        {
            return;
        }
        try
        {
            String key = memcachedKey(fullKey);
            // Memcached 的 get 不返回余期，随值保存原始截止时间。
            memcached.set(key, (int) ttlSeconds,
                    new L1Entry(value, System.currentTimeMillis() + TimeUnit.SECONDS.toMillis(ttlSeconds)));
            trackMemcachedKey(fullKey, key);
        }
        catch (Exception e)
        {
            markMemcachedDown(e.getMessage());
        }
    }

    private void deleteMemcached(String fullKey)
    {
        if (memcached == null || !properties.isMemcachedEnabled())
        {
            return;
        }
        try
        {
            memcached.delete(memcachedKey(fullKey));
        }
        catch (Exception e)
        {
            markMemcachedDown(e.getMessage());
        }
    }

    private boolean memcachedUsable()
    {
        if (memcached == null || !properties.isMemcachedEnabled())
        {
            return false;
        }
        long now = System.currentTimeMillis();
        if (memcachedDownUntil == 0L)
        {
            return true;
        }
        if (now < memcachedDownUntil)
        {
            return false;
        }
        // 冷却结束，重新探测一次
        if (!canReachMemcached())
        {
            memcachedDownUntil = now + properties.getProviderRetryMs();
            return false;
        }
        memcachedDownUntil = 0L;
        log.info("[cache] Memcached 恢复：{}", properties.getMemcachedServers());
        return true;
    }

    private boolean memcachedAvailable()
    {
        return memcached != null && memcachedDownUntil == 0L;
    }

    private void markMemcachedDown(String reason)
    {
        if (memcachedDownUntil != 0L)
        {
            return;
        }
        memcachedDownUntil = System.currentTimeMillis() + properties.getProviderRetryMs();
        log.warn("[cache] 降级：Memcached 不可用（{}），{}ms 内跳过 Memcached 层，业务自动回源数据库",
                reason, properties.getProviderRetryMs());
    }

    /**
     * Memcached 键只允许可见 ASCII 且不超过 250 字节，这里用 MD5 压缩成固定长度。
     */
    private String memcachedKey(String fullKey)
    {
        return "mes:" + DigestUtils.md5DigestAsHex(fullKey.getBytes(StandardCharsets.UTF_8));
    }

    private void trackMemcachedKey(String fullKey, String memcachedKey)
    {
        String cacheName = fullKey.substring(0, fullKey.indexOf(':'));
        Set<String> keys = memcachedKeys.get(cacheName);
        if (keys == null)
        {
            memcachedKeys.putIfAbsent(cacheName, Collections.newSetFromMap(new ConcurrentHashMap<String, Boolean>()));
            keys = memcachedKeys.get(cacheName);
        }
        if (keys.size() < 2000)
        {
            keys.add(fullKey);
        }
    }

    private boolean canReachMemcached()
    {
        for (String server : properties.getMemcachedServers().split(","))
        {
            String[] parts = server.trim().split(":");
            if (parts.length != 2)
            {
                continue;
            }
            try (Socket socket = new Socket())
            {
                socket.connect(new InetSocketAddress(parts[0], Integer.parseInt(parts[1])),
                        properties.getMemcachedOpTimeoutMs());
                return true;
            }
            catch (Exception ignored)
            {
                // 尝试下一个节点
            }
        }
        return false;
    }

    // ==================== 工具 ====================

    private CacheCounter counter(String cacheName)
    {
        CacheCounter counter = counters.get(cacheName);
        if (counter == null)
        {
            counters.putIfAbsent(cacheName, new CacheCounter());
            counter = counters.get(cacheName);
        }
        return counter;
    }

    @SuppressWarnings("unchecked")
    private <T> T cast(Object value)
    {
        return (T) value;
    }

    private static String keyOf(String fullKey)
    {
        int index = fullKey.indexOf(':');
        return index < 0 ? fullKey : fullKey.substring(index + 1);
    }

    private static long costMillis(long beginNanos)
    {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - beginNanos);
    }

    private static double round(double value)
    {
        return Math.round(value * 10000D) / 10000D;
    }

    private static Map<String, Object> mapOf(Object... pairs)
    {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i + 1 < pairs.length; i += 2)
        {
            map.put(String.valueOf(pairs[i]), pairs[i + 1]);
        }
        return map;
    }

    /** L1 缓存条目，自带过期时间以便按 key 设置 TTL */
    private static class L1Entry implements java.io.Serializable
    {
        private static final long serialVersionUID = 1L;
        private final Object value;
        private final long expireAt;

        private L1Entry(Object value, long expireAt)
        {
            this.value = value;
            this.expireAt = expireAt;
        }
    }

    /** 单个缓存名的命中统计 */
    private static class CacheCounter
    {
        private final LongAdder lookups = new LongAdder();
        private final LongAdder l1Hits = new LongAdder();
        private final LongAdder redisHits = new LongAdder();
        private final LongAdder memcachedHits = new LongAdder();
        private final LongAdder dbLoads = new LongAdder();

        private Map<String, Object> toMap()
        {
            long total = lookups.sum();
            long l1 = l1Hits.sum();
            long redis = redisHits.sum();
            long memcached = memcachedHits.sum();
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("lookups", total);
            map.put("l1Hits", l1);
            map.put("redisHits", redis);
            map.put("memcachedHits", memcached);
            map.put("dbLoads", dbLoads.sum());
            map.put("hitRate", total == 0 ? 0D : round((double) (l1 + redis + memcached) / total));
            return map;
        }
    }
}
