package com.ktg.mes.optimization.async;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * 异步任务状态登记表，供前端轮询任务进度。
 *
 * <p>状态写入 Redis，任意后端实例都能查到同一任务，
 * 避免 Nginx 轮询到其他实例时误报“任务不存在”；Redis 不可用时回退本地内存。</p>
 */
@Component
public class AsyncTaskRegistry
{
    private static final String PREFIX = "mes:async:task:";

    private static final long TTL_HOURS = 1L;

    private final Map<String, Map<String, Object>> local = new ConcurrentHashMap<>();

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Autowired(required = false)
    private StringRedisTemplate stringRedisTemplate;

    public void create(String taskId)
    {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("taskId", taskId);
        task.put("status", "PENDING");
        task.put("progress", 0);
        task.put("message", "任务已提交");
        task.put("createTime", now());
        save(taskId, task);
    }

    public void running(String taskId)
    {
        patch(taskId, "RUNNING", null, "任务执行中");
    }

    public void progress(String taskId, int progress, String message)
    {
        patch(taskId, "RUNNING", Math.max(0, Math.min(100, progress)), message);
    }

    public void done(String taskId, String message)
    {
        patch(taskId, "DONE", 100, message);
    }

    public void failed(String taskId, String message)
    {
        patch(taskId, "FAILED", null, message);
    }

    public Map<String, Object> get(String taskId)
    {
        if (stringRedisTemplate != null)
        {
            try
            {
                String json = stringRedisTemplate.opsForValue().get(PREFIX + taskId);
                if (json != null)
                {
                    return objectMapper.readValue(json, new TypeReference<Map<String, Object>>()
                    {
                    });
                }
            }
            catch (Exception ignore)
            {
                // Redis 不可用时读本地副本，保证接口仍能返回
            }
        }
        return local.get(taskId);
    }

    private void patch(String taskId, String status, Integer progress, String message)
    {
        Map<String, Object> task = get(taskId);
        if (task == null)
        {
            task = new LinkedHashMap<>();
            task.put("taskId", taskId);
            task.put("createTime", now());
        }
        task.put("status", status);
        if (progress != null)
        {
            task.put("progress", progress);
        }
        task.put("message", message);
        task.put("updateTime", now());
        save(taskId, task);
    }

    private void save(String taskId, Map<String, Object> task)
    {
        local.put(taskId, task);
        if (stringRedisTemplate != null)
        {
            try
            {
                stringRedisTemplate.opsForValue().set(PREFIX + taskId, objectMapper.writeValueAsString(task),
                        TTL_HOURS, TimeUnit.HOURS);
            }
            catch (Exception ignore)
            {
                // 序列化/写入失败时保留本地副本
            }
        }
    }

    private String now()
    {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date());
    }
}
