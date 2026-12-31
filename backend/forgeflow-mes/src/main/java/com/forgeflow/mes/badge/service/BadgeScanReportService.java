package com.forgeflow.mes.badge.service;

import com.forgeflow.common.constant.UserConstants;
import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.utils.DateUtils;
import com.forgeflow.common.utils.StringUtils;
import com.forgeflow.mes.badge.domain.BadgeScanReportRequest;
import com.forgeflow.mes.md.domain.MdWorkstation;
import com.forgeflow.mes.md.mapper.MdWorkstationMapper;
import com.forgeflow.mes.pro.domain.ProFeedback;
import com.forgeflow.mes.pro.domain.ProProcess;
import com.forgeflow.mes.pro.domain.ProWorkorder;
import com.forgeflow.mes.pro.mapper.ProFeedbackMapper;
import com.forgeflow.mes.pro.mapper.ProProcessMapper;
import com.forgeflow.mes.pro.mapper.ProWorkorderMapper;
import com.forgeflow.system.strategy.AutoCodeUtil;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared progress reporting rules for admin, public scan page and mini program.
 */
@Service
public class BadgeScanReportService
{
    private static final Long DEFAULT_ITEM_ID = 10022L;
    private static final String PROGRESS_STATUS_DONE = "DONE";
    private static final String PROGRESS_STATUS_IN_PROGRESS = "IN_PROGRESS";
    private static final String PROGRESS_STATUS_REWORK = "REWORK";
    private static final String FEEDBACK_STATUS_FINISHED = "FINISHED";
    private static final String FEEDBACK_STATUS_APPROVING = "APPROVING";
    private static final String FEEDBACK_STATUS_REWORK = "REWORK";

    @Autowired
    private com.forgeflow.mes.badge.mapper.BadgeOrderFlowMapper orderFlowMapper;

    @Autowired
    private ProWorkorderMapper workorderMapper;

    @Autowired
    private MdWorkstationMapper workstationMapper;

    @Autowired
    private ProProcessMapper processMapper;

    @Autowired
    private ProFeedbackMapper feedbackMapper;

    @Autowired
    private AutoCodeUtil autoCodeUtil;

    public List<MdWorkstation> enabledWorkstations()
    {
        MdWorkstation query = new MdWorkstation();
        query.setEnableFlag(UserConstants.YES);
        return workstationMapper.selectMdWorkstationList(query);
    }

    public List<ProProcess> enabledProcesses()
    {
        ProProcess query = new ProProcess();
        query.setEnableFlag(UserConstants.YES);
        return processMapper.selectProProcessList(query);
    }

    public AjaxResult order(String orderNo)
    {
        ProWorkorder order = selectOrderByNo(orderNo);
        if (order == null)
        {
            return AjaxResult.error("没有找到这个订单编号");
        }
        // All legacy lookup callers use this guard, including anonymous H5 and old mini endpoints.
        // The authenticated flow resolver applies order/department scope.
        if (orderFlowMapper.byOrder(order.getWorkorderId()) != null || orderFlowMapper.isHistorical(order.getWorkorderId()))
        {
            return AjaxResult.error(403, "请登录并使用新订单流转查询接口");
        }
        return AjaxResult.success(toOrderPayload(order));
    }

