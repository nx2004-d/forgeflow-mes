package com.forgeflow.mes.badge.service.impl;

import com.github.pagehelper.PageInfo;
import com.forgeflow.common.constant.UserConstants;
import com.forgeflow.common.utils.StringUtils;
import com.forgeflow.mes.badge.domain.BadgeOrderProgressBoard;
import com.forgeflow.mes.badge.service.IBadgeOrderProgressService;
import com.forgeflow.mes.md.domain.MdWorkshop;
import com.forgeflow.mes.md.domain.MdWorkstation;
import com.forgeflow.mes.md.mapper.MdWorkshopMapper;
import com.forgeflow.mes.md.mapper.MdWorkstationMapper;
import com.forgeflow.mes.pro.domain.ProCard;
import com.forgeflow.mes.pro.domain.ProCardProcess;
import com.forgeflow.mes.pro.domain.ProFeedback;
import com.forgeflow.mes.pro.domain.ProWorkorder;
import com.forgeflow.mes.pro.mapper.ProCardMapper;
import com.forgeflow.mes.pro.mapper.ProCardProcessMapper;
import com.forgeflow.mes.pro.mapper.ProFeedbackMapper;
import com.forgeflow.mes.badge.mapper.BadgeMiniManagerMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class BadgeOrderProgressServiceImpl implements IBadgeOrderProgressService
{
    private static final String STATUS_NOT_STARTED = "NOT_STARTED";
    private static final String STATUS_IN_PROGRESS = "IN_PROGRESS";
    private static final String STATUS_REWORK = "REWORK";
    private static final String STATUS_DONE = "DONE";

    @Autowired
    private BadgeMiniManagerMapper managerMapper;

    @Autowired
    private ProFeedbackMapper proFeedbackMapper;

    @Autowired
    private ProCardMapper proCardMapper;

    @Autowired
    private ProCardProcessMapper proCardProcessMapper;

    @Autowired
    private MdWorkshopMapper mdWorkshopMapper;

    @Autowired
    private MdWorkstationMapper mdWorkstationMapper;

    @Override
    public BadgeOrderProgressBoard selectBoard(ProWorkorder query)
    {
        query.getParams().put("factoryDate", factoryDay(Instant.now()));
        List<BadgeOrderProgressBoard.OrderRow> orders = managerMapper.selectBoardOrders(query);
        BadgeOrderProgressBoard board = new BadgeOrderProgressBoard();
        board.setTotal(new PageInfo<>(orders).getTotal());
        LinkedHashMap<Long, BadgeOrderProgressBoard.Department> departments = selectDepartments();
        LinkedHashMap<Long, BadgeOrderProgressBoard.OrderRow> rows = new LinkedHashMap<>();
        List<Long> legacyIds = new ArrayList<>(), flowIds = new ArrayList<>();
        for (BadgeOrderProgressBoard.OrderRow row : orders) {
            rows.put(row.getWorkorderId(), row);
            (row.getFlowStatus() == null ? legacyIds : flowIds).add(row.getWorkorderId());
        }
        if (!legacyIds.isEmpty()) {
            Map<Long, MdWorkstation> workstations = selectWorkstationMap();
            applyFeedback(rows, departments, workstations, legacyIds);
            applyCardProcesses(rows, departments, workstations, legacyIds);
        }
        if (!flowIds.isEmpty()) {
            for (BadgeOrderProgressBoard.DepartmentProgress cell : managerMapper.selectStageProgress(flowIds)) {
                BadgeOrderProgressBoard.OrderRow row = rows.get(cell.getWorkorderId());
                if (row == null || row.getFlowStatus() == null) continue;
                String key = String.valueOf(cell.getDepartmentId());
                if (row.getDepartmentProgress().containsKey(key)) key += ":" + cell.getStageId();
                row.getDepartmentProgress().put(key, cell);
            }
        }
        List<BadgeOrderProgressBoard.Department> departmentList = new ArrayList<>(departments.values());
        for (BadgeOrderProgressBoard.OrderRow row : orders) {
            row.setCurrentDepartment("未开始");
            row.setProgressPercent(0);
            if (row.getFlowStatus() == null) finalizeLegacyRow(row, departmentList);
            finalizeRow(row);
        }
        board.setDepartments(departmentList);
        board.setRows(new ArrayList<>(orders));
        return board;
    }

    static String factoryDay(Instant now) {
        return now.atZone(ZoneId.of("Asia/Shanghai")).toLocalDate().toString();
    }

    private LinkedHashMap<Long, BadgeOrderProgressBoard.Department> selectDepartments()
    {
        LinkedHashMap<Long, BadgeOrderProgressBoard.Department> departments =
                new LinkedHashMap<Long, BadgeOrderProgressBoard.Department>();
        List<MdWorkshop> workshops = mdWorkshopMapper.selectMdWorkshopList(new MdWorkshop());
        for (MdWorkshop workshop : workshops)
        {
            if (UserConstants.YES.equals(workshop.getEnableFlag()))
            {
                departments.put(workshop.getWorkshopId(), toDepartment(workshop));
            }
        }
        return departments;
    }

    private Map<Long, MdWorkstation> selectWorkstationMap()
    {
        Map<Long, MdWorkstation> result = new LinkedHashMap<Long, MdWorkstation>();
        List<MdWorkstation> workstations = mdWorkstationMapper.selectMdWorkstationList(new MdWorkstation());
        for (MdWorkstation workstation : workstations)
        {
            result.put(workstation.getWorkstationId(), workstation);
        }
        return result;
    }


    private BadgeOrderProgressBoard.Department toDepartment(MdWorkshop workshop)
    {
        BadgeOrderProgressBoard.Department department = new BadgeOrderProgressBoard.Department();
        department.setDepartmentId(workshop.getWorkshopId());
        department.setDepartmentCode(workshop.getWorkshopCode());
        department.setDepartmentName(workshop.getWorkshopName());
        department.setEnableFlag(workshop.getEnableFlag());
        department.setSortOrder(workshop.getSortOrder());
        return department;
    }

    private void applyFeedback(LinkedHashMap<Long, BadgeOrderProgressBoard.OrderRow> rowMap,
                               LinkedHashMap<Long, BadgeOrderProgressBoard.Department> departments,
                               Map<Long, MdWorkstation> workstationMap,
                               List<Long> workorderIds)
    {
        List<ProFeedback> feedbacks = proFeedbackMapper.selectByWorkorderIds(workorderIds);
        for (ProFeedback feedback : feedbacks)
        {
            BadgeOrderProgressBoard.OrderRow row = rowMap.get(feedback.getWorkorderId());
            if (row == null)
            {
                continue;
            }

            MdWorkstation workstation = workstationMap.get(feedback.getWorkstationId());
            BadgeOrderProgressBoard.Department department =
                    resolveDepartment(departments, workstation, feedback.getWorkstationName());
            BadgeOrderProgressBoard.DepartmentProgress cell = getCell(row, department);
            cell.setScanCount(cell.getScanCount() + 1);
            cell.setStartedAt(earliest(cell.getStartedAt(), feedback.getFeedbackTime(), feedback.getCreateTime()));
            Date statusTime = latest(feedback.getFeedbackTime(), feedback.getUpdateTime(), feedback.getCreateTime());
            String status;
            if ("FINISHED".equalsIgnoreCase(feedback.getStatus()))
            {
                cell.setCompletedAt(latest(cell.getCompletedAt(), feedback.getFeedbackTime(), feedback.getUpdateTime()));
                status = STATUS_DONE;
            }
            else if ("REWORK".equalsIgnoreCase(feedback.getStatus()))
            {
                status = STATUS_REWORK;
                row.setReworkOccurred(true);
            }
            else
            {
                status = STATUS_IN_PROGRESS;
            }
            if (updateStatus(cell, status, statusTime))
            {
                cell.setProcessName(firstNonBlank(feedback.getProcessName(), cell.getProcessName()));
                cell.setWorkstationName(firstNonBlank(feedback.getWorkstationName(), cell.getWorkstationName()));
                cell.setOperatorName(firstNonBlank(feedback.getNickName(), feedback.getUserName(), cell.getOperatorName()));
                cell.setQuantityReported(feedback.getQuantityFeedback());
                cell.setQuantityCompleted(feedback.getQuantityQualified());
            }
            cell.setLastUpdated(latest(cell.getLastUpdated(), feedback.getFeedbackTime(), feedback.getUpdateTime(), feedback.getCreateTime()));
        }
    }

    private void applyCardProcesses(LinkedHashMap<Long, BadgeOrderProgressBoard.OrderRow> rowMap,
                                    LinkedHashMap<Long, BadgeOrderProgressBoard.Department> departments,
                                    Map<Long, MdWorkstation> workstationMap,
                                    List<Long> orderIds)
    {
        for (Long orderId : orderIds)
        {
            BadgeOrderProgressBoard.OrderRow row = rowMap.get(orderId);
            if (row == null)
            {
                continue;
            }

            ProCard cardQuery = new ProCard();
            cardQuery.setWorkorderId(orderId);
            List<ProCard> cards = proCardMapper.selectProCardList(cardQuery);
            for (ProCard card : cards)
            {
                ProCardProcess processQuery = new ProCardProcess();
                processQuery.setCardId(card.getCardId());
                List<ProCardProcess> processes = proCardProcessMapper.selectProCardProcessList(processQuery);
                for (ProCardProcess process : processes)
                {
                    applyCardProcess(row, departments, workstationMap, process);
                }
            }
        }
    }

    private void applyCardProcess(BadgeOrderProgressBoard.OrderRow row,
                                  LinkedHashMap<Long, BadgeOrderProgressBoard.Department> departments,
                                  Map<Long, MdWorkstation> workstationMap,
                                  ProCardProcess process)
    {
        MdWorkstation workstation = workstationMap.get(process.getWorkstationId());
        BadgeOrderProgressBoard.Department department =
                resolveDepartment(departments, workstation, process.getWorkstationName());
        BadgeOrderProgressBoard.DepartmentProgress cell = getCell(row, department);
        cell.setScanCount(cell.getScanCount() + 1);
        cell.setStartedAt(earliest(cell.getStartedAt(), process.getInputTime()));
        cell.setCompletedAt(latest(cell.getCompletedAt(), process.getOutputTime()));
        Date statusTime = latest(process.getOutputTime(), process.getInputTime(), process.getUpdateTime(), process.getCreateTime());
        String status = null;

        if (process.getOutputTime() != null)
        {
            status = STATUS_DONE;
        }
        else if (process.getInputTime() != null)
        {
            status = STATUS_IN_PROGRESS;
        }
        if (status != null && updateStatus(cell, status, statusTime))
        {
            cell.setProcessName(firstNonBlank(process.getProcessName(), cell.getProcessName()));
            cell.setWorkstationName(firstNonBlank(process.getWorkstationName(), cell.getWorkstationName()));
            cell.setOperatorName(firstNonBlank(process.getNickName(), process.getUserName(), cell.getOperatorName()));
            cell.setQuantityReported(process.getQuantityInput());
            cell.setQuantityCompleted(process.getQuantityOutput());
        }
        cell.setLastUpdated(latest(cell.getLastUpdated(), process.getOutputTime(), process.getInputTime(), process.getUpdateTime(), process.getCreateTime()));
    }

    private BadgeOrderProgressBoard.Department resolveDepartment(
            LinkedHashMap<Long, BadgeOrderProgressBoard.Department> departments,
            MdWorkstation workstation,
            String fallbackWorkstationName)
    {
        if (workstation != null && workstation.getWorkshopId() != null)
        {
            BadgeOrderProgressBoard.Department department = departments.get(workstation.getWorkshopId());
            if (department == null)
            {
                department = new BadgeOrderProgressBoard.Department();
                department.setDepartmentId(workstation.getWorkshopId());
                department.setDepartmentCode(workstation.getWorkshopCode());
                department.setDepartmentName(firstNonBlank(workstation.getWorkshopName(), fallbackWorkstationName, "未分配部门"));
                department.setEnableFlag(workstation.getEnableFlag());
                department.setSortOrder(Long.MAX_VALUE);
                departments.put(department.getDepartmentId(), department);
            }
            return department;
        }

        Long unmappedId = -1L;
        BadgeOrderProgressBoard.Department department = departments.get(unmappedId);
        if (department == null)
        {
            department = new BadgeOrderProgressBoard.Department();
            department.setDepartmentId(unmappedId);
            department.setDepartmentCode("UNMAPPED");
            department.setDepartmentName("未分配部门");
            department.setEnableFlag(UserConstants.YES);
            department.setSortOrder(Long.MAX_VALUE);
            departments.put(unmappedId, department);
        }
        return department;
    }

    private BadgeOrderProgressBoard.DepartmentProgress getCell(BadgeOrderProgressBoard.OrderRow row,
                                                               BadgeOrderProgressBoard.Department department)
    {
        String key = String.valueOf(department.getDepartmentId());
        BadgeOrderProgressBoard.DepartmentProgress cell = row.getDepartmentProgress().get(key);
        if (cell == null)
        {
            cell = emptyCell(department);
            row.getDepartmentProgress().put(key, cell);
        }
        return cell;
    }

    private BadgeOrderProgressBoard.DepartmentProgress emptyCell(BadgeOrderProgressBoard.Department department)
    {
        BadgeOrderProgressBoard.DepartmentProgress cell = new BadgeOrderProgressBoard.DepartmentProgress();
        cell.setDepartmentId(department.getDepartmentId());
        cell.setDepartmentCode(department.getDepartmentCode());
        cell.setDepartmentName(department.getDepartmentName());
        cell.setStatus(STATUS_NOT_STARTED);
        cell.setScanCount(0);
        return cell;
    }

    static void finalizeRow(BadgeOrderProgressBoard.OrderRow row) {
        String flow = row.getFlowStatus();
        if (flow != null) {
            int done = 0;
            row.setCurrentDepartment("待核对当前工序");
            for (BadgeOrderProgressBoard.DepartmentProgress cell : row.getDepartmentProgress().values()) {
                if ("DONE".equals(cell.getStatus()) || "SKIPPED".equals(cell.getStatus())) done++;
                if (cell.getStageId().equals(row.getCurrentStageId())) {
                    row.setCurrentDepartment(cell.getDepartmentName() + " · " + stageLabel(cell.getStatus()));
                }
            }
            int count = row.getDepartmentProgress().size();
            row.setProgressPercent(count == 0 ? 0 : 100 * done / count);
        }
        if ("CANCELED".equals(row.getProductionStatus())) {
            row.setCurrentDepartment("已取消");
        } else if ("FINISHED".equals(row.getProductionStatus())) {
            row.setCurrentDepartment("SHIPPED".equals(flow) ? "已发货" : "CLOSED".equals(flow) ? "已关单" : "已完成");
            row.setProgressPercent(100);
        } else if ("WAIT_CLOSE".equals(flow)) {
            row.setCurrentDepartment("生产完成，待关单");
        } else if ("SAMPLE_HOLD".equals(flow)) {
            row.setCurrentDepartment("待样品确认或放行");
        } else if ("PENDING_REVIEW".equals(flow)) {
            row.setCurrentDepartment("生产资料待核");
        }
    }

    private static String stageLabel(String status) {
        switch (status) {
            case "WAIT_RECEIVE": return "待接收";
            case "IN_PROGRESS": return "进行中";
            case "REWORK_HOLD": return "返工待审批";
            case "ROUTE_HOLD": return "路线待核对";
            case "DONE": return "已完成";
            case "SKIPPED": return "已跳过";
            case "BLOCKED": return "未轮到";
            default: return "待核对";
        }
    }

    private void finalizeLegacyRow(BadgeOrderProgressBoard.OrderRow row,
                                   List<BadgeOrderProgressBoard.Department> departments)
    {
        BigDecimal score = BigDecimal.ZERO;
        BadgeOrderProgressBoard.DepartmentProgress current = null;
        BadgeOrderProgressBoard.DepartmentProgress lastTouched = null;

        for (BadgeOrderProgressBoard.Department department : departments)
        {
            BadgeOrderProgressBoard.DepartmentProgress cell = getCell(row, department);
            if (STATUS_DONE.equals(cell.getStatus()))
            {
                score = score.add(BigDecimal.ONE);
            }
            else if (STATUS_IN_PROGRESS.equals(cell.getStatus()))
            {
                score = score.add(new BigDecimal("0.5"));
                current = latestCell(current, cell);
            }
            else if (STATUS_REWORK.equals(cell.getStatus()))
            {
                score = score.add(new BigDecimal("0.5"));
                current = latestCell(current, cell);
            }

            lastTouched = latestCell(lastTouched, cell);
            row.setLastUpdated(latest(row.getLastUpdated(), cell.getLastUpdated(), cell.getStartedAt(), cell.getCompletedAt()));
        }

        if (current == null)
        {
            current = lastTouched;
        }
        if (current != null && !STATUS_NOT_STARTED.equals(current.getStatus()))
        {
            row.setCurrentDepartment(current.getDepartmentName());
        }

        if (!departments.isEmpty())
        {
            int percent = score.multiply(new BigDecimal("100"))
                    .divide(new BigDecimal(departments.size()), 0, BigDecimal.ROUND_HALF_UP)
                    .intValue();
            row.setProgressPercent(Math.min(100, percent));
        }
    }

    private BadgeOrderProgressBoard.DepartmentProgress latestCell(BadgeOrderProgressBoard.DepartmentProgress oldCell,
                                                                  BadgeOrderProgressBoard.DepartmentProgress newCell)
    {
        if (newCell == null || newCell.getLastUpdated() == null)
        {
            return oldCell;
        }
        if (oldCell == null || oldCell.getLastUpdated() == null || newCell.getLastUpdated().after(oldCell.getLastUpdated()))
        {
            return newCell;
        }
        return oldCell;
    }

    private boolean updateStatus(BadgeOrderProgressBoard.DepartmentProgress cell, String status, Date statusTime)
    {
        if (statusTime == null)
        {
            return false;
        }
        Date currentStatusTime = cell.getStatusUpdatedAt();
        if (currentStatusTime != null && statusTime.before(currentStatusTime))
        {
            return false;
        }
        cell.setStatus(status);
        cell.setStatusUpdatedAt(statusTime);
        if (!STATUS_DONE.equals(status))
        {
            cell.setCompletedAt(null);
        }
        return true;
    }


    private Date latest(Date... dates)
    {
        Date result = null;
        for (Date date : dates)
        {
            if (date != null && (result == null || date.after(result)))
            {
                result = date;
            }
        }
        return result;
    }

    private Date earliest(Date... dates)
    {
        Date result = null;
        for (Date date : dates)
        {
            if (date != null && (result == null || date.before(result)))
            {
                result = date;
            }
        }
        return result;
    }

    private String firstNonBlank(String... values)
    {
        for (String value : values)
        {
            if (StringUtils.isNotBlank(value))
            {
                return value;
            }
        }
        return null;
    }
}
