package com.ktg.mes.optimization.controller;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.ktg.common.core.domain.AjaxResult;
import com.ktg.mes.optimization.graph.GraphReconciliationService;
import io.swagger.annotations.ApiOperation;

@RestController
@RequestMapping("/mes/optimization/graph/reconcile")
@PreAuthorize("@ss.hasPermi('mes:wm:salesorder:list')")
public class GraphReconciliationController
{
    private final GraphReconciliationService service;

    public GraphReconciliationController(GraphReconciliationService service)
    {
        this.service = service;
    }

    @GetMapping
    @ApiOperation("读取最近一次业务图谱对账结果，不扫描数据库")
    public AjaxResult latest()
    {
        return AjaxResult.success(service.latest());
    }

    @PostMapping
    @ApiOperation("只读核对业务图谱节点编码及关系方向、类型和端点")
    public AjaxResult check()
    {
        return AjaxResult.success(service.checkNow());
    }
}
