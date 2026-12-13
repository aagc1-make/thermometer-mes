package com.ktg.framework.datasource;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/**
 * 从库健康状态登记表（DB-03 延迟监控与降级）。
 *
 * <p>由 {@code ReplicaDelayMonitor} 定时刷新，{@link LoadBalancedDataSource} 与
 * {@link DynamicDataSource} 读取：延迟超阈值或复制中断的从库被摘除，读请求只落到健康从库；
 * 全部从库不可用时整体回退主库，恢复后按滞回阈值重新加入。</p>
 *
 * @author ktg
 */
public final class ReplicaHealth
{
    /** 从库节点名，与 DataSourceType 保持一致 */
    public static final String SLAVE1 = "SLAVE1";

    public static final String SLAVE2 = "SLAVE2";

    private static final ConcurrentMap<String, NodeState> STATES = new ConcurrentHashMap<>();

    private ReplicaHealth()
    {
    }

    /**
     * 登记/更新节点健康状态。
     *
     * @param node          节点名（SLAVE1/SLAVE2）
     * @param healthy       是否健康
     * @param delaySeconds  复制延迟秒数，-1 表示未知
     * @param detail        诊断信息（复制线程状态/错误）
     */
    public static void mark(String node, boolean healthy, long delaySeconds, String detail)
    {
        NodeState state = STATES.computeIfAbsent(node, k -> new NodeState());
        state.healthy = healthy;
        state.delaySeconds = delaySeconds;
        state.detail = detail;
        state.checkedAt = System.currentTimeMillis();
    }

    /** 节点是否可用于读（未上报过状态时默认可用，避免启动初期误摘除） */
    public static boolean isHealthy(String node)
    {
        NodeState state = STATES.get(node);
        return state == null || state.healthy;
    }

    /** 是否所有从库都不可用（此时读写分离整体回退主库） */
    public static boolean allDown()
    {
        if (STATES.isEmpty())
        {
            return false;
        }
        for (NodeState state : STATES.values())
        {
            if (state.healthy)
            {
                return false;
            }
        }
        return true;
    }

    /** 状态快照，供 /mes/optimization/db/replica 输出 */
    public static Map<String, Object> snapshot()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        for (Map.Entry<String, NodeState> entry : STATES.entrySet())
        {
            NodeState state = entry.getValue();
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("healthy", state.healthy);
            item.put("delaySeconds", state.delaySeconds);
            item.put("detail", state.detail);
            item.put("checkedAt", state.checkedAt);
            data.put(entry.getKey(), item);
        }
        return data;
    }

    private static class NodeState
    {
        private volatile boolean healthy = true;
        private volatile long delaySeconds = -1L;
        private volatile String detail = "未检测";
        private volatile long checkedAt = 0L;
    }
}
