package com.ktg.mes.optimization.doc;

import java.awt.geom.Rectangle2D;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;

import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFSlide;
import org.apache.poi.xslf.usermodel.XSLFTextBox;
import org.apache.poi.xslf.usermodel.XSLFTextParagraph;
import org.apache.poi.xslf.usermodel.XSLFTextRun;
import org.apache.poi.xwpf.usermodel.ParagraphAlignment;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.apache.poi.xwpf.usermodel.XWPFTableCell;
import org.springframework.stereotype.Service;

import com.ktg.mes.wm.domain.WmSalesOrder;

/**
 * POI Word / PPT 文档生成（课程：常用组件复用，POI Office 文档操作）。
 */
@Service
public class PoiDocumentService
{
    public byte[] buildOrderWord(List<WmSalesOrder> orders)
    {
        try (XWPFDocument document = new XWPFDocument();
             ByteArrayOutputStream out = new ByteArrayOutputStream())
        {
            XWPFParagraph title = document.createParagraph();
            title.setAlignment(ParagraphAlignment.CENTER);
            XWPFRun titleRun = title.createRun();
            titleRun.setBold(true);
            titleRun.setFontSize(18);
            titleRun.setText("客户销售订单报表");

            XWPFTable table = document.createTable(orders.size() + 1, 5);
            String[] headers = { "订单编号", "客户名称", "状态", "数量", "金额" };
            for (int i = 0; i < headers.length; i++)
            {
                setCell(table.getRow(0).getCell(i), headers[i], true);
            }
            for (int row = 0; row < orders.size(); row++)
            {
                WmSalesOrder order = orders.get(row);
                setCell(table.getRow(row + 1).getCell(0), order.getOrderCode(), false);
                setCell(table.getRow(row + 1).getCell(1), order.getClientName(), false);
                setCell(table.getRow(row + 1).getCell(2), order.getStatus(), false);
                setCell(table.getRow(row + 1).getCell(3), String.valueOf(order.getTotalQuantity()), false);
                setCell(table.getRow(row + 1).getCell(4), String.valueOf(order.getTotalAmount()), false);
            }

            document.write(out);
            return out.toByteArray();
        }
        catch (IOException e)
        {
            throw new IllegalStateException("生成 Word 文档失败", e);
        }
    }

    public byte[] buildOrderPpt(List<WmSalesOrder> orders)
    {
        try (XMLSlideShow ppt = new XMLSlideShow();
             ByteArrayOutputStream out = new ByteArrayOutputStream())
        {
            XSLFSlide slide = ppt.createSlide();
            XSLFTextBox box = slide.createTextBox();
            box.setAnchor(new Rectangle2D.Double(40, 30, 640, 420));

            XSLFTextParagraph title = box.addNewTextParagraph();
            XSLFTextRun titleRun = title.addNewTextRun();
            titleRun.setText("客户销售订单摘要");
            titleRun.setBold(true);
            titleRun.setFontSize(24.0);

            for (WmSalesOrder order : orders)
            {
                XSLFTextParagraph line = box.addNewTextParagraph();
                XSLFTextRun run = line.addNewTextRun();
                run.setFontSize(12.0);
                run.setText(order.getOrderCode() + " | " + order.getClientName() + " | "
                        + order.getStatus() + " | " + order.getTotalAmount());
            }

            ppt.write(out);
            return out.toByteArray();
        }
        catch (IOException e)
        {
            throw new IllegalStateException("生成 PPT 文档失败", e);
        }
    }

    private void setCell(XWPFTableCell cell, String text, boolean bold)
    {
        XWPFParagraph paragraph = cell.getParagraphs().isEmpty() ? cell.addParagraph() : cell.getParagraphs().get(0);
        XWPFRun run = paragraph.createRun();
        run.setBold(bold);
        run.setText(text == null ? "" : text);
    }
}
