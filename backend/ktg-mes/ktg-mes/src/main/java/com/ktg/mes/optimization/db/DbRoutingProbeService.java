package com.ktg.mes.optimization.db;

import java.util.LinkedHashMap;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.ktg.common.annotation.DataSource;
import com.ktg.common.enums.DataSourceType;

/**
 * 读写分离探针（DB-01）：用于验证 SELECT 落到从库、写后读落回主库。
 *
 * <p>返回当前连接实际使用的 schema、端口与主机，便于在接口层直接观察路由结果；
 * 生产业务方法只需标注 {@code @DataSource(DataSourceType.SLAVE)} 即可走从库。</p>
 */
@Service
public class DbRoutingProbeService
{
    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * 读请求：走从库分组（一主两从时在两个从节点之间轮询）
     */
    @DataSource(DataSourceType.SLAVE)
    public Map<String, Object> readFromSlave()
    {
        return probe("SLAVE(读)");
    }

    /**
     * 强一致读：写后读或需要最新数据时回到主库
     */
    @DataSource(DataSourceType.MASTER)
    public Map<String, Object> readFromMaster()
    {
        return probe("MASTER(强一致读)");
    }

    private Map<String, Object> probe(String label)
    {
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT DATABASE() AS db, @@port AS port, @@hostname AS host, "
                        + "(SELECT COUNT(*) FROM sys_user) AS userCount");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("datasource", label);
        result.put("schema", row.get("db"));
        result.put("port", row.get("port"));
        result.put("host", row.get("host"));
        result.put("userCount", row.get("userCount"));
        return result;
    }
}