    public AjaxResult report(BadgeScanReportRequest request, Reporter reporter)
    {
        if (request == null)
        {
            return AjaxResult.error("请提交进度信息");
        }
        if (reporter == null || StringUtils.isBlank(reporter.getUserName()))
        {
            return AjaxResult.error("无法识别进度提交人");
        }

        ProWorkorder order = selectOrder(request);
        if (order == null)
        {
            return AjaxResult.error("订单不存在，请重新扫码或输入订单编号");
        }
        orderFlowMapper.requireLegacyOrder(order.getWorkorderId());
        if (UserConstants.ORDER_STATUS_PREPARE.equals(order.getStatus()))
        {
            return AjaxResult.error("订单尚未确认，暂时不能提交生产进度");
        }
        if (UserConstants.ORDER_STATUS_CANCELED.equals(order.getStatus()))
        {
            return AjaxResult.error("订单已取消，不能继续提交生产进度");
        }
        if (UserConstants.ORDER_STATUS_FINISHED.equals(order.getStatus()))
        {
            return AjaxResult.error("订单已完成，不能继续提交生产进度");
        }
        if (request.getWorkstationId() == null)
        {
            return AjaxResult.error("请选择本次上传所在的生产部门");
        }
        if (request.getQuantity() == null || BigDecimal.ZERO.compareTo(request.getQuantity()) >= 0)
        {
            return AjaxResult.error("上传数量必须大于 0");
        }
        if (order.getQuantity() != null && request.getQuantity().compareTo(order.getQuantity()) > 0)
        {
            return AjaxResult.error("上传数量不能超过订单数量 "
                    + order.getQuantity().stripTrailingZeros().toPlainString());
        }

        String feedbackStatus = toFeedbackStatus(request.getProgressStatus());
        if (feedbackStatus == null)
        {
            return AjaxResult.error("请选择正确的进度状态");
        }

        MdWorkstation station = workstationMapper.selectMdWorkstationByWorkstationId(request.getWorkstationId());
        if (station == null || !UserConstants.YES.equals(station.getEnableFlag()))
        {
            return AjaxResult.error("选择的生产部门不存在或已停用");
        }
        if (reporter.getAllowedWorkshopId() != null
                && !reporter.getAllowedWorkshopId().equals(station.getWorkshopId()))
        {
            return AjaxResult.error("当前账号无权在该生产部门提交进度");
        }

        ProProcess process = resolveProcess(station, request.getProcessId(), reporter.getUserName());
        String stationName = firstNonBlank(station.getWorkshopName(), station.getWorkstationName(), "当前生产部门");
        if (hasSubmittedStatus(order.getWorkorderId(), station.getWorkstationId(), feedbackStatus))
        {
            return duplicateResult(stationName, feedbackStatus, reporter.getDuplicateAdvice());
        }

        ProFeedback feedback = buildFeedback(request, order, station, process, feedbackStatus, reporter);
        try
        {
            if (feedbackMapper.insertProFeedback(feedback) <= 0)
            {
                return AjaxResult.error("进度上传失败");
            }
        }
        catch (DuplicateKeyException ex)
        {
            return duplicateResult(stationName, feedbackStatus, reporter.getDuplicateAdvice());
        }

        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("recordId", feedback.getRecordId());
        data.put("feedbackCode", feedback.getFeedbackCode());
        data.put("order", toOrderPayload(order));
        return AjaxResult.success("进度已上传", data);
    }

    private AjaxResult duplicateResult(String stationName, String status, String advice)
    {
        return AjaxResult.error("该订单在" + stationName + "已提交过“"
                + feedbackStatusLabel(status) + "”状态" + StringUtils.defaultString(advice));
    }

    private ProWorkorder selectOrder(BadgeScanReportRequest request)
    {
        if (request.getWorkorderId() != null)
        {
            return workorderMapper.selectProWorkorderByWorkorderId(request.getWorkorderId());
        }
        return selectOrderByNo(request.getOrderNo());
    }

    private ProWorkorder selectOrderByNo(String orderNo)
    {
        if (StringUtils.isBlank(orderNo))
        {
            return null;
        }
        ProWorkorder query = new ProWorkorder();
        query.setWorkorderCode(orderNo.trim());
        List<ProWorkorder> orders = workorderMapper.selectProWorkorderList(query);
        return orders == null || orders.isEmpty() ? null : orders.get(0);
    }

