package com.ktg.mes.optimization.doc;

import java.awt.Font;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;

import org.jfree.chart.ChartFactory;
import org.jfree.chart.ChartUtils;
import org.jfree.chart.JFreeChart;
import org.jfree.chart.StandardChartTheme;
import org.jfree.chart.plot.PlotOrientation;
import org.jfree.data.category.DefaultCategoryDataset;
import org.springframework.stereotype.Service;

import com.ktg.mes.wm.domain.WmSalesOrder;

/**
 * JFreeChart 图表导出（课程：数据可视化，JFreeChart/ECharts）。
 *
 * <p>生成 PNG 图表，供大屏之外的桌面/报表场景使用，作为 ECharts 的补充。</p>
 */
@Service
public class JFreeChartService
{
    public byte[] buildOrderAmountChart(List<WmSalesOrder> orders)
    {
        DefaultCategoryDataset dataset = new DefaultCategoryDataset();
        for (WmSalesOrder order : orders)
        {
            dataset.addValue(order.getTotalAmount() == null ? 0 : order.getTotalAmount(),
                    "订单金额", order.getOrderCode());
        }

        StandardChartTheme theme = new StandardChartTheme("CN");
        Font font = new Font("Microsoft YaHei", Font.PLAIN, 12);
        theme.setExtraLargeFont(font.deriveFont(Font.BOLD, 16));
        theme.setLargeFont(font);
        theme.setRegularFont(font);
        ChartFactory.setChartTheme(theme);

        JFreeChart chart = ChartFactory.createBarChart(
                "客户订单金额", "订单编号", "金额", dataset,
                PlotOrientation.VERTICAL, false, true, false);

        try (ByteArrayOutputStream out = new ByteArrayOutputStream())
        {
            ChartUtils.writeChartAsPNG(out, chart, 900, 480);
            return out.toByteArray();
        }
        catch (IOException e)
        {
            throw new IllegalStateException("生成 JFreeChart 图表失败", e);
        }
    }
}
