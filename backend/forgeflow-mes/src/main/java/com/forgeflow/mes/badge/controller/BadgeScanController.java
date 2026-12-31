package com.forgeflow.mes.badge.controller;

import com.forgeflow.common.core.controller.BaseController;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.domain.BadgeScanReportRequest;
import com.forgeflow.mes.badge.service.BadgeScanReportService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Authenticated scan-and-report endpoints used by the Vue admin.
 */
@RestController
@RequestMapping("/badge/admin/scan")
public class BadgeScanController extends BaseController
{
    @Autowired
    private BadgeScanReportService scanReportService;

    @PreAuthorize("@ss.hasAnyPermi('mes:pro:feedback,badge:progress:board')")
    @GetMapping("/options")
    public AjaxResult options()
    {
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("workstations", scanReportService.enabledWorkstations());
        data.put("processes", scanReportService.enabledProcesses());
        return AjaxResult.success(data);
    }

    @PreAuthorize("@ss.hasAnyPermi('mes:pro:feedback,badge:progress:board')")
    @GetMapping("/order")
    public AjaxResult order(@RequestParam("orderNo") String orderNo)
    {
        return scanReportService.order(orderNo);
    }

    @PreAuthorize("@ss.hasAnyPermi('mes:pro:feedback,badge:progress:board')")
    @PostMapping("/report")
    public AjaxResult report(@RequestBody BadgeScanReportRequest request)
    {
        SysUser user = SecurityUtils.getLoginUser().getUser();
        BadgeScanReportService.Reporter reporter = new BadgeScanReportService.Reporter(
                user.getUserName(), user.getNickName(), "SCAN", "，请先删除原上传记录后再提交");
        return scanReportService.report(request, reporter);
    }
}
