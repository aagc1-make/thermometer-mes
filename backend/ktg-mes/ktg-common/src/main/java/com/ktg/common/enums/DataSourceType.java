package com.ktg.common.enums;

/**
 * 数据源
 * 
 * @author ruoyi
 */
public enum DataSourceType
{
    /**
     * 主库
     */
    MASTER,

    /**
     * 从库（一主两从时代表从库分组，由 LoadBalancedDataSource 轮询到具体节点）
     */
    SLAVE,

    /**
     * 从库节点 1，仅供从库分组内部使用
     */
    SLAVE1,

    /**
     * 从库节点 2，仅供从库分组内部使用
     */
    SLAVE2
}
