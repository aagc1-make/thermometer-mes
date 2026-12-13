package com.ktg.mes.optimization.doc;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

import com.ktg.mes.optimization.async.AsyncTaskRegistry;

/**
 * 大文件异步导出（COMP-07）：提交后立即返回 taskId，后台线程生成 Excel，
 * 前端轮询进度；结果文件暂存 Redis（1 小时），可从任意实例下载。
 *
 * <p>解决 10 万行同步导出导致的 HTTP 超时与线程阻塞。</p>
 */
@Service
public class AsyncExportService
{
    private static final String FILE_PREFIX = "mes:async:export:";

    private final ThreadPoolTaskExecutor executor;
    private final AsyncTaskRegistry registry;
    private final SxssfExportService sxssfExportService;
    private final StringRedisTemplate stringRedisTemplate;

    @Autowired
    public AsyncExportService(@Qualifier("mesTaskExecutor") ThreadPoolTaskExecutor executor,
            AsyncTaskRegistry registry, SxssfExportService sxssfExportService,
            StringRedisTemplate stringRedisTemplate)
    {
        this.executor = executor;
        this.registry = registry;
        this.sxssfExportService = sxssfExportService;
        this.stringRedisTemplate = stringRedisTemplate;
    }

    public String submit(int rows)
    {
        String taskId = "EXPORT-" + System.currentTimeMillis();
        registry.create(taskId);
        executor.submit(() -> run(taskId, rows));
        return taskId;
    }

    public byte[] download(String taskId)
    {
        String value = stringRedisTemplate.opsForValue().get(FILE_PREFIX + taskId);
        return value == null ? null : Base64.getDecoder().decode(value);
    }

    public Map<String, Object> status(String taskId)
    {
        Map<String, Object> task = registry.get(taskId);
        if (task == null)
        {
            return null;
        }
        Map<String, Object> result = new LinkedHashMap<>(task);
        result.put("fileReady", stringRedisTemplate.hasKey(FILE_PREFIX + taskId));
        return result;
    }

    private void run(String taskId, int rows)
    {
        registry.running(taskId);
        long start = System.currentTimeMillis();
        try
        {
            byte[] data = sxssfExportService.exportOrders(rows,
                    (done, total) -> registry.progress(taskId, done * 100 / total, "已生成 " + done + "/" + total + " 行"));
            stringRedisTemplate.opsForValue().set(FILE_PREFIX + taskId,
                    Base64.getEncoder().encodeToString(data), 1, TimeUnit.HOURS);
            registry.done(taskId, "导出完成，共 " + rows + " 行，文件 " + (data.length / 1024) + " KB，耗时 "
                    + (System.currentTimeMillis() - start) + " ms");
        }
        catch (Exception e)
        {
            registry.failed(taskId, "导出失败：" + e.getMessage());
        }
    }
}
