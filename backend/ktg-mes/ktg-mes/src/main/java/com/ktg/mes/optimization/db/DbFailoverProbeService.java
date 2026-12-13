package com.ktg.mes.optimization.db;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

import javax.sql.DataSource;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.ktg.common.enums.DataSourceType;

/**
 * 主库故障演练探针（DB-04）。
 *
 * <p>提供两个能力，用于在答辩/演练现场直接取证：</p>
 * <ul>
 *   <li>{@code writeProbe()}：向主库写入一条 {@code mes_db_write_probe} 记录并回读主库身份与半同步状态；
 *       主库不可用时捕获异常，返回明确的中文提示（而不是把堆栈抛给前端）；</li>
 *   <li>{@code status()}：汇总主库连通性、半同步复制状态（ON/OFF、等待确认的从库数）、
 *       从库健康快照与最近一次写探针结果，可直观看到「降级 → 故障 → 恢复」全过程。</li>
 * </ul>
 */
@Service
public class DbFailoverProbeService
{
    private static final Logger log = LoggerFactory.getLogger(DbFailoverProbeService.class);

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ReplicaDelayMonitor replicaDelayMonitor;

    /** 直连主库连接池，绕开动态数据源，用于故障时判断「主库到底通不通」 */
    @Autowired(required = false)
    @Qualifier("masterDataSource")
    private DataSource masterDataSource;

    /** 最近一次写探针结果（内存留存，便于 /db/failover/status 回看） */
    private volatile Map<String, Object> lastWriteProbe = new LinkedHashMap<>();

    /**
     * 写探针：事务写主库（DB-04）。成功返回写入后的半同步状态，失败返回明确中文提示。
     */
    @com.ktg.common.annotation.DataSource(DataSourceType.MASTER)
    public Map<String, Object> writeProbe(String source)
    {
        String marker = UUID.randomUUID().toString().replace("-", "");
        String from = (source == null || source.trim().isEmpty()) ? "API" : source.trim();
        long start = System.currentTimeMillis();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("marker", marker);
        result.put("source", from);
        result.put("time", new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS").format(new Date()));
        try
        {
            jdbcTemplate.update("INSERT INTO mes_db_write_probe(marker, source) VALUES(?, ?)", marker, from);
            long elapsed = System.currentTimeMillis() - start;
            Map<String, Object> identity = readIdentity();
            Map<String, Object> semiSync = semiSyncStatus();
            result.put("success", true);
            result.put("elapsedMs", (int) elapsed);
            result.put("schema", identity.get("db"));
            result.put("host", identity.get("host"));
            result.put("port", identity.get("port"));
            result.put("masterReadOnly", identity.get("readOnly"));
            result.put("semiSyncStatus", semiSync.get("status"));
            result.put("semiSyncClients", semiSync.get("clients"));
            result.put("message", "写入成功：主库 " + identity.get("host") + ":" + identity.get("port")
                    + " 已提交，半同步 " + semiSync.get("status")
                    + "（已确认从库 " + semiSync.get("clients") + " 个，耗时 " + elapsed + "ms）");
        }
        catch (Exception e)
        {
            long elapsed = System.currentTimeMillis() - start;
            String reason = brief(e);
            result.put("success", false);
            result.put("elapsedMs", (int) elapsed);
            result.put("errorType", e.getClass().getSimpleName());
            result.put("error", reason);
            result.put("recoveryHint", "启动主库容器：docker start ktg-mysql-master，待从库 IO/SQL 线程恢复 Yes 后重试");
            result.put("message", "主库不可写：写入失败（" + reason + "）；当前系统只能提供从库只读查询，"
                    + "请恢复主库后重试。");
            log.warn("[db-failover] 主库写探针失败（{}ms）：{}", elapsed, reason);
        }
        lastWriteProbe = result;
        return result;
    }

    /**
     * 故障演练状态快照：主库连通性 + 半同步状态 + 从库健康 + 最近写探针。
     */
    public Map<String, Object> status()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        Map<String, Object> master = masterHealth();
        data.put("master", master);
        if (Boolean.TRUE.equals(master.get("up")))
        {
            data.put("semiSync", semiSyncStatusOnMaster());
            data.put("writeProbeRows", countProbeRows());
        }
        else
        {
            // 主库不可达时不再重复建连，避免一次请求阻塞两次连接超时
            Map<String, Object> semiSync = new LinkedHashMap<>();
            semiSync.put("available", false);
            semiSync.put("detail", "主库不可达，跳过半同步状态查询");
            data.put("semiSync", semiSync);
            data.put("writeProbeRows", -1);
        }
        data.put("replica", replicaDelayMonitor.snapshot());
        data.put("lastWriteProbe", lastWriteProbe);
        return data;
    }

