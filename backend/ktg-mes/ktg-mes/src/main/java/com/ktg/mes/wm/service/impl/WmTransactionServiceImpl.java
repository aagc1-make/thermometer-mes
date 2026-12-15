package com.ktg.mes.wm.service.impl;

import java.math.BigDecimal;
import org.springframework.transaction.annotation.Transactional;
import com.ktg.mes.wm.mapper.PostingLockMapper;
import java.util.Date;
import java.util.List;

import com.ktg.common.annotation.DataSource;
import com.ktg.common.enums.DataSourceType;
import com.ktg.common.constant.UserConstants;
import com.ktg.common.core.domain.AjaxResult;
import com.ktg.common.exception.BussinessException;
import com.ktg.common.utils.DateUtils;
import com.ktg.common.utils.StringUtils;
import com.ktg.mes.md.domain.MdItem;
import com.ktg.mes.md.mapper.MdItemMapper;
import com.ktg.mes.wm.domain.*;
import com.ktg.mes.wm.mapper.WmBatchMapper;
import com.ktg.mes.wm.mapper.WmMaterialStockMapper;
import com.ktg.mes.wm.service.IWmStorageAreaService;
import com.ktg.mes.wm.service.IWmStorageLocationService;
import com.ktg.mes.wm.service.IWmWarehouseService;
import org.springframework.beans.BeanUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import com.ktg.mes.wm.mapper.WmTransactionMapper;
import com.ktg.mes.wm.service.IWmTransactionService;
import com.ktg.system.service.CodeSequenceService;
import org.springframework.dao.DuplicateKeyException;

/**
 * 库存事务Service业务层处理
 * 
 * @author yinjinlu
 * @date 2022-05-24
 */
@Service
public class WmTransactionServiceImpl implements IWmTransactionService 
{
    @Autowired
    private PostingLockMapper postingLockMapper;

    @Autowired
    private IWmWarehouseService wmWarehouseService;

    @Autowired
    private IWmStorageLocationService wmStorageLocationService;

    @Autowired
    private IWmStorageAreaService wmStorageAreaService;

    @Autowired
    private WmTransactionMapper wmTransactionMapper;

    @Autowired
    private WmMaterialStockMapper wmMaterialStockMapper;

    @Autowired
    private WmBatchMapper wmBatchMapper;

    @Autowired
    private MdItemMapper mdItemMapper;

    @Autowired
    private CodeSequenceService codeSequenceService;

