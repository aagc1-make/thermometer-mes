package com.ktg.framework.datasource;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

/**
 * 从库负载均衡数据源：在多个从节点之间轮询，用于一主两从的读请求分流。
 *
 * <p>对上层保持 RuoYi 原有的 {@code @DataSource(DataSourceType.SLAVE)} 语义，
 * 由本类在 SLAVE1/SLAVE2 之间做 round-robin，业务代码无需感知从库数量。</p>
 *
 * @author ktg
 */
public class LoadBalancedDataSource extends AbstractRoutingDataSource
{
    private final List<Object> slaveKeys = new ArrayList<>();

    private final AtomicInteger cursor = new AtomicInteger(0);

    public LoadBalancedDataSource(DataSource defaultTargetDataSource, Map<Object, Object> targetDataSources)
    {
        super.setDefaultTargetDataSource(defaultTargetDataSource);
        super.setTargetDataSources(targetDataSources);
        this.slaveKeys.addAll(targetDataSources.keySet());
        super.afterPropertiesSet();
    }

    @Override
    protected Object determineCurrentLookupKey()
    {
        if (slaveKeys.isEmpty())
        {
            return null;
        }
        // DB-03：跳过延迟超阈值/复制中断的从库，健康节点间轮询
        List<Object> healthyKeys = new ArrayList<>();
        for (Object key : slaveKeys)
        {
            if (ReplicaHealth.isHealthy(String.valueOf(key)))
            {
                healthyKeys.add(key);
            }
        }
        if (healthyKeys.isEmpty())
        {
            // 全部从库不健康：交由 DynamicDataSource 回退主库
            return null;
        }
        int index = Math.abs(cursor.getAndIncrement() % healthyKeys.size());
        return healthyKeys.get(index);
    }
}
