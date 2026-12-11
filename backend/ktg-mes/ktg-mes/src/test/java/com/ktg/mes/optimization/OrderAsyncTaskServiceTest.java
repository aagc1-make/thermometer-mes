package com.ktg.mes.optimization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;

import org.junit.jupiter.api.Test;

import com.ktg.mes.optimization.async.AsyncTaskRegistry;
import com.ktg.mes.optimization.async.OrderAsyncTaskService;
import com.ktg.mes.optimization.config.MesAsyncConfig;
import com.ktg.mes.optimization.config.MesAsyncProperties;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

class OrderAsyncTaskServiceTest
{
    @Test
    void submitReturnsImmediatelyAndCompletes() throws Exception
    {
        MesAsyncProperties properties = new MesAsyncProperties();
        properties.setCorePoolSize(1);
        properties.setMaxPoolSize(1);
        properties.setQueueCapacity(10);
        ThreadPoolTaskExecutor executor = new MesAsyncConfig().mesTaskExecutor(properties);
        try
        {
            AsyncTaskRegistry registry = new AsyncTaskRegistry();
            OrderAsyncTaskService service = new OrderAsyncTaskService(executor, registry);

            long start = System.currentTimeMillis();
            String taskId = service.submitOrderPostProcess(1001L);
            long elapsed = System.currentTimeMillis() - start;
            assertTrue(elapsed < 150, "提交任务应立即返回，不应等待 200ms 的模拟处理");

            Map<String, Object> task = registry.get(taskId);
            for (int i = 0; i < 40 && !"DONE".equals(task.get("status")); i++)
            {
                Thread.sleep(50L);
                task = registry.get(taskId);
            }
            assertEquals("DONE", task.get("status"));
        }
        finally
        {
            executor.shutdown();
        }
    }
}