    @Override
    @Transactional(rollbackFor = Exception.class)
    public WmTransaction processTransaction(WmTransaction wmTransaction) {
        WmMaterialStock stock = new WmMaterialStock();

        validate(wmTransaction); //先效验业务传递的库存事务参数是否完整
        // 所有写过账入口都必须经过这里生成幂等键，禁止各业务方自行拼字符串。
        wmTransaction.setBizKey(buildBizKey(wmTransaction));
        fillTraceFields(wmTransaction);
        postingLockMapper.inventory(); //跨实例串行化过账，锁随外层业务事务释放
        // 锁内做幂等检查：同一业务重复提交（退避重试、双击、消息重投）直接返回既有事务，
        // 不再走库存增减，从根上避免重复记账。
        WmTransaction existingTxn = wmTransactionMapper.selectWmTransactionByBizKey(wmTransaction.getBizKey());
        if (existingTxn != null) {
            return existingTxn;
        }
        // 事务号在幂等检查之后独立取号（CodeSequenceService 为 REQUIRES_NEW 独立事务），
        // 避免重复提交消耗号段；取号本身不参与幂等判断。
        wmTransaction.setTxnCode(codeSequenceService.generateCode(UserConstants.CODE_RULE_TXN));
        initStock(wmTransaction,stock); //用库存事务来初始化一个MSD对象
        batchCheck(wmTransaction); //针对入库事务，根据物资批次管理属性，检查批次号参数是否传递
        checkAreaMixingRule(wmTransaction); //针对入库事务，检查库位混放规则
        boolean issueOut = "ISSUE".equals(wmTransaction.getSourceDocType())
                && UserConstants.TRANSACTION_TYPE_ITEM_ISSUE_OUT.equals(wmTransaction.getTransactionType())
                && Integer.valueOf(-1).equals(wmTransaction.getTransactionFlag());
        boolean vendorOut = "RTV".equals(wmTransaction.getSourceDocType())
                && UserConstants.TRANSACTION_TYPE_ITEM_RTV.equals(wmTransaction.getTransactionType())
                && Integer.valueOf(-1).equals(wmTransaction.getTransactionFlag());
        WmMaterialStock ms;
        if ((issueOut || vendorOut) && wmTransaction.getMaterialStockId() != null) {
            // 领料/退供只能扣减拣货明细引用的库存行，不能按维度重新选择另一条重复库存。
            ms = wmMaterialStockMapper.lockMaterialStockById(wmTransaction.getMaterialStockId());
            if (ms == null) throw new BussinessException("来源库存不存在，请刷新后重试");
        } else {
            ms = wmMaterialStockMapper.loadMaterialStockForUpdate(stock);
        }
        checkFrozen(ms,stock); //冻结检测

        // 在同一事务内先读当前结存（已加行锁），再按增量更新，保证并发下前后数量一致。
        BigDecimal delta = wmTransaction.getTransactionQuantity().multiply(new BigDecimal(wmTransaction.getTransactionFlag()));
        BigDecimal qtyBefore = ms != null && ms.getQuantityOnhand() != null ? ms.getQuantityOnhand() : BigDecimal.ZERO;
        BigDecimal qtyAfter = qtyBefore.add(delta);
        boolean mustNotBeNegative = issueOut || vendorOut || wmTransaction.isStorageCheckFlag();
        if (mustNotBeNegative && qtyAfter.compareTo(BigDecimal.ZERO) < 0) {
            throw new BussinessException("库存数量不足！");
        }

        if(ms != null){
            //MS已存在：按库存行增减，扣减时走条件更新防超卖
            stock.setMaterialStockId(ms.getMaterialStockId());
            applyDelta(stock.getMaterialStockId(), delta, mustNotBeNegative);
        }else {
            //MS不存在
            //TODO:需要为库存增加一个效验逻辑：同一个库位上不能放不同批次和属性的物资
            stock.setQuantityOnhand(qtyAfter);
            stock.setCreateTime(new Date());
            stock.setUpdateTime(new Date());
            try {
                wmMaterialStockMapper.insertWmMaterialStock(stock);
            } catch (DuplicateKeyException duplicate) {
                // stock_key 唯一冲突：并发下同维度库存行已被其他事务创建，重查后改为更新
                WmMaterialStock existing = wmMaterialStockMapper.loadMaterialStockForUpdate(stock);
                if (existing == null) {
                    throw duplicate;
                }
                stock.setMaterialStockId(existing.getMaterialStockId());
                qtyBefore = existing.getQuantityOnhand() != null ? existing.getQuantityOnhand() : BigDecimal.ZERO;
                qtyAfter = qtyBefore.add(delta);
                if (mustNotBeNegative && qtyAfter.compareTo(BigDecimal.ZERO) < 0) {
                    throw new BussinessException("库存数量不足！");
                }
                applyDelta(stock.getMaterialStockId(), delta, mustNotBeNegative);
            }
        }
        wmTransaction.setMaterialStockId(stock.getMaterialStockId());
        wmTransaction.setTransactionQuantity(delta);
        wmTransaction.setQtyBefore(qtyBefore);
        wmTransaction.setQtyAfter(qtyAfter);
        wmTransactionMapper.insertWmTransaction(wmTransaction);
        return wmTransaction;
    }

    /**
     * 按库存行增减数量；需要防止负库存时，扣减走条件更新（WHERE quantity_onhand + delta >= 0）。
     */
    private void applyDelta(Long materialStockId, BigDecimal delta, boolean mustNotBeNegative) {
        if (delta.signum() < 0 && mustNotBeNegative) {
            int rows = wmMaterialStockMapper.deductQuantityOnhandIfEnough(materialStockId, delta);
            if (rows == 0) {
                throw new BussinessException("库存数量不足！");
            }
        } else {
            wmMaterialStockMapper.addQuantityOnhand(materialStockId, delta);
        }
    }

