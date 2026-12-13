package com.ktg.mes.optimization.doc;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.usermodel.Workbook;
import org.apache.poi.ss.usermodel.WorkbookFactory;
import org.apache.poi.xssf.usermodel.XSSFCellStyle;
import org.apache.poi.xssf.usermodel.XSSFFont;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import com.ktg.common.core.domain.model.LoginUser;
import com.ktg.common.utils.SecurityUtils;
import com.ktg.mes.md.domain.MdItem;
import com.ktg.mes.md.service.IMdItemService;
import com.ktg.mes.wm.domain.WmSalesOrder;
import com.ktg.mes.wm.domain.WmSalesOrderLine;
import com.ktg.mes.wm.service.IWmSalesOrderService;

/**
 * POI 导入 + 模板校验（COMP-05）：
 *
 * <p>合法行入库，非法行汇总成错误报告（行号 / 订单编号 / 错误原因），
 * 前端可直接下载错误报告，避免“一行错导致整批失败”。</p>
 */
@Service
public class PoiImportService
{
    private static final String ERROR_REPORT_PREFIX = "mes:import:error:";

    private static final String[] HEADERS = {
            "订单编号", "客户名称", "客户编码", "产品编码", "订单数量", "单价", "下单日期", "期望交期"
    };

    private static final int MAX_ERROR_DETAIL = 50;

    @Autowired
    private IWmSalesOrderService wmSalesOrderService;

    @Autowired
    private IMdItemService mdItemService;

    @Autowired
    private StringRedisTemplate stringRedisTemplate;

    /**
     * 下载导入模板（仅表头，避免示例行被误导入）。
     */
    public byte[] buildTemplate()
    {
        try (XSSFWorkbook workbook = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream())
        {
            Sheet sheet = workbook.createSheet("订单导入模板");
            XSSFCellStyle style = workbook.createCellStyle();
            XSSFFont font = workbook.createFont();
            font.setBold(true);
            style.setFont(font);
            Row header = sheet.createRow(0);
            for (int i = 0; i < HEADERS.length; i++)
            {
                Cell cell = header.createCell(i);
                cell.setCellValue(HEADERS[i]);
                cell.setCellStyle(style);
                sheet.setColumnWidth(i, 20 * 256);
            }
            workbook.write(out);
            return out.toByteArray();
        }
        catch (IOException e)
        {
            throw new IllegalStateException("生成导入模板失败", e);
        }
    }

