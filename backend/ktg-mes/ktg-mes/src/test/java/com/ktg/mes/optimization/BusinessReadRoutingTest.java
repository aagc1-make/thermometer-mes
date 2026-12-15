package com.ktg.mes.optimization;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.sql.Connection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.sql.DataSource;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.aop.aspectj.annotation.AspectJProxyFactory;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import com.ktg.framework.aspectj.DataSourceAspect;
import com.ktg.framework.datasource.DynamicDataSource;
import com.ktg.framework.datasource.DynamicDataSourceContextHolder;
import com.ktg.framework.datasource.LoadBalancedDataSource;
import com.ktg.mes.pro.domain.ProWorkorder;
import com.ktg.mes.pro.mapper.ProWorkorderMapper;
import com.ktg.mes.pro.service.IProWorkorderService;
import com.ktg.mes.pro.service.impl.ProWorkorderServiceImpl;
import com.ktg.mes.wm.domain.WmTransaction;
import com.ktg.mes.wm.mapper.WmTransactionMapper;
import com.ktg.mes.wm.service.IWmTransactionService;
import com.ktg.mes.wm.service.impl.WmTransactionServiceImpl;

/** 使用真实 Spring 切面和两层路由数据源，只替换最末端的 JDBC 连接及 Mapper。 */
class BusinessReadRoutingTest
{
    private final Connection master = mock(Connection.class);
    private final Connection replica1 = mock(Connection.class);
    private final Connection replica2 = mock(Connection.class);

    private DataSource source(Connection connection) throws Exception
    {
        DataSource source = mock(DataSource.class);
        when(source.getConnection()).thenReturn(connection);
        return source;
    }

    private DynamicDataSource router() throws Exception
    {
        Map<Object, Object> nodes = new LinkedHashMap<>();
        nodes.put("SLAVE1", source(replica1));
        nodes.put("SLAVE2", source(replica2));
        LoadBalancedDataSource replicas = new LoadBalancedDataSource((DataSource) nodes.get("SLAVE1"), nodes);
        return new DynamicDataSource(source(master), Collections.singletonMap("SLAVE", replicas));
    }

    private <T> T proxy(Object target, boolean classProxy)
    {
        AspectJProxyFactory factory = new AspectJProxyFactory(target);
        factory.setProxyTargetClass(classProxy);
        factory.addAspect(new DataSourceAspect());
        return factory.getProxy();
    }

    @AfterEach
    void clear()
    {
        TransactionSynchronizationManager.setActualTransactionActive(false);
        DynamicDataSourceContextHolder.clearDataSourceType();
    }

    @Test
    void homeUsesBothReplicasButWorkorderLinkageAndTransactionUseMaster() throws Exception
    {
        DynamicDataSource db = router();
        ProWorkorderMapper mapper = mock(ProWorkorderMapper.class);
        ProWorkorderServiceImpl target = new ProWorkorderServiceImpl();
        ReflectionTestUtils.setField(target, "proWorkorderMapper", mapper);
        IProWorkorderService service = proxy(target, false);
        ProWorkorder query = new ProWorkorder();
        java.util.List<Connection> hits = new java.util.ArrayList<>();
        when(mapper.selectProWorkorderList(query)).thenAnswer(call -> {
            hits.add(db.getConnection());
            return Collections.emptyList();
        });

        service.getHomeList(query);
        service.getHomeList(query);
        service.selectProWorkorderList(query);
        TransactionSynchronizationManager.setActualTransactionActive(true);
        service.getHomeList(query);
        assertEquals(java.util.Arrays.asList(replica1, replica2, master, master), hits);
        assertNull(DynamicDataSourceContextHolder.getDataSourceType());
    }

    @Test
    void historyUsesReplicaAndRestoresOuterMasterAfterFailure() throws Exception
    {
        DynamicDataSource db = router();
        WmTransactionMapper mapper = mock(WmTransactionMapper.class);
        WmTransactionServiceImpl target = new WmTransactionServiceImpl();
        ReflectionTestUtils.setField(target, "wmTransactionMapper", mapper);
        IWmTransactionService service = proxy(target, true);
        WmTransaction query = new WmTransaction();
        when(mapper.selectWmTransactionList(query)).thenAnswer(call -> {
            assertSame(replica1, db.getConnection());
            throw new IllegalStateException("query failed");
        });
        DynamicDataSourceContextHolder.setDataSourceType("MASTER");
        assertThrows(IllegalStateException.class, () -> service.selectWmTransactionList(query));
        assertEquals("MASTER", DynamicDataSourceContextHolder.getDataSourceType());
        when(mapper.selectWmTransactionByTransactionId(1L)).thenAnswer(call -> {
            assertSame(master, db.getConnection());
            return null;
        });
        service.selectWmTransactionByTransactionId(1L);
        verify(mapper).selectWmTransactionByTransactionId(1L);
    }
}
