package com.ktg.framework.datasource;

import java.util.Map;
import javax.sql.DataSource;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import com.ktg.common.degrade.DegradeSwitch;
import com.ktg.common.enums.DataSourceType;

/**
 * 动态数据源
 * 
 * @author ruoyi
 */
public class DynamicDataSource extends AbstractRoutingDataSource
{
    public DynamicDataSource(DataSource defaultTargetDataSource, Map<Object, Object> targetDataSources)
    {
        super.setDefaultTargetDataSource(defaultTargetDataSource);
        super.setTargetDataSources(targetDataSources);
        super.afterPropertiesSet();
    }

    @Override
    protected Object determineCurrentLookupKey()
    {
        String lookupKey = DynamicDataSourceContextHolder.getDataSourceType();
        // 降级总闸关闭读写分离后，所有查询强制走主库（BASE-03）
        if (!DegradeSwitch.isSlaveReadEnabled())
        {
            return DataSourceType.MASTER.name();
        }
        // 事务内（含写后读、FOR UPDATE）一律走主库，避免从库延迟读到旧数据
        if (lookupKey != null && !DataSourceType.MASTER.name().equals(lookupKey)
                && TransactionSynchronizationManager.isActualTransactionActive())
        {
            return DataSourceType.MASTER.name();
        }
        return lookupKey;
    }
}