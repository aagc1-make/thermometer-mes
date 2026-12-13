package com.ktg.mes.optimization.lock;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.ktg.common.lock.RedisDistributedLock;

/**
 * 定时任务分布式锁演示（LB-05）。
 *
 * <p>三个无状态实例都注册同一个 cron（每 30 秒），通过 Redis SETNX 抢锁：
 * 只有拿到锁的实例执行任务，其余实例直接跳过并记录日志，
 * 现场可在三个容器日志中看到“一执行、两跳过”。</p>
 *
 * @author ktg
 */
@Component
public class DistributedJobDemo
{
    private static final Logger log = LoggerFactory.getLogger(DistributedJobDemo.class);

    private static final String LOCK_KEY = "mes:job:demo:lock";

    private static final String LAST_RUN_KEY = "mes:job:demo:last";

    private static final DateTimeFormatter FORMATTER = DateTimeFormatter.ofPattern("HH:mm:ss");

    @Autowired
    private RedisDistributedLock redisDistributedLock;

    @Autowired(required = false)
    private StringRedisTemplate stringRedisTemplate;

    /** 当前实例标识（容器 hostname 天然唯一） */
    private final String instanceId = System.getenv().getOrDefault("HOSTNAME", "local-" + System.nanoTime());

    private final AtomicLong runCount = new AtomicLong();

    /**
     * 每 30 秒执行一次；锁 20 秒自动过期，防止实例宕机后长期占用。
     */
    @Scheduled(cron = "0/30 * * * * ?")
    public void runWithLock()
    {
        String token = redisDistributedLock.tryLock(LOCK_KEY, 20000L);
        if (token == null)
        {
            log.info("[lock] 实例 {} 未获取到分布式锁，跳过本轮定时任务", instanceId);
            return;
        }
        try
        {
            long total = runCount.incrementAndGet();
            String now = LocalDateTime.now().format(FORMATTER);
            if (stringRedisTemplate != null)
            {
                stringRedisTemplate.opsForValue().set(LAST_RUN_KEY, instanceId + "@" + now, 5, TimeUnit.MINUTES);
            }
            log.info("[lock] 实例 {} 获取到分布式锁并执行定时任务（本实例累计 {} 次）", instanceId, total);
            // 模拟任务耗时
            Thread.sleep(500L);
        }
        catch (InterruptedException e)
        {
            Thread.currentThread().interrupt();
        }
        finally
        {
            redisDistributedLock.unlock(LOCK_KEY, token);
        }
    }

    /**
     * 现场取证：本实例执行次数 + Redis 记录的最后执行实例。
     */
    public Map<String, Object> status()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("instance", instanceId);
        data.put("runCount", runCount.get());
        data.put("lastRunner", stringRedisTemplate == null ? null : stringRedisTemplate.opsForValue().get(LAST_RUN_KEY));
        data.put("lockKey", LOCK_KEY);
        return data;
    }
}
