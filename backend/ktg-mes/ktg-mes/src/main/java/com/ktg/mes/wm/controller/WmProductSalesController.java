package com.ktg.mes.wm.controller;

import com.ktg.mes.wm.mapper.PostingLockMapper;
import java.math.BigDecimal;
import java.util.List;
import javax.servlet.http.HttpServletResponse;

import cn.hutool.core.collection.CollectionUtil;
import com.ktg.common.constant.UserConstants;
import com.ktg.common.utils.StringUtils;
import com.ktg.system.service.CodeSequenceService;
import com.ktg.mes.wm.domain.*;
import com.ktg.mes.wm.domain.tx.ProductSalesTxBean;
import com.ktg.mes.wm.domain.vo.WorkorderProductSaleVO;
import com.ktg.mes.wm.service.*;
import com.ktg.mes.linkage.FormLinkagePolicy;
import com.ktg.mes.linkage.SalesQualityLinkageService;
import com.ktg.mes.optimization.push.ScreenEventPublisher;
import org.apache.commons.collections.CollectionUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.interceptor.TransactionAspectSupport;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.ktg.common.annotation.Log;
import com.ktg.common.core.controller.BaseController;
import com.ktg.common.core.domain.AjaxResult;
import com.ktg.common.enums.BusinessType;
import com.ktg.common.utils.poi.ExcelUtil;
import com.ktg.common.core.page.TableDataInfo;

/**
 * 销售出库单Controller
 * 
 * @author yinjinlu
 * @date 2022-10-04
 */
@RestController
@RequestMapping("/mes/wm/productsales")
public class WmProductSalesController extends BaseController
{
    @Autowired
    private PostingLockMapper postingLockMapper;

    @Autowired
    private IWmProductSalesService wmProductSalesService;

    @Autowired
    private CodeSequenceService codeSequenceService;

    @Autowired
    private IWmProductSalesLineService wmProductSalesLineService;

    @Autowired
    private IWmProductSalesDetailService wmProductSalesDetailService;

    @Autowired
    private IStorageCoreService storageCoreService;

    @Autowired
    private SalesQualityLinkageService salesQualityLinkageService;

    @Autowired
    private FormLinkagePolicy formLinkagePolicy;

    @Autowired
    private IWmSalesNoticeService wmSalesNoticeService;

    @Autowired
    private ScreenEventPublisher screenEventPublisher;

    /** 大屏事件：销售出库（发货）变化（UI-02，发货后大屏 2 秒内自动刷新） */
    private void notifyScreen(String action, WmProductSales sales)
    {
        java.util.Map<String, Object> data = new java.util.LinkedHashMap<>();
        if (sales != null)
        {
            data.put("salesId", sales.getSalesId());
            data.put("salesCode", sales.getSalesCode());
            data.put("status", sales.getStatus());
        }
        // 出库执行只影响库存，销售地图统计的是客户订单。
        screenEventPublisher.publish("shipment", action, data);
    }

    /**
     * 查询销售出库单列表
     */
    @PreAuthorize("@ss.hasPermi('mes:wm:productsales:list')")
    @GetMapping("/list")
    public TableDataInfo list(WmProductSales wmProductSales)
    {
        startPage();
        List<WmProductSales> list = wmProductSalesService.selectWmProductSalesList(wmProductSales);
        return getDataTable(list);
    }

    /**
     * 导出销售出库单列表
     */
    @PreAuthorize("@ss.hasPermi('mes:wm:productsales:export')")
    @Log(title = "销售出库单", businessType = BusinessType.EXPORT)
    @PostMapping("/export")
    public void export(HttpServletResponse response, WmProductSales wmProductSales)
    {
        List<WmProductSales> list = wmProductSalesService.selectWmProductSalesList(wmProductSales);
        ExcelUtil<WmProductSales> util = new ExcelUtil<WmProductSales>(WmProductSales.class);
        util.exportExcel(response, list, "销售出库单数据");
    }

    /**
     * 获取销售出库单详细信息
     */
    @PreAuthorize("@ss.hasPermi('mes:wm:productsales:query')")
    @GetMapping(value = "/{salesId}")
    public AjaxResult getInfo(@PathVariable("salesId") Long salesId)
    {
        return AjaxResult.success(wmProductSalesService.selectWmProductSalesBySalesId(salesId));
    }

