package com.forgeflow.mes.badge.controller;

import com.github.pagehelper.PageHelper;
import com.github.pagehelper.PageInfo;
import com.forgeflow.common.core.controller.BaseController;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.domain.BadgeScanReportRequest;
import com.forgeflow.mes.badge.domain.BadgeUserDepartment;
import com.forgeflow.mes.badge.service.BadgeScanReportService;
import com.forgeflow.mes.badge.service.BadgeMiniAccessService;
import com.forgeflow.mes.badge.service.IBadgeUserDepartmentService;
import com.forgeflow.mes.md.domain.MdWorkshop;
import com.forgeflow.mes.md.domain.MdWorkstation;
import com.forgeflow.mes.pro.domain.ProFeedback;
import com.forgeflow.mes.pro.mapper.ProFeedbackMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Authenticated employee APIs for the FORGEFLOW WeChat mini program.
 */
@RestController
@RequestMapping("/badge/mini")
public class BadgeMiniProgressController extends BaseController
{
    @Autowired
    private IBadgeUserDepartmentService userDepartmentService;

    @Autowired
    private BadgeScanReportService scanReportService;

    @Autowired
    private BadgeMiniAccessService accessService;

    @Autowired
    private ProFeedbackMapper feedbackMapper;

    @GetMapping("/me")
    public AjaxResult me()
    {
        LoginUser loginUser = SecurityUtils.getLoginUser();
        SysUser user = loginUser.getUser();
        List<BadgeUserDepartment> departments = userDepartmentService.selectByUserId(user.getUserId());
        Map<String, Object> userData = new LinkedHashMap<String, Object>();
        userData.put("userId", user.getUserId());
        userData.put("userName", user.getUserName());
        userData.put("nickName", user.getNickName());
        userData.put("avatar", user.getAvatar());

        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("user", userData);
        data.put("departments", departmentPayload(departments));
        data.put("access", accessService.buildAccessPayload(loginUser, !departments.isEmpty()));
        return AjaxResult.success(data);
    }

    @GetMapping("/order")
    public AjaxResult order(@RequestParam("orderNo") String orderNo)
    {
        requireReportingAccess();
        return scanReportService.order(orderNo);
    }

    @GetMapping("/report-departments")
    public AjaxResult reportDepartments()
    {
        LoginUser loginUser = SecurityUtils.getLoginUser();
        List<MdWorkshop> workshops = userDepartmentService.selectReportableWorkshops(
                loginUser.getUser().getUserId(),
                accessService.canReportAnyDepartment(loginUser));
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (MdWorkshop workshop : workshops)
        {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("departmentId", workshop.getWorkshopId());
            item.put("departmentCode", workshop.getWorkshopCode());
            item.put("departmentName", workshop.getWorkshopName());
            item.put("primary", false);
            result.add(item);
        }
        return AjaxResult.success(result);
    }

    @PostMapping("/report")
    public AjaxResult report(@RequestBody BadgeScanReportRequest request)
    {
        if (request == null)
        {
            return AjaxResult.error("请提交进度信息");
        }
        LoginUser loginUser = SecurityUtils.getLoginUser();
        SysUser user = loginUser.getUser();
        Long workshopId = request.getWorkshopId();
        MdWorkstation station = accessService.canReportAnyDepartment(loginUser)
                ? userDepartmentService.resolveEnabledWorkstation(workshopId)
                : userDepartmentService.resolveAuthorizedWorkstation(user.getUserId(), workshopId);
        request.setWorkstationId(station.getWorkstationId());

        BadgeScanReportService.Reporter reporter = new BadgeScanReportService.Reporter(
                user.getUserName(), user.getNickName(), "MINI_PROGRAM", "，请联系管理员删除原记录后再提交")
                .restrictToWorkshop(station.getWorkshopId());
        return scanReportService.report(request, reporter);
    }

    @GetMapping("/recent")
    public AjaxResult recent(@RequestParam(value = "pageNum", defaultValue = "1") Integer pageNum,
                             @RequestParam(value = "pageSize", defaultValue = "20") Integer pageSize)
    {
        SysUser user = SecurityUtils.getLoginUser().getUser();
        int safePageNum = pageNum == null || pageNum < 1 ? 1 : pageNum;
        int safePageSize = pageSize == null || pageSize < 1 ? 20 : Math.min(pageSize, 50);
        PageHelper.startPage(safePageNum, safePageSize);

        ProFeedback query = new ProFeedback();
        query.setRecordUser(user.getUserName());
        query.setFeedbackChannel("MINI_PROGRAM");
        List<ProFeedback> records = feedbackMapper.selectProFeedbackList(query);
        PageInfo<ProFeedback> page = new PageInfo<ProFeedback>(records);

        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("rows", records);
        data.put("total", page.getTotal());
        data.put("pageNum", safePageNum);
        data.put("pageSize", safePageSize);
        return AjaxResult.success(data);
    }

    private void requireReportingAccess()
    {
        LoginUser loginUser = SecurityUtils.getLoginUser();
        if (!accessService.canReportAnyDepartment(loginUser)
                && userDepartmentService.selectByUserId(loginUser.getUser().getUserId()).isEmpty())
        {
            throw new com.forgeflow.common.exception.ServiceException("当前账号尚未分配生产部门，请联系管理员");
        }
    }

    private List<Map<String, Object>> departmentPayload(List<BadgeUserDepartment> departments)
    {
        List<Map<String, Object>> result = new ArrayList<Map<String, Object>>();
        for (BadgeUserDepartment department : departments)
        {
            Map<String, Object> item = new LinkedHashMap<String, Object>();
            item.put("departmentId", department.getWorkshopId());
            item.put("departmentCode", department.getWorkshopCode());
            item.put("departmentName", department.getWorkshopName());
            item.put("primary", "Y".equals(department.getPrimaryFlag()));
            result.add(item);
        }
        return result;
    }
}