    private ProProcess resolveProcess(MdWorkstation station, Long requestProcessId, String operator)
    {
        Long processId = station.getProcessId() != null ? station.getProcessId() : requestProcessId;
        if (processId != null)
        {
            ProProcess process = processMapper.selectProProcessByProcessId(processId);
            if (process != null)
            {
                return process;
            }
        }

        String processName = firstNonBlank(station.getWorkshopName(), station.getWorkstationName(), "默认生产部门");
        ProProcess query = new ProProcess();
        query.setProcessName(processName);
        ProProcess process = processMapper.checkProcessNameUnique(query);
        if (process != null)
        {
            return process;
        }

        query = new ProProcess();
        query.setProcessCode(defaultProcessCode(station));
        process = processMapper.checkProcessCodeUnique(query);
        if (process != null)
        {
            return process;
        }

        process = new ProProcess();
        process.setProcessCode(defaultProcessCode(station));
        process.setProcessName(processName);
        process.setEnableFlag(UserConstants.YES);
        process.setRemark("由生产部门自动生成");
        process.setCreateBy(operator);
        process.setCreateTime(DateUtils.getNowDate());
        processMapper.insertProProcess(process);
        return process;
    }

    private String defaultProcessCode(MdWorkstation station)
    {
        return station.getWorkshopId() != null
                ? "DEPT-" + station.getWorkshopId()
                : "WS-" + station.getWorkstationId();
    }

    private boolean hasSubmittedStatus(Long workorderId, Long workstationId, String status)
    {
        ProFeedback query = new ProFeedback();
        query.setWorkorderId(workorderId);
        query.setWorkstationId(workstationId);
        query.setStatus(status);
        List<ProFeedback> feedbacks = feedbackMapper.selectProFeedbackList(query);
        return feedbacks != null && !feedbacks.isEmpty();
    }

    private ProFeedback buildFeedback(BadgeScanReportRequest request, ProWorkorder order,
                                      MdWorkstation station, ProProcess process, String status,
                                      Reporter reporter)
    {
        Date now = DateUtils.getNowDate();
        ProFeedback feedback = new ProFeedback();
        feedback.setFeedbackType("SELF");
        feedback.setFeedbackCode(nextFeedbackCode());
        feedback.setWorkstationId(station.getWorkstationId());
        feedback.setWorkstationCode(station.getWorkstationCode());
        feedback.setWorkstationName(station.getWorkstationName());
        feedback.setRouteId(0L);
        feedback.setProcessId(process.getProcessId());
        feedback.setProcessCode(process.getProcessCode());
        feedback.setProcessName(process.getProcessName());
        feedback.setWorkorderId(order.getWorkorderId());
        feedback.setWorkorderCode(order.getWorkorderCode());
        feedback.setWorkorderName(order.getWorkorderName());
        feedback.setItemId(order.getProductId() != null ? order.getProductId() : DEFAULT_ITEM_ID);
        feedback.setItemCode(firstNonBlank(order.getProductCode(), "CUSTOM-ORDER"));
        feedback.setItemName(firstNonBlank(order.getProductName(), order.getWorkorderName(), "Custom Order"));
        feedback.setSpecification(order.getProductSpc());
        feedback.setUnitOfMeasure(firstNonBlank(order.getUnitOfMeasure(), "PCS"));
        feedback.setUnitName(firstNonBlank(order.getUnitName(), "个"));
        feedback.setQuantity(order.getQuantity());
        feedback.setQuantityFeedback(request.getQuantity());
        feedback.setQuantityQualified(FEEDBACK_STATUS_FINISHED.equals(status)
                ? request.getQuantity() : BigDecimal.ZERO);
        feedback.setQuantityUnquanlified(BigDecimal.ZERO);
        feedback.setQuantityUncheck(BigDecimal.ZERO);
        feedback.setQuantityLaborScrap(BigDecimal.ZERO);
        feedback.setQuantityMaterialScrap(BigDecimal.ZERO);
        feedback.setQuantityOtherScrap(BigDecimal.ZERO);
        feedback.setUserName(reporter.getUserName());
        feedback.setNickName(firstNonBlank(reporter.getNickName(), reporter.getUserName()));
        feedback.setFeedbackChannel(reporter.getChannel());
        feedback.setFeedbackTime(now);
        feedback.setRecordUser(reporter.getUserName());
        feedback.setRecordNick(firstNonBlank(reporter.getNickName(), reporter.getUserName()));
        feedback.setStatus(status);
        feedback.setRemark(request.getRemark());
        feedback.setAttr1("FORGEFLOW_MOBILE_SCAN");
        feedback.setAttr2(request.getEvidenceUrls());
        feedback.setCreateBy(reporter.getUserName());
        feedback.setCreateTime(now);
        feedback.setUpdateBy(reporter.getUserName());
        feedback.setUpdateTime(now);
        return feedback;
    }