    @GetMapping("/checkQuantity/{salesId}")
    public AjaxResult checkQuantity(@PathVariable("salesId") Long salesId){

        WmProductSalesLine param = new WmProductSalesLine();
        param.setSalesId(salesId);
        List<WmProductSalesLine> lines = wmProductSalesLineService.selectWmProductSalesLineList(param);
        boolean flag = true;
        if(CollectionUtils.isNotEmpty(lines)){
            for(WmProductSalesLine line : lines){
                if(!UserConstants.EQUAL_TO.equals(wmProductSalesDetailService.checkQuantity(line.getLineId()))){
                    flag = false;
                }
            }
        }
        return AjaxResult.success(flag);
    }


    /**
     * 新增销售出库单
     */
    @PreAuthorize("@ss.hasPermi('mes:wm:productsales:add')")
    @Log(title = "销售出库单", businessType = BusinessType.INSERT)
    @PostMapping
    public AjaxResult add(@RequestBody WmProductSales wmProductSales)
    {
        // 出库单号由服务端统一取号：有来源订单时沿用订单链号（dd...0002 -> xc...0002），忽略前端传入值
        wmProductSales.setSalesCode(StringUtils.isNotEmpty(wmProductSales.getSoCode())
                ? codeSequenceService.generateChainCode(UserConstants.CODE_RULE_PRODUCT_SALES, wmProductSales.getSoCode())
                : codeSequenceService.ensureCode(UserConstants.CODE_RULE_PRODUCT_SALES, wmProductSales.getSalesCode()));
        if(UserConstants.NOT_UNIQUE.equals(wmProductSalesService.checkUnique(wmProductSales))){
            return AjaxResult.error("出库单编号已存在！");
        }
        wmProductSales.setCreateBy(getUsername());
        int rows = wmProductSalesService.insertWmProductSales(wmProductSales);
        if (rows > 0)
        {
            notifyScreen("add", wmProductSales);
        }
        return toAjax(rows);
    }

    /**
     * 修改销售出库单
     */
    @PreAuthorize("@ss.hasPermi('mes:wm:productsales:edit')")
    @Log(title = "销售出库单", businessType = BusinessType.UPDATE)
    @PutMapping
    @Transactional
    public AjaxResult edit(@RequestBody WmProductSales wmProductSales)
    {
        String previousStatus = postingLockMapper.productSales(wmProductSales.getSalesId());
        if (previousStatus == null || "FINISHED".equals(previousStatus) || "FINISHED".equals(wmProductSales.getStatus())) {
            return AjaxResult.error("已执行单据不能修改，完成状态只能通过执行操作产生");
        }

        if(UserConstants.NOT_UNIQUE.equals(wmProductSalesService.checkUnique(wmProductSales))){
            return AjaxResult.error("出库单编号已存在！");
        }

        WmProductSalesLine param = new WmProductSalesLine();
        param.setSalesId(wmProductSales.getSalesId());
        List<WmProductSalesLine> lines = wmProductSalesLineService.selectWmProductSalesLineList(param);

        if(UserConstants.PRODUCT_SALES_STATUS_UNSTOCK.equals(wmProductSales.getStatus())){
            //检查出库单行
            if(CollectionUtil.isEmpty(lines)){
                return AjaxResult.error("出库物资不能为空");
            }
            for(WmProductSalesLine line : lines){
                if(BigDecimal.ZERO.compareTo(line.getQuantitySales())>=0){
                    return AjaxResult.error("出库数量必须大于0!");
                }
            }
        }

        // 合并决议：状态推进走我方 submitForInspection（原子、行状态走受控回写），
        // 建 OQC 草稿用队友分支的 salesQualityLinkageService（我方原本没有该能力）。
        boolean createOqcDrafts = false;
        if(UserConstants.PRODUCT_SALES_STATUS_UNSHIPPING.equals(wmProductSales.getStatus())){
            int submit = wmProductSalesService.submitForInspection(wmProductSales.getSalesId());
            wmProductSales.setStatus(submit == 1
                    ? UserConstants.PRODUCT_SALES_STATUS_UNCHECK
                    : UserConstants.PRODUCT_SALES_STATUS_UNSHIPPING);
            createOqcDrafts = submit == 1;
        }

        wmProductSales.setUpdateBy(getUsername());
        int rows = wmProductSalesService.updateWmProductSales(wmProductSales);
        if(rows > 0 && createOqcDrafts){
            salesQualityLinkageService.createDrafts(wmProductSales, lines, getUsername());
        }
        if (rows > 0)
        {
            notifyScreen("edit", wmProductSales);
        }
        return toAjax(rows);
    }

