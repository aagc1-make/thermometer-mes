package com.ktg.mes.optimization.graph;

import java.sql.ResultSet;
import java.sql.Statement;
import java.util.function.Supplier;

import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/** 主库会话锁串行化多个实例的增量刷新和全量重建，连接断开时由 MySQL 自动释放。 */
@Component
class GraphWriteLock
{
    private final JdbcTemplate jdbc;

    GraphWriteLock(JdbcTemplate jdbc)
    {
        this.jdbc = jdbc;
    }

    <T> T withLock(Supplier<T> action, Supplier<T> busy)
    {
        return jdbc.execute((ConnectionCallback<T>) connection -> {
            try (Statement statement = connection.createStatement())
            {
                try (ResultSet rs = statement.executeQuery("SELECT GET_LOCK('ktg.mes.graph.writer', 0)"))
                {
                    if (!rs.next() || rs.getInt(1) != 1)
                    {
                        return busy.get();
                    }
                }
                try
                {
                    return action.get();
                }
                finally
                {
                    statement.execute("SELECT RELEASE_LOCK('ktg.mes.graph.writer')");
                }
            }
        });
    }
}
