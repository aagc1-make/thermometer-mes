package com.ktg.mes.optimization.screen;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.ktg.common.annotation.DataSource;
import com.ktg.common.enums.DataSourceType;
import com.ktg.mes.dv.domain.DvMachinery;
import com.ktg.mes.dv.service.IDvMachineryService;
import com.ktg.mes.wm.domain.WmSalesOrder;
import com.ktg.mes.wm.service.IWmSalesOrderService;

/**
 * 大屏聚合数据只读读取器（UI-05）。
 *
 * <p>所有查询强制走从库（{@link DataSourceType#SLAVE}），大屏定时刷新时不会增加主库 QPS；
 * 结果由 {@link ScreenSummaryService} 缓存，进一步降低数据库访问。</p>
 */
@Service
public class ScreenDataReader
{
    @Autowired
    private IWmSalesOrderService wmSalesOrderService;

    @Autowired
    private IDvMachineryService dvMachineryService;

    /**
     * 从从库读取大屏统计所需的原始数据。
     */
    @DataSource(DataSourceType.SLAVE)
    public Map<String, Object> read()
    {
        List<WmSalesOrder> orders = wmSalesOrderService.selectWmSalesOrderList(new WmSalesOrder());
        BigDecimal amount = BigDecimal.ZERO;
        int orderCount = orders == null ? 0 : orders.size();
        if (orders != null)
        {
            for (WmSalesOrder order : orders)
            {
                if (order.getTotalAmount() != null)
                {
                    amount = amount.add(order.getTotalAmount());
                }
            }
        }
        int machineryCount = 0;
        List<DvMachinery> machineries = dvMachineryService.selectDvMachineryList(new DvMachinery());
        if (machineries != null)
        {
            machineryCount = machineries.size();
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("orderCount", orderCount);
        data.put("orderAmount", amount.setScale(2, RoundingMode.HALF_UP));
        data.put("machineryCount", machineryCount);
        return data;
    }
}