    /**
     * 解析并导入订单：校验模板列、逐行校验、合法行入库、错误行生成报告。
     */
    public Map<String, Object> importOrders(MultipartFile file)
    {
        List<Map<String, Object>> errors = new ArrayList<>();
        List<WmSalesOrder> validOrders = new ArrayList<>();
        List<String> validCodes = new ArrayList<>();
        int totalRows = 0;

        Map<String, MdItem> itemByCode = new LinkedHashMap<>();
        for (MdItem item : mdItemService.selectMdItemAll())
        {
            if (item.getItemCode() != null)
            {
                itemByCode.put(item.getItemCode(), item);
            }
        }

        try (Workbook workbook = WorkbookFactory.create(file.getInputStream()))
        {
            Sheet sheet = workbook.getSheetAt(0);
            Row header = sheet.getRow(0);
            String headerError = checkHeader(header);
            if (headerError != null)
            {
                Map<String, Object> result = new LinkedHashMap<>();
                result.put("totalRows", 0);
                result.put("successRows", 0);
                result.put("failedRows", 0);
                result.put("message", headerError);
                result.put("errors", new ArrayList<>());
                return result;
            }

            DataFormatter formatter = new DataFormatter();
            for (int rowIndex = 1; rowIndex <= sheet.getLastRowNum(); rowIndex++)
            {
                Row row = sheet.getRow(rowIndex);
                if (row == null || isBlankRow(row, formatter))
                {
                    continue;
                }
                totalRows++;
                int excelRow = rowIndex + 1;
                String orderCode = text(row.getCell(0), formatter);
                List<String> rowErrors = new ArrayList<>();

                if (orderCode.isEmpty())
                {
                    rowErrors.add("订单编号不能为空");
                }
                else if (!orderCode.matches("[a-z]{2}\\d{13}"))
                {
                    rowErrors.add("订单编号格式应为 2位小写字母+8位日期+5位流水（如 dd2026121300001）");
                }
                else if (validCodes.contains(orderCode))
                {
                    rowErrors.add("文件内订单编号重复");
                }

                String clientName = text(row.getCell(1), formatter);
                if (clientName.isEmpty())
                {
                    rowErrors.add("客户名称不能为空");
                }

                String itemCode = text(row.getCell(3), formatter);
                MdItem item = itemCode.isEmpty() ? null : itemByCode.get(itemCode);
                if (itemCode.isEmpty())
                {
                    rowErrors.add("产品编码不能为空");
                }
                else if (item == null)
                {
                    rowErrors.add("产品编码不存在：" + itemCode);
                }

                BigDecimal quantity = decimal(row.getCell(4), formatter, "订单数量", rowErrors);
                BigDecimal price = decimal(row.getCell(5), formatter, "单价", rowErrors);
                Date orderDate = date(row.getCell(6), formatter, "下单日期", rowErrors);
                Date deliveryDate = date(row.getCell(7), formatter, "期望交期", rowErrors);

                if (!orderCode.isEmpty() && rowErrors.isEmpty()
                        && "1".equals(wmSalesOrderService.checkOrderCodeUnique(buildCodeProbe(orderCode))))
                {
                    rowErrors.add("订单编号已存在：" + orderCode);
                }

                if (!rowErrors.isEmpty())
                {
                    Map<String, Object> error = new LinkedHashMap<>();
                    error.put("row", excelRow);
                    error.put("orderCode", orderCode);
                    error.put("message", String.join("；", rowErrors));
                    errors.add(error);
                    continue;
                }

                WmSalesOrder order = new WmSalesOrder();
                order.setOrderCode(orderCode);
                order.setOrderName(clientName + "订单");
                order.setClientName(clientName);
                order.setClientCode(text(row.getCell(2), formatter));
                order.setOrderDate(orderDate);
                order.setDeliveryDate(deliveryDate);

                WmSalesOrderLine line = new WmSalesOrderLine();
                line.setItemId(item.getItemId());
                line.setItemCode(item.getItemCode());
                line.setItemName(item.getItemName());
                line.setSpecification(item.getSpecification());
                line.setUnitOfMeasure(item.getUnitOfMeasure());
                line.setQuantity(quantity);
                line.setPrice(price);
                List<WmSalesOrderLine> lines = new ArrayList<>();
                lines.add(line);
                order.setLines(lines);

                validOrders.add(order);
                validCodes.add(orderCode);
            }
        }
        catch (Exception e)
        {
            throw new IllegalStateException("解析导入文件失败：" + e.getMessage(), e);
        }

        String operator = currentUsername();
        int success = 0;
        for (WmSalesOrder order : validOrders)
        {
            try
            {
                order.setCreateBy(operator);
                wmSalesOrderService.insertWmSalesOrder(order);
                success++;
            }
            catch (Exception e)
            {
                Map<String, Object> error = new LinkedHashMap<>();
                error.put("row", "");
                error.put("orderCode", order.getOrderCode());
                error.put("message", "入库失败：" + brief(e.getMessage()));
                errors.add(error);
            }
        }

        String errorReportId = null;
        if (!errors.isEmpty())
        {
            byte[] report = buildErrorReport(errors);
            errorReportId = "IMP-" + System.currentTimeMillis();
            stringRedisTemplate.opsForValue().set(ERROR_REPORT_PREFIX + errorReportId,
                    Base64.getEncoder().encodeToString(report), 1, TimeUnit.HOURS);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("totalRows", totalRows);
        result.put("successRows", success);
        result.put("failedRows", errors.size());
        result.put("errors", errors.size() > MAX_ERROR_DETAIL ? errors.subList(0, MAX_ERROR_DETAIL) : errors);
        result.put("errorReportId", errorReportId);
        result.put("message", errors.isEmpty() ? "全部导入成功" : "部分数据校验失败，请下载错误报告");
        return result;
    }

    /**
     * 下载错误报告；报告不存在（过期或已消费）返回 null。
     */
    public byte[] loadErrorReport(String reportId)
    {
        String value = stringRedisTemplate.opsForValue().get(ERROR_REPORT_PREFIX + reportId);
        return value == null ? null : Base64.getDecoder().decode(value);
    }

    private WmSalesOrder buildCodeProbe(String orderCode)
    {
        WmSalesOrder probe = new WmSalesOrder();
        probe.setOrderCode(orderCode);
        return probe;
    }

    private String currentUsername()
    {
        try
        {
            LoginUser loginUser = SecurityUtils.getLoginUser();
            return loginUser == null || loginUser.getUsername() == null ? "admin" : loginUser.getUsername();
        }
        catch (Exception e)
        {
            return "admin";
        }
    }

    /**
     * 数据库异常信息通常带 SQL 与堆栈上下文，这里只保留首行原因，避免错误报告被淹没。
     */
    private String brief(String message)
    {
        if (message == null)
        {
            return "";
        }
        String firstLine = "";
        for (String line : message.split("\\r?\\n"))
        {
            if (!line.trim().isEmpty())
            {
                firstLine = line.trim();
                break;
            }
        }
        return firstLine.length() > 120 ? firstLine.substring(0, 120) : firstLine;
    }

    private byte[] buildErrorReport(List<Map<String, Object>> errors)
    {
        SimpleDateFormat day = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
        try (XSSFWorkbook workbook = new XSSFWorkbook();
             ByteArrayOutputStream out = new ByteArrayOutputStream())
        {
            Sheet sheet = workbook.createSheet("错误报告");
            Row header = sheet.createRow(0);
            header.createCell(0).setCellValue("Excel 行号");
            header.createCell(1).setCellValue("订单编号");
            header.createCell(2).setCellValue("错误原因");
            for (int i = 0; i < errors.size(); i++)
            {
                Map<String, Object> error = errors.get(i);
                Row row = sheet.createRow(i + 1);
                row.createCell(0).setCellValue(String.valueOf(error.get("row")));
                row.createCell(1).setCellValue(String.valueOf(error.get("orderCode")));
                row.createCell(2).setCellValue(String.valueOf(error.get("message")));
            }
            Row footer = sheet.createRow(errors.size() + 2);
            footer.createCell(0).setCellValue("生成时间：" + day.format(new Date()));
            sheet.setColumnWidth(0, 14 * 256);
            sheet.setColumnWidth(1, 24 * 256);
            sheet.setColumnWidth(2, 60 * 256);
            workbook.write(out);
            return out.toByteArray();
        }
        catch (IOException e)
        {
            throw new IllegalStateException("生成错误报告失败", e);
        }
    }

    private String checkHeader(Row header)
    {
        if (header == null)
        {
            return "模板为空，请下载标准模板";
        }
        DataFormatter formatter = new DataFormatter();
        for (int i = 0; i < HEADERS.length; i++)
        {
            String actual = text(header.getCell(i), formatter);
            if (!HEADERS[i].equals(actual))
            {
                return "模板列不匹配：第 " + (i + 1) + " 列应为「" + HEADERS[i] + "」，实际为「" + actual + "」";
            }
        }
        return null;
    }

    private boolean isBlankRow(Row row, DataFormatter formatter)
    {
        for (int i = 0; i < HEADERS.length; i++)
        {
            if (!text(row.getCell(i), formatter).isEmpty())
            {
                return false;
            }
        }
        return true;
    }

    private String text(Cell cell, DataFormatter formatter)
    {
        return cell == null ? "" : formatter.formatCellValue(cell).trim();
    }

    private BigDecimal decimal(Cell cell, DataFormatter formatter, String field, List<String> errors)
    {
        String value = text(cell, formatter);
        if (value.isEmpty())
        {
            errors.add(field + "不能为空");
            return null;
        }
        try
        {
            BigDecimal number = new BigDecimal(value.replace(",", ""));
            if (number.compareTo(BigDecimal.ZERO) < 0)
            {
                errors.add(field + "不能为负数");
                return null;
            }
            return number;
        }
        catch (NumberFormatException e)
        {
            errors.add(field + "必须为数字：" + value);
            return null;
        }
    }

    private Date date(Cell cell, DataFormatter formatter, String field, List<String> errors)
    {
        if (cell == null)
        {
            return null;
        }
        if (cell.getCellType() == CellType.NUMERIC)
        {
            try
            {
                return cell.getDateCellValue();
            }
            catch (Exception ignore)
            {
                errors.add(field + "格式错误");
                return null;
            }
        }
        String value = text(cell, formatter);
        if (value.isEmpty())
        {
            return null;
        }
        try
        {
            return new SimpleDateFormat("yyyy-MM-dd").parse(value);
        }
        catch (Exception e)
        {
            errors.add(field + "格式应为 yyyy-MM-dd：" + value);
            return null;
        }
    }
}