    /**
     * 补全库存事务的追溯字段：来源入库单可反推 recpt_id；
     * workorder_id / inspection_id 由新主链调用方显式传入，老链路暂无值保持 NULL。
     */
    private void fillTraceFields(WmTransaction transaction) {
        if (transaction.getRecptId() == null
                && UserConstants.SOURCE_DOC_TYPE_ITEM_RECPT.equals(transaction.getSourceDocType())) {
            transaction.setRecptId(transaction.getSourceDocId());
        }
        // TODO 主链：生产入库/质检放行链路改造后，由 TxBean 直接携带 workorderId、inspectionId。
    }

    /**
     * 生成库存事务业务幂等键（唯一、可复现、不含时间戳）。
     *
     * <p>规范：{@code <事务类型>:<单据类型>:<单据ID>:<单据行ID>:<判别段>}</p>
     * <ul>
     *   <li>事务类型（transaction_type）区分出入方向与业务种类，如 ITEM_RECPT / ITEM_ISSUE_IN；</li>
     *   <li>单据类型 + 单据ID + 单据行ID 定位到唯一业务行；</li>
     *   <li>判别段：TrxBean 带明细ID时直接用它（入库单/产出单的一行可拆多条明细）；
     *       没有明细ID时用“物料|批次|仓库|库区|库位|数量”指纹，
     *       保证领料/调拨等一行拆多条明细时 key 不冲突。</li>
     * </ul>
     *
     * <p><b>例外</b>：当前 {@code transaction_type} 取值域全部是业务过账（入库/出库/调拨/领料/产出/销售/退料），
     * 没有“纯查询/纯调整”类型，因此不做任何豁免，全部参与幂等去重。
     * 若未来新增纯查询或允许重复调整的类型，必须先在此显式排除，不能默认放开。</p>
     *
     * @return 幂等键；手工补录等缺少来源单据行的场景返回 null（不参与去重）
     */
    private String buildBizKey(WmTransaction tx) {
        if (tx.getTransactionType() == null || tx.getSourceDocLineId() == null) {
            return null;
        }
        StringBuilder key = new StringBuilder();
        key.append(tx.getTransactionType())
           .append(':').append(nullSafe(tx.getSourceDocType()))
           .append(':').append(nullSafe(tx.getSourceDocId()))
           .append(':').append(tx.getSourceDocLineId());
        if (tx.getSourceDocDetailId() != null) {
            key.append(':').append(tx.getSourceDocDetailId());
        } else {
            key.append(":D")
               .append(nullSafe(tx.getItemId())).append('|')
               .append(nullSafe(tx.getBatchId())).append('|')
               .append(nullSafe(tx.getWarehouseId())).append('|')
               .append(nullSafe(tx.getLocationId())).append('|')
               .append(nullSafe(tx.getAreaId())).append('|')
               .append(normalizeQty(tx.getTransactionQuantity()));
        }
        return key.toString();
    }

    private String nullSafe(Object value) {
        return value == null ? "-" : value.toString();
    }

    /**
     * 数量归一化：去掉无意义的尾零，保证同一数值在重试时得到相同的字符串。
     */
    private String normalizeQty(BigDecimal qty) {
        return qty == null ? "-" : qty.stripTrailingZeros().toPlainString();
    }


    private void validate(WmTransaction transaction){
        if(StringUtils.isNull(transaction.getTransactionType())){
            throw new BussinessException("库存事务类型不能为空");
        }

        if(StringUtils.isNull(transaction.getTransactionQuantity())){
            throw new BussinessException("事务数量不能为空");
        }

        if (transaction.getTransactionQuantity().signum() <= 0) {
            throw new BussinessException("事务数量必须大于0");
        }
        if (transaction.getTransactionFlag() == null || Math.abs(transaction.getTransactionFlag()) != 1) {
            throw new BussinessException("库存事务方向无效");
        }
        if(StringUtils.isNull(transaction.getSourceDocCode())){
            throw new BussinessException("来源单据号不能为空");
        }

        if(StringUtils.isNull(transaction.getSourceDocLineId())){
            throw new BussinessException("来源单据行ID不能为空");
        }

        if(StringUtils.isNull(transaction.getTransactionDate())){
            transaction.setTransactionDate(new Date());
        }
    }


