package com.ktg.mes.optimization.async;

import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;

/**
 * 订单下游处理异步任务。
 *
 * <p>演示“主请求立即返回、下游生成异步执行”的多线程用法；
 * 后续接入 RabbitMQ 时，可把这里的 Runnable 替换为消息投递。</p>
 */
@Service
public class OrderAsyncTaskService
{
    private final ThreadPoolTaskExecutor executor;
    private final AsyncTaskRegistry registry;

    public OrderAsyncTaskService(
            @Qualifier("mesTaskExecutor") ThreadPoolTaskExecutor executor,
            AsyncTaskRegistry registry)
    {
        this.executor = executor;
        this.registry = registry;
    }

    public String submitOrderPostProcess(Long orderId)
    {
        String taskId = "ORDER-" + orderId + "-" + System.currentTimeMillis();
        registry.create(taskId);
        executor.submit(() -> {
            registry.running(taskId);
            try
            {
                // 模拟工单/质检/通知等下游单据生成耗时
                Thread.sleep(200L);
                registry.done(taskId, "订单 " + orderId + " 下游处理任务完成");
            }
            catch (Exception e)
            {
                registry.failed(taskId, e.getMessage());
            }
        });
        return taskId;
    }
}
