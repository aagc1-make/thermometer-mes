package com.ktg.mes.optimization.config;

import java.util.concurrent.ThreadPoolExecutor;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

/**
 * MES 优化专用线程池。
 *
 * <p>与框架默认线程池隔离，参数可通过 mes.async.* 配置；
 * 使用 CallerRunsPolicy 保证队列满时任务不丢失，并在调用线程执行。</p>
 */
@Configuration
@EnableConfigurationProperties(MesAsyncProperties.class)
public class MesAsyncConfig
{
    @Bean(name = "mesTaskExecutor")
    public ThreadPoolTaskExecutor mesTaskExecutor(MesAsyncProperties properties)
    {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(properties.getCorePoolSize());
        executor.setMaxPoolSize(properties.getMaxPoolSize());
        executor.setQueueCapacity(properties.getQueueCapacity());
        executor.setKeepAliveSeconds(properties.getKeepAliveSeconds());
        executor.setThreadNamePrefix("mes-async-");
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.initialize();
        return executor;
    }
}
