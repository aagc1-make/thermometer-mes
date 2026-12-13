package com.ktg.mes.dv.controller;

import com.ktg.common.annotation.Log;
import com.ktg.common.cache.MesCacheManager;
import com.ktg.common.constant.HttpStatus;
import com.ktg.common.constant.UserConstants;
import com.ktg.common.core.controller.BaseController;
import com.ktg.common.core.domain.AjaxResult;
import com.ktg.common.core.domain.entity.SysUser;
import com.ktg.common.core.page.TableDataInfo;
import com.ktg.common.enums.BusinessType;
import com.ktg.common.utils.SecurityUtils;
import com.ktg.common.utils.poi.ExcelUtil;
import com.ktg.mes.dv.domain.DvMachinery;
import com.ktg.mes.dv.service.IDvMachineryService;
import com.ktg.mes.optimization.push.ScreenEventPublisher;
import com.ktg.mes.wm.utils.WmBarCodeUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.util.List;

/**
 * 设备Controller
 *
 * @author yinjinlu
 * @date 2022-05-08
 */
@RestController
@RequestMapping("/mes/dv/machinery")
public class DvMachineryController extends BaseController
{
    /** 设备台账属高频主数据，读多写少，走两级缓存（CACHE-01） */
    private static final String CACHE_NAME = "dv_machinery_list";

    /** 缓存有效期（秒），写操作会主动失效 */
    private static final long CACHE_TTL_SECONDS = 300L;

    @Autowired
    private IDvMachineryService dvMachineryService;

    @Autowired
    private WmBarCodeUtil wmBarCodeUtil;

    @Autowired
    private MesCacheManager mesCacheManager;

    @Autowired
    private ScreenEventPublisher screenEventPublisher;

    /** 大屏事件：设备台账变化（UI-02） */
    private void notifyScreen(String action, DvMachinery dvMachinery)
    {
        screenEventPublisher.publish("machinery", action, "machineryCode",
                dvMachinery == null ? null : dvMachinery.getMachineryCode());
    }

    /**
     * 查询设备列表
     */
    @GetMapping("/list")
    public TableDataInfo list(DvMachinery dvMachinery, HttpServletRequest request)
    {
        String queryString = request.getQueryString();
        String key = (queryString == null || queryString.isEmpty()) ? "default" : queryString;
        return mesCacheManager.get(CACHE_NAME, key, CACHE_TTL_SECONDS, () -> {
            startPage();
            List<DvMachinery> list = dvMachineryService.selectDvMachineryList(dvMachinery);
            return getDataTable(list);
        });
    }

    /**
     * 失效设备台账列表缓存（CACHE-03：事务提交后双删，500ms 后补偿删除一次）
     */
    private void evictListCache()
    {
        mesCacheManager.clearAfterCommit(CACHE_NAME);
    }

    /**
     * 导出设备列表
     */
    @PreAuthorize("@ss.hasPermi('mes:dv:machinery:export')")
    @Log(title = "设备", businessType = BusinessType.EXPORT)
    @PostMapping("/export")
    public void export(HttpServletResponse response, DvMachinery dvMachinery)
    {
        List<DvMachinery> list = dvMachineryService.selectDvMachineryList(dvMachinery);
        ExcelUtil<DvMachinery> util = new ExcelUtil<DvMachinery>(DvMachinery.class);
        util.exportExcel(response, list, "设备数据");
    }

    /**
     * 获取设备详细信息
     */
    @PreAuthorize("@ss.hasPermi('mes:dv:machinery:query')")
    @GetMapping(value = "/{machineryId}")
    public AjaxResult getInfo(@PathVariable("machineryId") Long machineryId)
    {
        return AjaxResult.success(dvMachineryService.selectDvMachineryByMachineryId(machineryId));
    }

    /**
     * 新增设备
     */
    @PreAuthorize("@ss.hasPermi('mes:dv:machinery:add')")
    @Log(title = "设备", businessType = BusinessType.INSERT)
    @PostMapping
    public AjaxResult add(@RequestBody DvMachinery dvMachinery)
    {
        if(UserConstants.NOT_UNIQUE.equals(dvMachineryService.checkRecptCodeUnique(dvMachinery))){
            return  AjaxResult.error("编号已存在！");
        }
        AjaxResult result = dvMachineryService.insertDvMachinery(dvMachinery);
        evictListCache();
        if (Integer.valueOf(HttpStatus.SUCCESS).equals(result.get(AjaxResult.CODE_TAG)))
        {
            notifyScreen("add", dvMachinery);
        }
        return result;
    }

    /**
     * 修改设备
     */
    @PreAuthorize("@ss.hasPermi('mes:dv:machinery:edit')")
    @Log(title = "设备", businessType = BusinessType.UPDATE)
    @PutMapping
    public AjaxResult edit(@RequestBody DvMachinery dvMachinery)
    {
        if(UserConstants.NOT_UNIQUE.equals(dvMachineryService.checkRecptCodeUnique(dvMachinery))){
            return  AjaxResult.error("编号已存在！");
        }
        AjaxResult result = dvMachineryService.updateDvMachinery(dvMachinery);
        evictListCache();
        if (Integer.valueOf(HttpStatus.SUCCESS).equals(result.get(AjaxResult.CODE_TAG)))
        {
            notifyScreen("edit", dvMachinery);
        }
        return result;
    }

    /**
     * 删除设备
     */
    @PreAuthorize("@ss.hasPermi('mes:dv:machinery:remove')")
    @Log(title = "设备", businessType = BusinessType.DELETE)
	@DeleteMapping("/{machineryIds}")
    public AjaxResult remove(@PathVariable Long[] machineryIds)
    {
        int rows = dvMachineryService.deleteDvMachineryByMachineryIds(machineryIds);
        evictListCache();
        if (rows > 0)
        {
            notifyScreen("remove", null);
        }
        return toAjax(rows);
    }

    /**
     * 依据上传的文件批量更新或新增设备
     */
    @PreAuthorize("@ss.hasPermi('mes:dv:machinery:import')")
    @Log(title = "设备", businessType = BusinessType.IMPORT)
    @PostMapping("/importData")
    public AjaxResult importData(MultipartFile file,
                                 @RequestParam(name = "updateSupport", defaultValue = "false") boolean updateSupport) throws Exception {
        ExcelUtil<DvMachinery> util = new ExcelUtil<>(DvMachinery.class);
        List<DvMachinery> dvMachineryList = util.importExcel(file.getInputStream());
        String operName = SecurityUtils.getUsername();
        String message = dvMachineryService.importMachinery(dvMachineryList, updateSupport, operName);
        evictListCache();
        notifyScreen("import", null);
        return AjaxResult.success(message);
    }

    @PostMapping("/importTemplate")
    public void importTemplate(HttpServletResponse response)
    {
        ExcelUtil<DvMachinery> util = new ExcelUtil<DvMachinery>(DvMachinery.class);
        util.importTemplateExcel(response, "设备台账");
    }

}
