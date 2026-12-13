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

    /** 主库是否被判定为不可达（DB-04 故障演练）：为 true 时从库进入只读降级模式 */
    private static volatile boolean masterDown = false;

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
        mark(node, healthy, delaySeconds, detail, true, true);
    }

    /**
     * 登记/更新节点健康状态（含复制线程明细，供主库宕机时的只读降级判断）。
     */
    public static void mark(String node, boolean healthy, long delaySeconds, String detail,
            boolean ioThreadRunning, boolean sqlThreadRunning)
    {
        NodeState state = STATES.computeIfAbsent(node, k -> new NodeState());
        state.healthy = healthy;
        state.delaySeconds = delaySeconds;
        state.detail = detail;
        state.ioThreadRunning = ioThreadRunning;
        state.sqlThreadRunning = sqlThreadRunning;
        state.checkedAt = System.currentTimeMillis();
    }

    /**
     * 主库可达性变化（DB-04）：主库不可达时，IO 线程停摆但 SQL 线程仍在的从库降级为「只读可用」，
     * 避免主库宕机后整个系统连查询都不可用。
     */
    public static void markMasterDown(boolean down)
    {
        masterDown = down;
    }

    public static boolean isMasterDown()
    {
        return masterDown;
    }

    /** 节点是否可用于读（未上报过状态时默认可用，避免启动初期误摘除） */
    public static boolean isHealthy(String node)
    {
        NodeState state = STATES.get(node);
        if (state == null || state.healthy)
        {
            return true;
        }
        // 主库宕机降级：复制 IO 线程虽已中断，SQL 线程仍运行的从库继续提供（略滞后的）只读查询
        return masterDown && state.sqlThreadRunning;
    }

    /** 是否所有从库都不可用（此时读写分离整体回退主库） */
    public static boolean allDown()
    {
        if (STATES.isEmpty())
        {
            return false;
        }
        for (Map.Entry<String, NodeState> entry : STATES.entrySet())
        {
            if (isHealthy(entry.getKey()))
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
            item.put("readable", isHealthy(entry.getKey()));
            item.put("ioThreadRunning", state.ioThreadRunning);
            item.put("sqlThreadRunning", state.sqlThreadRunning);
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
        private volatile boolean ioThreadRunning = true;
        private volatile boolean sqlThreadRunning = true;
        private volatile long delaySeconds = -1L;
        private volatile String detail = "未检测";
        private volatile long checkedAt = 0L;
    }
}
