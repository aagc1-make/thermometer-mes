package com.ktg.mes.optimization.diag;

import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import com.ktg.common.cache.MesCacheManager;
import com.ktg.mes.optimization.db.DbRoutingProbeService;

/**
 * 环境自检（BASE-06）：一次请求汇总数据库主从、Redis、Memcached、RabbitMQ、Neo4j 的连通性。
 *
 * <p>答辩现场任何组件不通时，可直接指出是哪一个，避免逐个容器排查。
 * 组件未启用/未配置时返回 SKIP 并给出原因，不抛异常。</p>
 */
@Service
public class EnvSelfCheckService
{
    private static final int TCP_TIMEOUT_MS = 800;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private DbRoutingProbeService dbRoutingProbeService;

    @Autowired
    private MesCacheManager mesCacheManager;

    @Autowired
    private RedisConnectionFactory redisConnectionFactory;

    @Autowired
    private Environment environment;

    public Map<String, Object> check()
    {
        List<Map<String, Object>> components = new ArrayList<>();
        components.add(checkMaster());
        components.add(checkSlave());
        components.add(checkRedis());
        components.add(checkMemcached());
        components.add(checkRabbitMq());
        components.add(checkNeo4j());

        long up = components.stream().filter(c -> "UP".equals(c.get("status"))).count();
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("summary", up + "/" + components.size() + " UP");
        data.put("components", components);
        return data;
    }

    private Map<String, Object> checkMaster()
    {
        try
        {
            Map<String, Object> row = jdbcTemplate.queryForMap(
                    "SELECT DATABASE() AS db, @@port AS port, @@hostname AS host, VERSION() AS version");
            return component("mysql-master", "UP",
                    row.get("db") + "@" + row.get("host") + ":" + row.get("port") + " (" + row.get("version") + ")");
        }
        catch (Exception e)
        {
            return component("mysql-master", "DOWN", e.getMessage());
        }
    }

    private Map<String, Object> checkSlave()
    {
        try
        {
            Map<String, Object> row = dbRoutingProbeService.readFromSlave();
            return component("mysql-slave", "UP",
                    row.get("schema") + "@" + row.get("host") + ":" + row.get("port"));
        }
        catch (Exception e)
        {
            return component("mysql-slave", "DOWN", e.getMessage());
        }
    }

    private Map<String, Object> checkRedis()
    {
        RedisConnection connection = null;
        try
        {
            connection = redisConnectionFactory.getConnection();
            String pong = connection.ping();
            String version = "";
            try
            {
                Properties info = connection.serverCommands().info("server");
                if (info != null)
                {
                    version = " (" + info.getProperty("redis_version") + ")";
                }
            }
            catch (Exception ignore)
            {
                // 部分托管 Redis 禁用 INFO，版本拿不到不影响连通性判定
            }
            return component("redis", "UP", pong + version);
        }
        catch (Exception e)
        {
            return component("redis", "DOWN", e.getMessage());
        }
        finally
        {
            if (connection != null)
            {
                try
                {
                    connection.close();
                }
                catch (Exception ignore)
                {
                    // 关闭失败不影响自检结果
                }
            }
        }
    }

    private Map<String, Object> checkMemcached()
    {
        Object l2 = mesCacheManager.stats().get("l2");
        String status = String.valueOf(l2 instanceof Map ? ((Map<?, ?>) l2).get("memcached") : "UNKNOWN");
        if ("UP".equals(status))
        {
            return component("memcached", "UP", "spy 客户端可用");
        }
        if ("DISABLED".equals(status))
        {
            return component("memcached", "SKIP", "mes.cache.memcached-enabled=false");
        }
        return component("memcached", "DEGRADED", "已自动降级，业务回源数据库");
    }

    private Map<String, Object> checkRabbitMq()
    {
        boolean enabled = Boolean.parseBoolean(environment.getProperty("spring.rabbitmq.enabled", "false"));
        if (!enabled)
        {
            return component("rabbitmq", "SKIP", "spring.rabbitmq.enabled=false");
        }
        String host = environment.getProperty("spring.rabbitmq.host", "127.0.0.1");
        int port = environment.getProperty("spring.rabbitmq.port", Integer.class, 5672);
        return tcpCheck("rabbitmq", host, port);
    }

    private Map<String, Object> checkNeo4j()
    {
        String url = environment.getProperty("mes.ai.graph.url", "");
        if (url == null || url.trim().isEmpty())
        {
            return component("neo4j", "SKIP", "未配置 MES_NEO4J_URL");
        }
        try
        {
            URI uri = URI.create(url.trim());
            int port = uri.getPort() > 0 ? uri.getPort() : 7687;
            return tcpCheck("neo4j", uri.getHost(), port);
        }
        catch (Exception e)
        {
            return component("neo4j", "DOWN", "URL 解析失败：" + e.getMessage());
        }
    }

    private Map<String, Object> tcpCheck(String name, String host, int port)
    {
        try (Socket socket = new Socket())
        {
            socket.connect(new InetSocketAddress(host, port), TCP_TIMEOUT_MS);
            return component(name, "UP", host + ":" + port + " TCP 可达");
        }
        catch (Exception e)
        {
            return component(name, "DOWN", host + ":" + port + " " + e.getMessage());
        }
    }

    private Map<String, Object> component(String name, String status, String detail)
    {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", name);
        item.put("status", status);
        item.put("detail", detail == null ? "" : detail);
        return item;
    }
}
