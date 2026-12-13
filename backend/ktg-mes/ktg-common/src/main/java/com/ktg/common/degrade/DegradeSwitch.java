package com.ktg.common.degrade;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 降级总闸（BASE-03）。
 *
 * <p>演示现场可以把缓存、读写分离、图库、MQ 一键关掉，业务自动走本地兜底：
 * 缓存关闭后直接回源数据库；读写分离关闭后所有查询走主库；图库/MQ 关闭后相关增强逻辑跳过。
 * 开关是进程内静态变量，无需改代码、无需重启，接口改完立即生效。</p>
 */
public final class DegradeSwitch
{
    private static volatile boolean cacheEnabled = true;

    private static volatile boolean slaveReadEnabled = true;

    private static volatile boolean graphEnabled = true;

    private static volatile boolean mqEnabled = true;

    private DegradeSwitch()
    {
    }

    public static boolean isCacheEnabled()
    {
        return cacheEnabled;
    }

    public static void setCacheEnabled(boolean enabled)
    {
        cacheEnabled = enabled;
    }

    public static boolean isSlaveReadEnabled()
    {
        return slaveReadEnabled;
    }

    public static void setSlaveReadEnabled(boolean enabled)
    {
        slaveReadEnabled = enabled;
    }

    public static boolean isGraphEnabled()
    {
        return graphEnabled;
    }

    public static void setGraphEnabled(boolean enabled)
    {
        graphEnabled = enabled;
    }

    public static boolean isMqEnabled()
    {
        return mqEnabled;
    }

    public static void setMqEnabled(boolean enabled)
    {
        mqEnabled = enabled;
    }

    /**
     * 当前开关快照，供 /mes/optimization/degrade 展示。
     */
    public static Map<String, Object> snapshot()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("cache", cacheEnabled ? "ON" : "OFF");
        data.put("slaveRead", slaveReadEnabled ? "ON" : "OFF");
        data.put("graph", graphEnabled ? "ON" : "OFF");
        data.put("mq", mqEnabled ? "ON" : "OFF");
        return data;
    }
}