    /**
     * 删除销售出库单
     */
    @PreAuthorize("@ss.hasPermi('mes:wm:productsales:remove')")
    @Log(title = "销售出库单", businessType = BusinessType.DELETE)
    @Transactional
	@DeleteMapping("/{salesIds}")
    public AjaxResult remove(@PathVariable Long[] salesIds)
    {
        for (Long salesId: salesIds
             ) {

            // 仅草稿状态可删除（原逻辑取反，导致草稿删不掉、已完成的却能删）
            if(!UserConstants.ORDER_STATUS_PREPARE.equals(wmProductSalesService.selectWmProductSalesBySalesId(salesId).getStatus())){
                TransactionAspectSupport.currentTransactionStatus().setRollbackOnly();
                return AjaxResult.error("只能删除草稿状态的单据！");
            }
            wmProductSalesLineService.deleteBySalesId(salesId);
        }
        int rows = wmProductSalesService.deleteWmProductSalesBySalesIds(salesIds);
        if (rows > 0)
        {
            notifyScreen("remove", null);
        }
        return toAjax(rows);
    }

    /**
     * 执行出库
     * @return
     */
    @PreAuthorize("@ss.hasPermi('mes:wm:productsales:edit')")
    @Log(title = "销售出库单", businessType = BusinessType.UPDATE)
    @Transactional
    @PutMapping("/{salesId}")
    public AjaxResult execute(@PathVariable Long salesId){
        String previousStatus = postingLockMapper.productSales(salesId);
        if (!"UNEXECUTE".equals(previousStatus)) {
            return AjaxResult.error("单据不存在、已执行或尚未到可执行状态，请刷新后重试");
        }

        WmProductSales sales = wmProductSalesService.selectWmProductSalesBySalesId(salesId);

        WmProductSalesLine param = new WmProductSalesLine();
        param.setSalesId(salesId);
        List<WmProductSalesLine> lines = wmProductSalesLineService.selectWmProductSalesLineList(param);
        if(CollectionUtil.isEmpty(lines)){
            return AjaxResult.error("出库物资不能为空");
        }

        // 合并决议：两套校验都保留——队友的状态/质量放行策略 + 我方的数量一致性校验
        formLinkagePolicy.assertSalesExecutable(sales, lines);
        for (WmProductSalesLine line : lines) {
            if (line.getQuantitySales() == null || line.getQuantitySales().signum() <= 0
                    || !UserConstants.EQUAL_TO.equals(wmProductSalesDetailService.checkQuantity(line.getLineId()))) {
                return AjaxResult.error("出库数量必须大于零且与拣货明细一致");
            }
            if (UserConstants.YES.equals(line.getOqcCheck()) && !UserConstants.QUALITY_STATUS_PASS.equals(line.getQualityStatus())) {
                return AjaxResult.error("出货检验尚未合格放行，不能执行出库");
            }
        }

        List<ProductSalesTxBean> beans = wmProductSalesService.getTxBeans(salesId);
        storageCoreService.processProductSales(beans);

        sales.setStatus(UserConstants.ORDER_STATUS_FINISHED);
        wmProductSalesService.updateWmProductSales(sales);
        // 出库完成即回写发货通知状态，避免“出库单已完成、发货通知仍待确认”的数据不一致。
        if (sales.getNoticeId() != null) {
            WmSalesNotice notice = wmSalesNoticeService.selectWmSalesNoticeByNoticeId(sales.getNoticeId());
            if (notice != null && !UserConstants.ORDER_STATUS_FINISHED.equals(notice.getStatus())) {
                notice.setStatus(UserConstants.ORDER_STATUS_FINISHED);
                wmSalesNoticeService.updateWmSalesNotice(notice);
            }
        }
        notifyScreen("execute", sales);
        return AjaxResult.success();
    }

    @GetMapping("/getItem/{clientId}")
    @Log(title = "根据客户 id 获取产品清单数据")
    public AjaxResult getItem(@PathVariable Long clientId) {
        return wmProductSalesService.getItem(clientId);
    }

    @GetMapping("/getSaleRecord/{clientId}")
    @Log(title = "根据客户 id 获取销售记录数据")
    public AjaxResult getSaleRecord(@PathVariable Long clientId) {
        return wmProductSalesService.getSaleRecord(clientId);
    }

    /**
     * 工单成品可售清单：销售出库单添加"工单生成的产品"时使用
     *
     * <p>已入库（产品入库单 FINISHED）− 已开单（未取消的销售出库行），
     * 只读查询，不生成任何单据。默认只返回仍有可售数量的工单，传 onlyAvailable=N 可全部列出。</p>
     */
    @PreAuthorize("@ss.hasPermi('mes:wm:productsales:list')")
    @GetMapping("/workorderProducts")
    public TableDataInfo workorderProducts(WorkorderProductSaleVO query)
    {
        startPage();
        List<WorkorderProductSaleVO> list = wmProductSalesService.selectWorkorderProductsForSale(query);
        return getDataTable(list);
    }
}