    public void initStock(WmTransaction transaction,WmMaterialStock stock){

        if(StringUtils.isNotNull(transaction.getMaterialStockId())){
            WmMaterialStock st = wmMaterialStockMapper.selectWmMaterialStockByMaterialStockId(transaction.getMaterialStockId());
            if (st == null) throw new BussinessException("来源库存不存在，请刷新后重试");
            if (transaction.getItemId() != null && !transaction.getItemId().equals(st.getItemId())) throw new BussinessException("库存与物料不一致");
            BeanUtils.copyProperties(st,stock);
        }else{
            MdItem item =mdItemMapper.selectMdItemById(transaction.getItemId());
            if (item == null) throw new BussinessException("物料不存在");
            stock.setItemTypeId(item.getItemTypeId());
            stock.setItemId(transaction.getItemId());
            stock.setItemCode(transaction.getItemCode());
            stock.setItemName(transaction.getItemName());
            stock.setSpecification(transaction.getSpecification());
            stock.setUnitOfMeasure(transaction.getUnitOfMeasure());
            stock.setUnitName(transaction.getUnitName());
            stock.setBatchId(transaction.getBatchId());
            stock.setBatchCode(transaction.getBatchCode());
            stock.setWarehouseId(transaction.getWarehouseId());
            stock.setWarehouseCode(transaction.getWarehouseCode());
            stock.setWarehouseName(transaction.getWarehouseName());
            stock.setLocationId(transaction.getLocationId());
            stock.setLocationCode(transaction.getLocationCode());
            stock.setLocationName(transaction.getLocationName());
            if(StringUtils.isNotNull(transaction.getAreaId())){
                stock.setAreaId(transaction.getAreaId());
                stock.setAreaCode(transaction.getAreaCode());
                stock.setAreaName(transaction.getAreaName());
            }
            //使用库存事务日期初始化入库日期
            //一般在入库的时候才会涉及到materialStock的新增，出库的时候都是出的现有库存
            if(StringUtils.isNotNull(transaction.getRecptDate())){
                stock.setRecptDate(transaction.getRecptDate());
            }else{
                stock.setRecptDate(new Date());
            }

            //根据batchId更新batchCode，或者根据batchCode更新batchId
            if(StringUtils.isNotNull(transaction.getBatchId()) && StringUtils.isNull(transaction.getBatchCode())){
                WmBatch batch =wmBatchMapper.selectWmBatchByBatchId(transaction.getBatchId());
                if(batch!=null){
                    stock.setBatchCode(batch.getBatchCode());
                }
            }
            if(StringUtils.isNotNull(transaction.getBatchCode()) && StringUtils.isNull(transaction.getBatchId())){
                WmBatch batch =wmBatchMapper.selectWmBatchByBatchCode(transaction.getBatchCode());
                if(batch!=null){
                    stock.setBatchId(batch.getBatchId());
                }
            }
        }
    }

    /**
     * 检查库存冻结情况
     * @param ms
     */
    private void checkFrozen(WmMaterialStock ms,WmMaterialStock org){
        //检查仓库冻结
        WmWarehouse warehouse = wmWarehouseService.selectWmWarehouseByWarehouseId(org.getWarehouseId());
        if (warehouse == null) throw new BussinessException("仓库、库区或库位不存在，请核对库存位置");
        if(UserConstants.YES.equals(warehouse.getFrozenFlag())){
            throw new BussinessException("仓库"+warehouse.getWarehouseName()+"已被冻结！");
        }
        //检查库区冻结
        WmStorageLocation location = wmStorageLocationService.selectWmStorageLocationByLocationId(org.getLocationId());
        if (location == null) throw new BussinessException("仓库、库区或库位不存在，请核对库存位置");
        if(UserConstants.YES.equals(location.getFrozenFlag())){
            throw new BussinessException("库区"+location.getLocationName()+"已被冻结！");
        }
        //检查库位冻结
        WmStorageArea area = wmStorageAreaService.selectWmStorageAreaByAreaId(org.getAreaId());
        if (area == null) throw new BussinessException("仓库、库区或库位不存在，请核对库存位置");
        if(UserConstants.YES.equals(area.getFrozenFlag())){
            throw new BussinessException("库位"+area.getAreaName()+"已被冻结！");
        }
        //检查具体的MS冻结
        if(ms!=null && StringUtils.isNotNull(ms.getMaterialStockId())){
            if(UserConstants.YES.equals(ms.getFrozenFlag())){
                throw new BussinessException(new StringBuilder("存放于").append(ms.getWarehouseName()).append("/")
                        .append(ms.getLocationName()).append("/").append(ms.getAreaName()).append("下的")
                        .append(ms.getItemName()).append("已被冻结！").toString());
            }
        }
    }