    private String toFeedbackStatus(String progressStatus)
    {
        if (PROGRESS_STATUS_DONE.equalsIgnoreCase(progressStatus))
        {
            return FEEDBACK_STATUS_FINISHED;
        }
        if (PROGRESS_STATUS_IN_PROGRESS.equalsIgnoreCase(progressStatus))
        {
            return FEEDBACK_STATUS_APPROVING;
        }
        if (PROGRESS_STATUS_REWORK.equalsIgnoreCase(progressStatus))
        {
            return FEEDBACK_STATUS_REWORK;
        }
        return null;
    }

    private String feedbackStatusLabel(String status)
    {
        if (FEEDBACK_STATUS_FINISHED.equals(status))
        {
            return "已完成";
        }
        if (FEEDBACK_STATUS_APPROVING.equals(status))
        {
            return "进行中";
        }
        if (FEEDBACK_STATUS_REWORK.equals(status))
        {
            return "返工";
        }
        return status;
    }

    private String nextFeedbackCode()
    {
        try
        {
            return autoCodeUtil.genSerialCode(UserConstants.FEEDBACK_CODE, "");
        }
        catch (Exception ex)
        {
            return "FB" + DateUtils.dateTimeNow("yyyyMMddHHmmssSSS");
        }
    }

    private Map<String, Object> toOrderPayload(ProWorkorder order)
    {
        Map<String, Object> data = new LinkedHashMap<String, Object>();
        data.put("workorderId", order.getWorkorderId());
        data.put("orderNo", order.getWorkorderCode());
        data.put("orderTitle", order.getWorkorderName());
        data.put("customerName", order.getClientName());
        data.put("quantity", order.getQuantity());
        data.put("unitName", firstNonBlank(order.getUnitName(), order.getUnitOfMeasure()));
        data.put("dueDate", order.getRequestDate());
        data.put("status", order.getStatus());
        return data;
    }

    private String firstNonBlank(String... values)
    {
        if (values != null)
        {
            for (String value : values)
            {
                if (StringUtils.isNotBlank(value))
                {
                    return value;
                }
            }
        }
        return null;
    }

    public static class Reporter
    {
        private String userName;
        private String nickName;
        private String channel;
        private String duplicateAdvice;
        private Long allowedWorkshopId;

        public Reporter(String userName, String nickName, String channel, String duplicateAdvice)
        {
            this.userName = userName;
            this.nickName = nickName;
            this.channel = channel;
            this.duplicateAdvice = duplicateAdvice;
        }

        public String getUserName()
        {
            return userName;
        }

        public String getNickName()
        {
            return nickName;
        }

        public String getChannel()
        {
            return channel;
        }

        public String getDuplicateAdvice()
        {
            return duplicateAdvice;
        }

        public Long getAllowedWorkshopId()
        {
            return allowedWorkshopId;
        }

        public Reporter restrictToWorkshop(Long allowedWorkshopId)
        {
            this.allowedWorkshopId = allowedWorkshopId;
            return this;
        }
    }
}
