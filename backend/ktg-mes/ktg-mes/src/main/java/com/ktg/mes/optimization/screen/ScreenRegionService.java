package com.ktg.mes.optimization.screen;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import org.springframework.stereotype.Service;

import com.ktg.mes.wm.domain.WmSalesOrder;
import com.ktg.mes.wm.service.IWmSalesOrderService;

/**
 * 大屏区域分布数据。
 *
 * <p>从客户订单的收货地址/客户名称中识别省份，聚合订单数与金额；
 * 识别不到省份的归入“其他”，保证地图数据完整。</p>
 */
@Service
public class ScreenRegionService
{
    private static final String[] PROVINCES = {
            "北京", "天津", "河北", "山西", "内蒙古", "辽宁", "吉林", "黑龙江",
            "上海", "江苏", "浙江", "安徽", "福建", "江西", "山东", "河南",
            "湖北", "湖南", "广东", "广西", "海南", "重庆", "四川", "贵州",
            "云南", "西藏", "陕西", "甘肃", "青海", "宁夏", "新疆", "台湾",
            "香港", "澳门"
    };

    private final IWmSalesOrderService wmSalesOrderService;

    public ScreenRegionService(IWmSalesOrderService wmSalesOrderService)
    {
        this.wmSalesOrderService = wmSalesOrderService;
    }

    public List<Map<String, Object>> aggregate()
    {
        List<WmSalesOrder> orders = wmSalesOrderService.selectWmSalesOrderList(new WmSalesOrder());
        Map<String, RegionStat> stats = new LinkedHashMap<>();
        if (orders != null)
        {
            for (WmSalesOrder order : orders)
            {
                String province = resolveProvince(order);
                RegionStat stat = stats.get(province);
                if (stat == null)
                {
                    stat = new RegionStat(province);
                    stats.put(province, stat);
                }
                stat.count++;
                stat.amount = stat.amount.add(order.getTotalAmount() == null ? BigDecimal.ZERO : order.getTotalAmount());
            }
        }
        List<RegionStat> sorted = new ArrayList<>(stats.values());
        sorted.sort((a, b) -> Integer.compare(b.count, a.count));
        return sorted.stream().map(RegionStat::toMap).collect(Collectors.toList());
    }

    private String resolveProvince(WmSalesOrder order)
    {
        String text = (order.getAddress() == null ? "" : order.getAddress())
                + " " + (order.getClientName() == null ? "" : order.getClientName());
        for (String province : PROVINCES)
        {
            if (text.contains(province))
            {
                return province;
            }
        }
        return "其他";
    }

    private static class RegionStat
    {
        private final String name;
        private int count;
        private BigDecimal amount = BigDecimal.ZERO;

        private RegionStat(String name)
        {
            this.name = name;
        }

        private Map<String, Object> toMap()
        {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("name", name);
            map.put("value", count);
            map.put("amount", amount);
            return map;
        }
    }
}
