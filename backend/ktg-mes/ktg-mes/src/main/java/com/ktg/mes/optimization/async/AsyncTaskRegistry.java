package com.ktg.mes.optimization.async;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.stereotype.Component;

/**
 * 异步任务状态登记表，供前端轮询任务进度。
 */
@Component
public class AsyncTaskRegistry
{
    private final Map<String, Map<String, Object>> tasks = new ConcurrentHashMap<>();

    public void create(String taskId)
    {
        Map<String, Object> task = new LinkedHashMap<>();
        task.put("taskId", taskId);
        task.put("status", "PENDING");
        task.put("message", "任务已提交");
        tasks.put(taskId, task);
    }

    public void running(String taskId)
    {
        update(taskId, "RUNNING", "任务执行中");
    }

    public void done(String taskId, String message)
    {
        update(taskId, "DONE", message);
    }

    public void failed(String taskId, String message)
    {
        update(taskId, "FAILED", message);
    }

    public Map<String, Object> get(String taskId)
    {
        return tasks.get(taskId);
    }

    private void update(String taskId, String status, String message)
    {
        Map<String, Object> task = tasks.get(taskId);
        if (task != null)
        {
            task.put("status", status);
            task.put("message", message);
        }
    }
}
