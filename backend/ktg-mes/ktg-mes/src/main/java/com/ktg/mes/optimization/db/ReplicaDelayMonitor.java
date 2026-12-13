package com.ktg.mes.optimization.db;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import com.ktg.framework.datasource.ReplicaHealth;

/**
 * 从库复制延迟监控与降级（DB-03）。
 *
 * <p>定时连接每个从库执行 {@code SHOW REPLICA STATUS}，读取复制延迟与 IO/SQL 线程状态：</p>
 * <ul>
 *   <li>延迟超过 {@code mes.db.replica.max-delay-seconds}（默认 2 秒）或任一复制线程停止 → 摘除该从库，
 *       读请求只在剩余健康从库之间轮询；全部从库不可用时整体回退主库；</li>
 *   <li>恢复采用滞回判定：延迟回落到 {@code recovery-delay-seconds}（默认 1 秒）以内并连续
 *       {@code recovery-checks}（默认 2 次）才重新加入，避免延迟抖动导致读流量来回切换。</li>
 * </ul>
 *
 * @author ktg
 */
@Component
public class ReplicaDelayMonitor
{
    private static final Logger log = LoggerFactory.getLogger(ReplicaDelayMonitor.class);

    @Autowired(required = false)
    @Qualifier("slave1DataSource")
    private DataSource slave1DataSource;

    @Autowired(required = false)
    @Qualifier("slave2DataSource")
    private DataSource slave2DataSource;

    /** 主库连接池，用于主库可达性探测（DB-04：主库宕机时从库进入只读降级） */
    @Autowired(required = false)
    @Qualifier("masterDataSource")
    private DataSource masterDataSource;

    /** 摘除阈值：延迟超过该秒数即判定从库不可读（默认 2 秒） */
    @Value("${mes.db.replica.max-delay-seconds:2}")
    private long maxDelaySeconds;

    /** 恢复阈值：延迟低于该秒数才允许重新加入（默认 1 秒，形成滞回） */
    @Value("${mes.db.replica.recovery-delay-seconds:1}")
    private long recoveryDelaySeconds;

    /** 连续健康多少次才恢复（默认 2 次） */
    @Value("${mes.db.replica.recovery-checks:2}")
    private int recoveryChecks;

    @Value("${mes.db.replica.check-interval-ms:5000}")
    private long checkIntervalMs;

    /** 连续健康计数（滞回恢复用） */
    private final ConcurrentMap<String, Integer> healthyStreak = new ConcurrentHashMap<>();

    /** 上次是否健康，用于只在状态切换时打日志 */
    private final ConcurrentMap<String, Boolean> lastHealthy = new ConcurrentHashMap<>();

    @Scheduled(fixedDelayString = "${mes.db.replica.check-interval-ms:5000}",
            initialDelayString = "${mes.db.replica.initial-delay-ms:20000}")
    public void scheduledCheck()
    {
        check();
    }

    /**
     * 立即检查所有从库（定时任务与手工触发共用）。
     */
    public Map<String, Object> check()
    {
        checkMaster();
        checkNode(ReplicaHealth.SLAVE1, slave1DataSource);
        checkNode(ReplicaHealth.SLAVE2, slave2DataSource);
        return snapshot();
    }

    /**
     * 主库可达性探测（DB-04）：主库不可达时标记降级，从库不再因 IO 线程中断被整体摘除，
     * 而是保留 SQL 线程正常的节点继续提供只读查询。
     */
    private void checkMaster()
    {
        if (masterDataSource == null)
        {
            return;
        }
        boolean up;
        try (Connection connection = masterDataSource.getConnection())
        {
            up = connection.isValid(2);
        }
        catch (Exception e)
        {
            up = false;
        }
        boolean previous = !ReplicaHealth.isMasterDown();
        ReplicaHealth.markMasterDown(!up);
        if (previous != up)
        {
            if (up)
            {
                log.info("[db] 主库已恢复可达，从库退出只读降级模式");
            }
            else
            {
                log.warn("[db] 主库不可达，读请求降级为从库只读（写请求将失败并返回明确提示）");
            }
        }
    }

    private void checkNode(String node, DataSource dataSource)
    {
        if (dataSource == null)
        {
            return;
        }
        try (Connection connection = dataSource.getConnection();
                Statement statement = connection.createStatement();
        // 用 SHOW SLAVE STATUS：MySQL 8.0 兼容，且 Druid 的 StatFilter 能正常解析（SHOW REPLICA STATUS 会触发 mergeSql 告警）
                ResultSet rs = statement.executeQuery("SHOW SLAVE STATUS"))
        {
            if (!rs.next())
            {
                apply(node, false, -1L, "复制状态为空（未配置为主从复制）");
                return;
            }
            long delay = firstLong(rs, "Seconds_Behind_Source", "Seconds_Behind_Master");
            String ioRunning = firstString(rs, "Replica_IO_Running", "Slave_IO_Running");
            String sqlRunning = firstString(rs, "Replica_SQL_Running", "Slave_SQL_Running");
            String lastError = firstString(rs, "Last_Error");
            boolean ioOk = "Yes".equalsIgnoreCase(ioRunning);
            boolean sqlOk = "Yes".equalsIgnoreCase(sqlRunning);
            boolean running = ioOk && sqlOk;
            if (delay < 0L)
            {
                // 刚启动时延迟可能短暂为 NULL，复制线程正常则按 0 处理，避免误摘除
                delay = running ? 0L : -1L;
            }
            String detail = "IO=" + ioRunning + ", SQL=" + sqlRunning
                    + (lastError == null || lastError.isEmpty() ? "" : ", error=" + lastError);
            if (!running)
            {
                apply(node, false, delay, "复制线程停止：" + detail, ioOk, sqlOk);
                return;
            }
            if (delay > maxDelaySeconds)
            {
                apply(node, false, delay, "复制延迟 " + delay + "s 超过阈值 " + maxDelaySeconds + "s", ioOk, sqlOk);
                return;
            }
            if (delay <= recoveryDelaySeconds)
            {
                apply(node, true, delay, detail, ioOk, sqlOk);
            }
            else
            {
                // 处于恢复阈值与摘除阈值之间：保持当前状态，避免抖动
                boolean current = ReplicaHealth.isHealthy(node);
                ReplicaHealth.mark(node, current, delay, "延迟 " + delay + "s（滞回区间，维持当前状态）", ioOk, sqlOk);
            }
        }
        catch (Exception e)
        {
            apply(node, false, -1L, "检测失败：" + e.getMessage(), false, false);
        }
    }

