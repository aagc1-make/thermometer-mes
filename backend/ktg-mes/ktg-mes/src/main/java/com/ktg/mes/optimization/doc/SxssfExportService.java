package com.ktg.mes.optimization.doc;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Map;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.streaming.SXSSFWorkbook;
import org.springframework.stereotype.Service;

/**
 * POI 流式导出（COMP-02）：SXSSFWorkbook 仅保留窗口内行对象，其余落临时文件。
 *
 * <p>与 XSSFWorkbook 全量驻留内存不同，10 万行导出时堆内存基本保持平稳，
 * 是“大文件导出不 OOM”的核心手段。</p>
 */
@Service
public class SxssfExportService
{
    /** SXSSF 内存窗口大小 */
    private static final int ROW_WINDOW = 100;

    /** 单次导出上限，防止现场误传超大值拖垮实例 */
    public static final int MAX_ROWS = 200_000;

    private static final String[] HEADERS = {
            "序号", "订单编号", "客户名称", "产品编码", "产品名称", "数量", "单价", "金额", "单据状态", "下单日期"
    };

    public interface ProgressListener
    {
        void onProgress(int done, int total);
    }

    /**
     * 导出指定行数的订单明细 Excel。
     */
    public byte[] exportOrders(int rows, ProgressListener listener)
    {
        int total = Math.max(1, Math.min(rows, MAX_ROWS));
        SimpleDateFormat day = new SimpleDateFormat("yyyy-MM-dd");
        try (SXSSFWorkbook workbook = new SXSSFWorkbook(ROW_WINDOW);
             ByteArrayOutputStream out = new ByteArrayOutputStream())
        {
            workbook.setCompressTempFiles(true);
            Sheet sheet = workbook.createSheet("订单明细");
            CellStyle headerStyle = headerStyle(workbook);

            Row header = sheet.createRow(0);
            for (int i = 0; i < HEADERS.length; i++)
            {
                Cell cell = header.createCell(i);
                cell.setCellValue(HEADERS[i]);
                cell.setCellStyle(headerStyle);
            }

            for (int i = 1; i <= total; i++)
            {
                Row row = sheet.createRow(i);
                BigDecimal quantity = BigDecimal.valueOf((i % 90) + 10L);
                BigDecimal price = BigDecimal.valueOf((i % 20) + 5L);
                BigDecimal amount = quantity.multiply(price).setScale(2, RoundingMode.HALF_UP);
                row.createCell(0).setCellValue(i);
                row.createCell(1).setCellValue("SO-EXP-" + String.format("%07d", i));
                row.createCell(2).setCellValue("压测客户" + (i % 500));
                row.createCell(3).setCellValue("TMP-" + String.format("%05d", (i % 300) + 1));
                row.createCell(4).setCellValue("红外测温枪组件" + (i % 300));
                row.createCell(5).setCellValue(quantity.doubleValue());
                row.createCell(6).setCellValue(price.doubleValue());
                row.createCell(7).setCellValue(amount.doubleValue());
                row.createCell(8).setCellValue(i % 3 == 0 ? "已确认" : "草稿");
                row.createCell(9).setCellValue(day.format(new Date()));
                if (listener != null && i % 10000 == 0)
                {
                    listener.onProgress(i, total);
                }
            }

            for (int i = 0; i < HEADERS.length; i++)
            {
                sheet.setColumnWidth(i, 18 * 256);
            }
            workbook.write(out);
            if (listener != null)
            {
                listener.onProgress(total, total);
            }
            return out.toByteArray();
        }
        catch (IOException e)
        {
            throw new IllegalStateException("SXSSF 流式导出失败", e);
        }
    }

    /**
     * 10 万行导出压测：返回耗时、文件大小与堆内存变化，供 COMP-02 验收留痕。
     */
    public Map<String, Object> benchmark(int rows)
    {
        int total = Math.max(1, Math.min(rows, MAX_ROWS));
        Runtime runtime = Runtime.getRuntime();
        System.gc();
        long usedBefore = runtime.totalMemory() - runtime.freeMemory();
        long start = System.currentTimeMillis();
        byte[] data = exportOrders(total, null);
        long elapsed = System.currentTimeMillis() - start;
        long usedAfter = runtime.totalMemory() - runtime.freeMemory();

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("rows", total);
        result.put("elapsedMs", elapsed);
        result.put("fileSizeBytes", data.length);
        result.put("fileSizeKb", data.length / 1024);
        result.put("heapUsedBeforeMb", Math.round(usedBefore / 1024.0 / 1024.0));
        result.put("heapUsedAfterMb", Math.round(usedAfter / 1024.0 / 1024.0));
        result.put("heapDeltaMb", Math.round((usedAfter - usedBefore) / 1024.0 / 1024.0));
        result.put("maxHeapMb", runtime.maxMemory() / 1024 / 1024);
        result.put("within30s", elapsed <= 30000);
        return result;
    }

    private CellStyle headerStyle(SXSSFWorkbook workbook)
    {
        CellStyle style = workbook.createCellStyle();
        Font font = workbook.createFont();
        font.setBold(true);
        style.setFont(font);
        return style;
    }
}