    /**
     * 库位的混放策略校验
     * @param transaction
     */
    private void checkAreaMixingRule(WmTransaction transaction){
        if(transaction.getTransactionFlag() == 1){
            String checkResult = wmStorageAreaService.checkMatrialAndBatchMixing(transaction.getAreaId(),transaction.getItemId(),transaction.getBatchId());
            if(UserConstants.AREA_MIXING_CHECK_RESULT_NO_MATERIAL.equals(checkResult)){
                throw new BussinessException("库位"+transaction.getAreaName()+"不允许物资混放，请选择其他库位！！");
            }

            if(UserConstants.AREA_MIXING_CHECK_RESULT_NO_BATCH.equals(checkResult)){
                throw new BussinessException("库位"+transaction.getAreaName()+"不允许批次混放，请选择其他库位！");
            }
        }
    }


    /**
     * 批次号检查
     * 对于启用了批次管理的物资，进行入库时需要检查是否传递了批次号属性
     * @param transaction
     */
    private void batchCheck(WmTransaction transaction){
        if(transaction.getTransactionFlag() == 1){
            MdItem item = mdItemMapper.selectMdItemById(transaction.getItemId());
            if(UserConstants.YES.equals(item.getBatchFlag())){
                if(StringUtils.isNull(transaction.getBatchCode())){
                    throw new BussinessException("当前物资启用了批次管理，批次号不能为空！");
                }
            }
        }
    }


    /**
     * 查询库存事务
     * 
     * @param transactionId 库存事务主键
     * @return 库存事务
     */
    @Override
    public WmTransaction selectWmTransactionByTransactionId(Long transactionId)
    {
        return wmTransactionMapper.selectWmTransactionByTransactionId(transactionId);
    }

    /**
     * 查询库存事务列表
     * 
     * @param wmTransaction 库存事务
     * @return 库存事务
     */
    @Override
    @DataSource(DataSourceType.SLAVE) // 仅历史流水列表与导出读从库，过账、幂等校验及单笔详情仍走主库。
    public List<WmTransaction> selectWmTransactionList(WmTransaction wmTransaction)
    {
        return wmTransactionMapper.selectWmTransactionList(wmTransaction);
    }

    /**
     * 新增库存事务
     * 
     * @param wmTransaction 库存事务
     * @return 结果
     */
    @Override
    public int insertWmTransaction(WmTransaction wmTransaction)
    {
        // 后台手工补录入口同样生成幂等键；已有同键记录时不重复插入。
        if (wmTransaction.getBizKey() == null) {
            wmTransaction.setBizKey(buildBizKey(wmTransaction));
        }
        if (wmTransaction.getBizKey() != null
                && wmTransactionMapper.selectWmTransactionByBizKey(wmTransaction.getBizKey()) != null) {
            return 0;
        }
        wmTransaction.setCreateTime(DateUtils.getNowDate());
        return wmTransactionMapper.insertWmTransaction(wmTransaction);
    }

    /**
     * 修改库存事务
     * 
     * @param wmTransaction 库存事务
     * @return 结果
     */
    @Override
    public int updateWmTransaction(WmTransaction wmTransaction)
    {
        wmTransaction.setUpdateTime(DateUtils.getNowDate());
        return wmTransactionMapper.updateWmTransaction(wmTransaction);
    }

    /**
     * 批量删除库存事务
     * 
     * @param transactionIds 需要删除的库存事务主键
     * @return 结果
     */
    @Override
    public int deleteWmTransactionByTransactionIds(Long[] transactionIds)
    {
        return wmTransactionMapper.deleteWmTransactionByTransactionIds(transactionIds);
    }

    /**
     * 删除库存事务信息
     * 
     * @param transactionId 库存事务主键
     * @return 结果
     */
    @Override
    public int deleteWmTransactionByTransactionId(Long transactionId)
    {
        return wmTransactionMapper.deleteWmTransactionByTransactionId(transactionId);
    }
}