    /**
     * 状态变更入口：摘除立即生效；恢复需连续 {@code recoveryChecks} 次健康。
     */
    private void apply(String node, boolean healthy, long delaySeconds, String detail)
    {
        apply(node, healthy, delaySeconds, detail, true, true);
    }

    private void apply(String node, boolean healthy, long delaySeconds, String detail,
            boolean ioThreadRunning, boolean sqlThreadRunning)
    {
        if (!healthy)
        {
            healthyStreak.remove(node);
            logTransition(node, false, delaySeconds, detail);
            ReplicaHealth.mark(node, false, delaySeconds, detail, ioThreadRunning, sqlThreadRunning);
            return;
        }
        // 一直健康的节点直接刷新延迟，无需进入恢复观察
        if (ReplicaHealth.isHealthy(node))
        {
            healthyStreak.remove(node);
            logTransition(node, true, delaySeconds, detail);
            ReplicaHealth.mark(node, true, delaySeconds, detail, ioThreadRunning, sqlThreadRunning);
            return;
        }
        // 摘除后恢复：连续健康达到 recoveryChecks 次才重新加入（滞回）
        int streak = healthyStreak.merge(node, 1, Integer::sum);
        if (streak >= recoveryChecks)
        {
            healthyStreak.remove(node);
            logTransition(node, true, delaySeconds, detail);
            ReplicaHealth.mark(node, true, delaySeconds, detail, ioThreadRunning, sqlThreadRunning);
        }
        else
        {
            // 恢复观察期内仍保持摘除状态
            ReplicaHealth.mark(node, false, delaySeconds, detail + "（恢复观察 " + streak + "/" + recoveryChecks + "）",
                    ioThreadRunning, sqlThreadRunning);
        }
    }

    private void logTransition(String node, boolean healthy, long delaySeconds, String detail)
    {
        Boolean previous = lastHealthy.put(node, healthy);
        if (previous == null || previous != healthy)
        {
            if (healthy)
            {
                log.info("[db] 从库 {} 恢复可读：delay={}s（{}）", node, delaySeconds, detail);
            }
            else
            {
                log.warn("[db] 从库 {} 已摘除：delay={}s（{}），读请求切换到其他从库/主库", node, delaySeconds, detail);
            }
        }
    }

    /**
     * 监控状态快照，供 /mes/optimization/db/replica 展示。
     */
    public Map<String, Object> snapshot()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        boolean masterDown = ReplicaHealth.isMasterDown();
        boolean allDown = ReplicaHealth.allDown();
        data.put("nodes", ReplicaHealth.snapshot());
        data.put("allDown", allDown);
        data.put("masterDown", masterDown);
        data.put("readOnlyDegrade", masterDown);
        if (masterDown)
        {
            data.put("routing", allDown ? "MASTER(主库不可达且从库不可读，读写均不可用)"
                    : "SLAVE(主库不可达，已降级为从库只读)");
        }
        else
        {
            data.put("routing", allDown ? "MASTER(从库全部不可用，已回退主库)" : "SLAVE(健康从库轮询)");
        }
        data.put("maxDelaySeconds", maxDelaySeconds);
        data.put("recoveryDelaySeconds", recoveryDelaySeconds);
        data.put("recoveryChecks", recoveryChecks);
        data.put("checkIntervalMs", checkIntervalMs);
        return data;
    }

    private static long firstLong(ResultSet rs, String... columns) throws Exception
    {
        String value = firstString(rs, columns);
        if (value == null || value.isEmpty() || "NULL".equalsIgnoreCase(value))
        {
            return -1L;
        }
        try
        {
            return Long.parseLong(value.trim());
        }
        catch (NumberFormatException e)
        {
            return -1L;
        }
    }

    private static String firstString(ResultSet rs, String... columns) throws Exception
    {
        ResultSetMetaData meta = rs.getMetaData();
        for (String column : columns)
        {
            for (int i = 1; i <= meta.getColumnCount(); i++)
            {
                if (column.equalsIgnoreCase(meta.getColumnLabel(i)))
                {
                    return rs.getString(i);
                }
            }
        }
        return null;
    }
}
