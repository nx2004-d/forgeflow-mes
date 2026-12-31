package com.forgeflow.mes.pro.controller.mobile;

import org.springframework.security.access.prepost.PreAuthorize;
import com.forgeflow.common.core.controller.BaseController;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.core.page.TableDataInfo;
import com.forgeflow.mes.pro.domain.ProWorkorder;
import com.forgeflow.mes.pro.service.IProWorkorderService;
import io.swagger.annotations.Api;
import io.swagger.annotations.ApiOperation;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * @author ForgeFlow contributors
 * @description
 * @date 2025/3/26
 */
@Api("生产工单")
@RestController
@RequestMapping("/mobile/pro/workorder")
public class ProWorkorderMobController extends BaseController {

    @Autowired
    private IProWorkorderService proWorkorderService;

    /**
     * 查询生产工单列表
     */
    @ApiOperation("生产工单列表查询接口（分页）")
    @PreAuthorize("@ss.hasPermi('mes:pro:workorder:list')")
    @GetMapping("/list")
    public TableDataInfo list(ProWorkorder proWorkorder)
    {
        startPage();
        List<ProWorkorder> list = proWorkorderService.selectProWorkorderList(proWorkorder);
        return getDataTable(list);
    }


    /**
     * 查询生产工单列表
     */
    @ApiOperation("生产工单列表查询接口（不分页）")
    @PreAuthorize("@ss.hasPermi('mes:pro:workorder:list')")
    @GetMapping("/listWithoutPage")
    public AjaxResult listWithoutPage(ProWorkorder proWorkorder)
    {
        List<ProWorkorder> list = proWorkorderService.selectProWorkorderList(proWorkorder);
        return AjaxResult.success(list);
    }

}