    /**
     * 直连主库做连通性探测（不经过动态数据源路由）。
     */
    private Map<String, Object> masterHealth()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        if (masterDataSource == null)
        {
            data.put("up", false);
            data.put("detail", "未配置主库数据源");
            return data;
        }
        long start = System.currentTimeMillis();
        try (Connection connection = masterDataSource.getConnection();
                Statement statement = connection.createStatement())
        {
            statement.setQueryTimeout(3);
            try (ResultSet rs = statement.executeQuery(
                    "SELECT @@hostname AS host, @@port AS port, DATABASE() AS db, @@read_only AS ro"))
            {
                if (rs.next())
                {
                    data.put("up", true);
                    data.put("host", rs.getString("host"));
                    data.put("port", rs.getString("port"));
                    data.put("schema", rs.getString("db"));
                    data.put("readOnly", rs.getInt("ro"));
                }
            }
            data.put("elapsedMs", System.currentTimeMillis() - start);
            data.put("detail", "主库连通正常");
        }
        catch (Exception e)
        {
            data.put("up", false);
            data.put("elapsedMs", System.currentTimeMillis() - start);
            data.put("detail", "主库不可达：" + brief(e));
        }
        return data;
    }

    private Map<String, Object> readIdentity()
    {
        return jdbcTemplate.queryForMap(
                "SELECT @@hostname AS host, @@port AS port, DATABASE() AS db, @@read_only AS readOnly");
    }

    /**
     * 半同步状态：走动态数据源（写探针成功后即主库连接）。
     */
    private Map<String, Object> semiSyncStatus()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        jdbcTemplate.query("SHOW STATUS LIKE 'Rpl_semi_sync_master_%'", rs -> {
            String name = rs.getString(1).replace("Rpl_semi_sync_master_", "");
            data.put(name, rs.getString(2));
        });
        Integer timeout = jdbcTemplate.queryForObject(
                "SELECT @@rpl_semi_sync_master_timeout", Integer.class);
        data.put("timeoutMs", timeout);
        return data;
    }

    /**
     * 半同步状态：直连主库（故障演练时即使主库宕机也不抛异常给前端）。
     */
    private Map<String, Object> semiSyncStatusOnMaster()
    {
        Map<String, Object> data = new LinkedHashMap<>();
        if (masterDataSource == null)
        {
            data.put("available", false);
            data.put("detail", "未配置主库数据源");
            return data;
        }
        try (Connection connection = masterDataSource.getConnection();
                Statement statement = connection.createStatement())
        {
            statement.setQueryTimeout(3);
            try (ResultSet rs = statement.executeQuery("SHOW STATUS LIKE 'Rpl_semi_sync_master_%'"))
            {
                while (rs.next())
                {
                    String name = rs.getString(1).replace("Rpl_semi_sync_master_", "");
                    data.put(name, rs.getString(2));
                }
            }
            data.put("available", true);
        }
        catch (Exception e)
        {
            data.put("available", false);
            data.put("detail", "主库不可达：" + brief(e));
        }
        return data;
    }

    private Object countProbeRows()
    {
        try
        {
            Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM mes_db_write_probe", Integer.class);
            return count == null ? -1 : count;
        }
        catch (Exception e)
        {
            return -1;
        }
    }

    /**
     * 异常摘要：取根因的类名+消息，去掉换行，避免把整段堆栈回给前端。
     */
    private static String brief(Throwable e)
    {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root)
        {
            root = root.getCause();
        }
        String message = root.getMessage() == null ? "" : root.getMessage().replaceAll("\\s+", " ").trim();
        if (message.length() > 240)
        {
            message = message.substring(0, 240) + "...";
        }
        return root.getClass().getSimpleName() + (message.isEmpty() ? "" : ": " + message);
    }
}

