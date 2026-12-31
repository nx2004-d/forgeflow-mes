package com.forgeflow.mes.badge.controller;

import com.github.pagehelper.PageHelper;
import com.github.pagehelper.PageInfo;
import com.forgeflow.common.annotation.Log;
import com.forgeflow.common.core.controller.BaseController;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.enums.BusinessType;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.StringUtils;
import com.forgeflow.mes.badge.domain.BadgeMiniManagerSummary;
import com.forgeflow.mes.badge.domain.BadgeOrderProgressBoard;
import com.forgeflow.mes.badge.mapper.BadgeMiniManagerMapper;
import com.forgeflow.mes.badge.service.IBadgeOrderProgressService;
import com.forgeflow.mes.pro.domain.ProFeedback;
import com.forgeflow.mes.pro.domain.ProWorkorder;
import com.forgeflow.mes.pro.service.IProFeedbackService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Compact management APIs used by the FORGEFLOW mobile client.
 */
@RestController
@RequestMapping("/badge/mini/manager")
public class BadgeMiniManagerController extends BaseController
{
    private static final String MOBILE_SCAN_TAG = "FORGEFLOW_MOBILE_SCAN";

    @Autowired
    private IBadgeOrderProgressService orderProgressService;

    @Autowired
    private BadgeMiniManagerMapper managerMapper;

    @Autowired
    private IProFeedbackService feedbackService;

    @PreAuthorize("@ss.hasPermi('badge:progress:board')")
    @GetMapping("/board")
    @org.springframework.transaction.annotation.Transactional(readOnly = true)
    public AjaxResult board(@RequestParam(value = "pageNum", defaultValue = "1") Integer pageNum,
                            @RequestParam(value = "pageSize", defaultValue = "10") Integer pageSize,
                            @RequestParam(value = "orderNo", required = false) String orderNo,
                            @RequestParam(value = "orderTitle", required = false) String orderTitle,
                            @RequestParam(value = "customerName", required = false) String customerName,
                            @RequestParam(value = "status", required = false) String status)
    {
        int safePageNum = pageNum == null || pageNum < 1 ? 1 : pageNum;
        int safePageSize = pageSize == null || pageSize < 1 ? 10 : Math.min(pageSize, 50);
        ProWorkorder query = new ProWorkorder();
        query.setWorkorderCode(StringUtils.trim(orderNo));
        query.setWorkorderName(StringUtils.trim(orderTitle));
        query.setClientName(StringUtils.trim(customerName));
        query.setStatus(StringUtils.trim(status));
        query.getParams().put("excludeStatus", "CANCELED");

        PageHelper.startPage(safePageNum, safePageSize);
        BadgeOrderProgressBoard board = orderProgressService.selectBoard(query);
        BadgeMiniManagerSummary summary = managerMapper.selectOrderSummary(query);

        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("summary", summary);
        data.put("board", board);
        data.put("pageNum", safePageNum);
        data.put("pageSize", safePageSize);
        return AjaxResult.success(data);
    }

    @PreAuthorize("@ss.hasPermi('badge:progress:board')")
    @GetMapping("/records")
    public AjaxResult records(@RequestParam(value = "pageNum", defaultValue = "1") Integer pageNum,
                              @RequestParam(value = "pageSize", defaultValue = "20") Integer pageSize,
                              @RequestParam(value = "orderNo", required = false) String orderNo,
                              @RequestParam(value = "department", required = false) String department,
                              @RequestParam(value = "status", required = false) String status)
    {
        int safePageNum = pageNum == null || pageNum < 1 ? 1 : pageNum;
        int safePageSize = pageSize == null || pageSize < 1 ? 20 : Math.min(pageSize, 50);
        ProFeedback query = new ProFeedback();
        query.setWorkorderCode(StringUtils.trim(orderNo));
        query.setWorkstationName(StringUtils.trim(department));
        query.setStatus(StringUtils.trim(status));
        query.setAttr1(MOBILE_SCAN_TAG);

        PageHelper.startPage(safePageNum, safePageSize);
        List<ProFeedback> records = feedbackService.selectProFeedbackList(query);
        PageInfo<ProFeedback> page = new PageInfo<ProFeedback>(records);

        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("rows", records);
        data.put("total", page.getTotal());
        data.put("pageNum", safePageNum);
        data.put("pageSize", safePageSize);
        return AjaxResult.success(data);
    }

    @PreAuthorize("@ss.hasPermi('badge:progress:board') and @ss.hasPermi('mes:pro:feedback:remove')")
    @Log(title = "手机扫码记录", businessType = BusinessType.DELETE)
    @DeleteMapping("/records/{recordId}")
    public AjaxResult removeRecord(@PathVariable("recordId") Long recordId)
    {
        ProFeedback feedback = feedbackService.selectProFeedbackByRecordId(recordId);
        if (feedback == null || !MOBILE_SCAN_TAG.equals(feedback.getAttr1()))
        {
            throw new ServiceException("扫码记录不存在或不允许删除");
        }
        return toAjax(feedbackService.deleteProFeedbackByRecordIds(new Long[] { recordId }));
    }
}
