package com.forgeflow.mes.wm.controller;

import java.util.List;
import javax.servlet.http.HttpServletResponse;

import com.forgeflow.common.constant.UserConstants;
import com.forgeflow.common.utils.StringUtils;
import com.forgeflow.mes.md.domain.MdItem;
import com.forgeflow.mes.md.service.IMdItemService;
import com.forgeflow.mes.wm.domain.WmStorageArea;
import com.forgeflow.mes.wm.domain.WmStorageLocation;
import com.forgeflow.mes.wm.domain.WmWarehouse;
import com.forgeflow.mes.wm.service.IWmStorageAreaService;
import com.forgeflow.mes.wm.service.IWmStorageLocationService;
import com.forgeflow.mes.wm.service.IWmWarehouseService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.forgeflow.common.annotation.Log;
import com.forgeflow.common.core.controller.BaseController;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.enums.BusinessType;
import com.forgeflow.mes.wm.domain.WmRtSalesLine;
import com.forgeflow.mes.wm.service.IWmRtSalesLineService;
import com.forgeflow.common.utils.poi.ExcelUtil;
import com.forgeflow.common.core.page.TableDataInfo;

/**
 * 产品销售退货行Controller
 * 
 * @author ForgeFlow contributors
 * @date 2022-10-06
 */
@RestController
@RequestMapping("/mes/wm/rtsalesline")
public class WmRtSalesLineController extends BaseController
{
    @Autowired
    private IWmRtSalesLineService wmRtSalesLineService;

    @Autowired
    private IMdItemService mdItemService;

    /**
     * 查询产品销售退货行列表
     */
    @PreAuthorize("@ss.hasPermi('mes:wm:rtsales:list')")
    @GetMapping("/list")
    public TableDataInfo list(WmRtSalesLine wmRtSalesLine)
    {
        startPage();
        List<WmRtSalesLine> list = wmRtSalesLineService.selectWmRtSalesLineList(wmRtSalesLine);
        return getDataTable(list);
    }

    /**
     * 查询产品销售退货行列表
     */
    @PreAuthorize("@ss.hasPermi('mes:wm:rtsales:list')")
    @GetMapping("/listWithDetail")
    public TableDataInfo listWithDetail(WmRtSalesLine wmRtSalesLine)
    {
        startPage();
        List<WmRtSalesLine> list = wmRtSalesLineService.selectWmRtSalesLineWithDetailList(wmRtSalesLine);
        return getDataTable(list);
    }

    /**
     * 导出产品销售退货行列表
     */
    @PreAuthorize("@ss.hasPermi('mes:wm:rtsales:export')")
    @Log(title = "产品销售退货行", businessType = BusinessType.EXPORT)
    @PostMapping("/export")
    public void export(HttpServletResponse response, WmRtSalesLine wmRtSalesLine)
    {
        List<WmRtSalesLine> list = wmRtSalesLineService.selectWmRtSalesLineList(wmRtSalesLine);
        ExcelUtil<WmRtSalesLine> util = new ExcelUtil<WmRtSalesLine>(WmRtSalesLine.class);
        util.exportExcel(response, list, "产品销售退货行数据");
    }

    /**
     * 获取产品销售退货行详细信息
     */
    @PreAuthorize("@ss.hasPermi('mes:wm:rtsales:query')")
    @GetMapping(value = "/{lineId}")
    public AjaxResult getInfo(@PathVariable("lineId") Long lineId)
    {
        return AjaxResult.success(wmRtSalesLineService.selectWmRtSalesLineByLineId(lineId));
    }

    /**
     * 新增产品销售退货行
     */
    @PreAuthorize("@ss.hasPermi('mes:wm:rtsales:add')")
    @Log(title = "产品销售退货行", businessType = BusinessType.INSERT)
    @PostMapping
    public AjaxResult add(@RequestBody WmRtSalesLine wmRtSalesLine)
    {

        //物资是否批次管理校验
        MdItem mdItem = mdItemService.selectMdItemById(wmRtSalesLine.getItemId());
        if(StringUtils.isNotNull(mdItem)){
            if(UserConstants.YES.equals(mdItem.getBatchFlag()) && StringUtils.isNull(wmRtSalesLine.getBatchId()) && StringUtils.isNull(wmRtSalesLine.getBatchCode()) ){
                return AjaxResult.error("当前物资启用了批次管理，请选择批次!");
            }
        }else{
            return AjaxResult.error("物资主数据不存在!");
        }

        wmRtSalesLine.setCreateBy(getUsername());
        return toAjax(wmRtSalesLineService.insertWmRtSalesLine(wmRtSalesLine));
    }

    /**
     * 修改产品销售退货行
     */
    @PreAuthorize("@ss.hasPermi('mes:wm:rtsales:edit')")
    @Log(title = "产品销售退货行", businessType = BusinessType.UPDATE)
    @PutMapping
    public AjaxResult edit(@RequestBody WmRtSalesLine wmRtSalesLine)
    {
        //物资是否批次管理校验
        MdItem mdItem = mdItemService.selectMdItemById(wmRtSalesLine.getItemId());
        if(StringUtils.isNotNull(mdItem)){
            if(UserConstants.YES.equals(mdItem.getBatchFlag()) && StringUtils.isNull(wmRtSalesLine.getBatchId()) && StringUtils.isNull(wmRtSalesLine.getBatchCode()) ){
                return AjaxResult.error("当前物资启用了批次管理，请选择批次!");
            }
        }else{
            return AjaxResult.error("物资主数据不存在!");
        }
        return toAjax(wmRtSalesLineService.updateWmRtSalesLine(wmRtSalesLine));
    }

    /**
     * 删除产品销售退货行
     */
    @PreAuthorize("@ss.hasPermi('mes:wm:rtsales:remove')")
    @Log(title = "产品销售退货行", businessType = BusinessType.DELETE)
	@DeleteMapping("/{lineIds}")
    public AjaxResult remove(@PathVariable Long[] lineIds)
    {
        return toAjax(wmRtSalesLineService.deleteWmRtSalesLineByLineIds(lineIds));
    }
}
