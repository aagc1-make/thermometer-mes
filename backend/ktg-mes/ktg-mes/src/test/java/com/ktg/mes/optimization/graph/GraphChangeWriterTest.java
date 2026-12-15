package com.ktg.mes.optimization.graph;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import java.io.IOException;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import com.ktg.mes.optimization.graph.GraphChangeWriter.Entity;

class GraphChangeWriterTest
{
    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final BusinessGraphClient graph = mock(BusinessGraphClient.class);
    private final GraphChangeWriter writer = new GraphChangeWriter(jdbc, graph);

    @Test
    void eventTypeIsWhitelisted()
    {
        for (Entity type : Entity.values())
        {
            assertEquals(type, Entity.forEvent(type.name() + "_CHANGED"));
        }
        assertEquals(Entity.ORDER, Entity.forEvent("ORDER_CONFIRMED"));
        assertEquals(Entity.WORKORDER, Entity.forEvent("DELTA_WORKORDER"));
        assertThrows(IllegalArgumentException.class, () -> Entity.forEvent("UNKNOWN"));
    }

    @Test
    void oqcReplacesParentAndItemInOneRequest() throws Exception
    {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("code", "Q");
        row.put("parent", "new-order");
        row.put("itemCode", "new-item");
        row.put("result", "PASS");
        when(jdbc.queryForList(Entity.OQC.sql, "Q", "Q")).thenReturn(Collections.singletonList(row));
        writer.refresh(Entity.OQC, "Q");
        verify(graph).query(argThat(q -> q.contains("DELETE link") && q.contains("HAS_OQC")
                        && q.contains("INSPECTS_ITEM") && q.contains("WHERE NOT (i)--()")
                        && !q.contains("new-order")),
                argThat(p -> "new-order".equals(p.get("parent")) && "new-item".equals(p.get("itemCode"))
                        && "PASS".equals(((Map<?, ?>) p.get("node")).get("result"))));
        verifyNoMoreInteractions(graph);
    }

    @Test
    void missingShipmentDeletesOnlyItsOwnNodeAndRetryReadsNewState() throws Exception
    {
        Map<String, Object> replacement = new LinkedHashMap<>();
        replacement.put("code", "S");
        replacement.put("parent", "new-order");
        when(jdbc.queryForList(Entity.SHIPMENT.sql, "S", "S"))
                .thenReturn(Collections.emptyList()).thenReturn(Collections.singletonList(replacement));
        when(graph.query(contains("DETACH DELETE n"), anyMap())).thenThrow(new IOException("offline"));
        assertThrows(IOException.class, () -> writer.refresh(Entity.SHIPMENT, "S"));
        writer.refresh(Entity.SHIPMENT, "S");
        verify(graph).query(contains("MATCH (n:MesShipment {code:$code})"), eq(Collections.singletonMap("code", "S")));
        verify(graph).query(contains("MERGE (p)-[:HAS_SHIPMENT]->(n)"),
                argThat(p -> "new-order".equals(p.get("parent"))));
    }

    @Test
    void itemDeletionKeepsReferencedMaterial() throws IOException
    {
        writer.refresh(Entity.ITEM, "part");
        verify(graph).query(startsWith("MATCH (n:MesItem"), argThat(p -> "part".equals(p.get("name"))));
    }
}
