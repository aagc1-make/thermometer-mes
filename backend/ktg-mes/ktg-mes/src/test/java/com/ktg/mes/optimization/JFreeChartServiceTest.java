package com.ktg.mes.optimization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.math.BigDecimal;
import java.util.Collections;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import com.ktg.mes.optimization.doc.JFreeChartService;
import com.ktg.mes.wm.domain.WmSalesOrder;

class JFreeChartServiceTest
{
    @BeforeAll
    static void headless()
    {
        System.setProperty("java.awt.headless", "true");
    }

    @Test
    void buildPngChart()
    {
        WmSalesOrder order = new WmSalesOrder();
        order.setOrderCode("SO-CHART-001");
        order.setTotalAmount(new BigDecimal("199.00"));

        byte[] png = new JFreeChartService().buildOrderAmountChart(Collections.singletonList(order));

        assertTrue(png.length > 0);
        assertEquals(0x89, png[0] & 0xFF);
        assertEquals('P', png[1]);
        assertEquals('N', png[2]);
        assertEquals('G', png[3]);
    }
}
