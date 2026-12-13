package com.ktg.mes.optimization.degrade;

import java.util.LinkedHashMap;
import java.util.Map;

import javax.annotation.PostConstruct;
import javax.annotation.PreDestroy;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import com.ktg.common.degrade.DegradeSwitch;

/**
 * 降级总闸的集群协调器（BASE-03）。
 *
 * <p>开关写入 Redis Hash {@link #KEY}，三个无状态实例每秒拉取一次并更新本地
 * {@link DegradeSwitch}，因此无论请求落到哪台机器，降级状态都一致；
 * Redis 不可用时退回各实例本地开关，业务不受影响。</p>
 */
@Component
public class DegradeCoordinator
{
    private static final Logger log = LoggerFactory.getLogger(DegradeCoordinator.class);

    /** 集群降级开关存放的 Redis Key */
    public static final String KEY = "mes:degrade:switch";

    private static final String F_CACHE = "cache";

    private static final String F_SLAVE_READ = "slaveRead";

    private static final String F_GRAPH = "graph";

    private static final String F_MQ = "mq";

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    private volatile boolean running = true;

    private Thread poller;

    @PostConstruct
    public void init()
    {
        poller = new Thread(() -> {
            while (running)
            {
                try
                {
                    syncFromRedis();
                }
                catch (Exception e)
                {
                    log.debug("[degrade] 同步降级开关失败（沿用本地状态）：{}", e.getMessage());
                }
                try
                {
                    Thread.sleep(1000);
                }
                catch (InterruptedException e)
                {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
        }, "mes-degrade-sync");
        poller.setDaemon(true);
        poller.start();
    }

    @PreDestroy
    public void destroy()
    {
        running = false;
        if (poller != null)
        {
            poller.interrupt();
        }
    }

    /**
     * 更新开关：先写 Redis（集群生效），再立即更新本机，保证当前实例无延迟。
     */
    public Map<String, Object> update(Boolean cache, Boolean slaveRead, Boolean graph, Boolean mq)
    {
        Map<String, String> fields = new LinkedHashMap<>();
        if (cache != null)
        {
            fields.put(F_CACHE, String.valueOf(cache));
        }
        if (slaveRead != null)
        {
            fields.put(F_SLAVE_READ, String.valueOf(slaveRead));
        }
        if (graph != null)
        {
            fields.put(F_GRAPH, String.valueOf(graph));
        }
        if (mq != null)
        {
            fields.put(F_MQ, String.valueOf(mq));
        }
        try
        {
            if (!fields.isEmpty())
            {
                stringRedisTemplate.opsForHash().putAll(KEY, fields);
            }
        }
        catch (Exception e)
        {
            log.warn("[degrade] 写入 Redis 失败，仅本机生效：{}", e.getMessage());
        }
        apply(fields.get(F_CACHE), fields.get(F_SLAVE_READ), fields.get(F_GRAPH), fields.get(F_MQ));
        log.info("[degrade] 开关更新 {}", DegradeSwitch.snapshot());
        return DegradeSwitch.snapshot();
    }

    private void syncFromRedis()
    {
        Map<Object, Object> hash = stringRedisTemplate.opsForHash().entries(KEY);
        if (hash == null || hash.isEmpty())
        {
            return;
        }
        apply(value(hash, F_CACHE), value(hash, F_SLAVE_READ), value(hash, F_GRAPH), value(hash, F_MQ));
    }

    private String value(Map<Object, Object> hash, String field)
    {
        Object value = hash.get(field);
        return value == null ? null : value.toString();
    }

    private void apply(String cache, String slaveRead, String graph, String mq)
    {
        if (cache != null)
        {
            DegradeSwitch.setCacheEnabled(Boolean.parseBoolean(cache));
        }
        if (slaveRead != null)
        {
            DegradeSwitch.setSlaveReadEnabled(Boolean.parseBoolean(slaveRead));
        }
        if (graph != null)
        {
            DegradeSwitch.setGraphEnabled(Boolean.parseBoolean(graph));
        }
        if (mq != null)
        {
            DegradeSwitch.setMqEnabled(Boolean.parseBoolean(mq));
        }
    }
}
