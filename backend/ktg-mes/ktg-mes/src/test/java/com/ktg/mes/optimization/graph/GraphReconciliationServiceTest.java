package com.ktg.mes.optimization.graph;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mock.env.MockEnvironment;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.ktg.mes.optimization.graph.GraphReconciliationService.Diff;

class GraphReconciliationServiceTest
{
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final BusinessGraphClient client = mock(BusinessGraphClient.class);
    private final GraphWriteLock lock = mock(GraphWriteLock.class);
    private final StringRedisTemplate redis = mock(StringRedisTemplate.class);
    private final ObjectMapper mapper = new ObjectMapper();
    private final MockEnvironment env = new MockEnvironment();
    private final GraphReconciliationService service =
            new GraphReconciliationService(jdbc, client, lock, redis, mapper, env);

    @Test
    void detectsSameCountWrongEndpointsAndIsolatedNodeRename()
    {
        Diff diff = new Diff();
        diff.expect("MesBatch", "B", "", "", "");
        diff.actual("MesBatch", "b", "", "", "");
        diff.expect("MesSalesOrder", "O1", "HAS_SHIPMENT", "MesShipment", "S");
        diff.actual("MesSalesOrder", "O2", "HAS_SHIPMENT", "MesShipment", "S");
        Map<String, Object> report = diff.report(0, 0);
        assertEquals(report.get("mysqlCounts"), report.get("neo4jCounts"));
        assertEquals(report.get("mysqlRelations"), report.get("neo4jRelations"));
        assertEquals("DIFF", report.get("status"));
        assertEquals(2, report.get("extra"));
        assertEquals(2, report.get("missing"));
        assertEquals(4, ((List<?>) report.get("samples")).size());
    }

    @Test
    void catchesDuplicateAndReverseEdgesAndBoundsSamples()
    {
        Diff diff = new Diff();
        diff.expect("MesWorkorder", "W", "PRODUCES_ITEM", "MesItem", "I");
        diff.actual("MesWorkorder", "W", "PRODUCES_ITEM", "MesItem", "I");
        diff.actual("MesItem", "I", "PRODUCES_ITEM", "MesWorkorder", "W");
        for (int i = 0; i < 25; i++)
        {
            diff.actual("MesWorkorder", "W", "PRODUCES_ITEM", "MesItem", "I");
        }
        Map<String, Object> report = diff.report(0, 0);
        assertEquals(26, report.get("extra"));
        assertEquals(0, report.get("missing"));
        assertEquals(20, ((List<?>) report.get("samples")).size());
    }

    @Test
    void doesNotMarkUnprocessedEventsAsMatched()
    {
        Diff diff = new Diff();
        diff.expect("MesOqc", "Q", "", "", "");
        diff.actual("MesOqc", "Q", "", "", "");
        assertEquals("PENDING", diff.report(2, 0).get("status"));
        assertEquals(false, diff.report(2, 0).get("reconciled"));
        assertEquals(true, diff.report(0, 0).get("reconciled"));
        assertEquals("FAILED", diff.report(0, 1).get("status"));
        assertEquals(false, diff.report(0, 1).get("reconciled"));
    }

    @Test
    void skipsMissingConfigDisabledScheduleOrBusyWriter()
    {
        assertEquals("SKIP", service.checkNow().get("status"));
        env.setProperty("mes.graph.reconcile.enabled", "false");
        when(client.configured()).thenReturn(true);
        service.scheduled();
        verifyNoInteractions(lock);
        when(lock.withLock(any(), any())).thenAnswer(i -> ((Supplier<?>) i.getArgument(1)).get());
        assertEquals("BUSY", service.checkNow().get("status"));
        verifyNoInteractions(jdbc, redis);
    }

    @Test
    @SuppressWarnings("unchecked")
    void scheduledRunRechecksSharedTimestampUnderLockAndDoesNotHideQueryFailure() throws Exception
    {
        when(client.configured()).thenReturn(true);
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(redis.opsForValue()).thenReturn(values);
        when(values.get(anyString())).thenReturn("{\"status\":\"MATCH\",\"checkedAt\":" + System.currentTimeMillis() + "}");
        when(lock.withLock(any(), any())).thenAnswer(i -> ((Supplier<?>) i.getArgument(0)).get());
        service.scheduled();
        verifyNoInteractions(jdbc);
        when(client.query(anyString(), anyMap())).thenThrow(new IOException("sensitive detail"));
        Map<String, Object> result = service.checkNow();
        assertEquals("FAILED", result.get("status"));
        assertFalse(result.toString().contains("sensitive detail"));
        assertEquals("FAILED", service.latest().get("status"));
    }
}
