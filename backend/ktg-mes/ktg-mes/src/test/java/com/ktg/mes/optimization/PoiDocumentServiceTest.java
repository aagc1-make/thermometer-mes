package com.ktg.mes.optimization;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.Arrays;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import org.junit.jupiter.api.Test;

import com.ktg.mes.optimization.doc.PoiDocumentService;
import com.ktg.mes.wm.domain.WmSalesOrder;

class PoiDocumentServiceTest
{
    @Test
    void buildWordAndPptContainOrderCode() throws Exception
    {
        List<WmSalesOrder> orders = Arrays.asList(order("SO-POI-001"), order("SO-POI-002"));
        PoiDocumentService service = new PoiDocumentService();

        byte[] word = service.buildOrderWord(orders);
        byte[] ppt = service.buildOrderPpt(orders);

        assertTrue(word.length > 0);
        assertEquals('P', word[0]);
        assertEquals('K', word[1]);
        assertTrue(zipEntryContains(word, "word/document.xml", "SO-POI-001"));

        assertTrue(ppt.length > 0);
        assertEquals('P', ppt[0]);
        assertEquals('K', ppt[1]);
        assertTrue(zipEntryContains(ppt, "ppt/slides/slide1.xml", "SO-POI-001"));
    }

    private WmSalesOrder order(String code)
    {
        WmSalesOrder order = new WmSalesOrder();
        order.setOrderCode(code);
        order.setClientName("POI 测试客户");
        order.setStatus("CONFIRMED");
        order.setTotalQuantity(new BigDecimal("2"));
        order.setTotalAmount(new BigDecimal("66.00"));
        return order;
    }

    private boolean zipEntryContains(byte[] data, String entryName, String text) throws IOException
    {
        try (ZipInputStream zip = new ZipInputStream(new ByteArrayInputStream(data)))
        {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null)
            {
                if (!entryName.equals(entry.getName()))
                {
                    continue;
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                byte[] buffer = new byte[4096];
                int read;
                while ((read = zip.read(buffer)) > 0)
                {
                    out.write(buffer, 0, read);
                }
                return out.toString("UTF-8").contains(text);
            }
        }
        return false;
    }
}
