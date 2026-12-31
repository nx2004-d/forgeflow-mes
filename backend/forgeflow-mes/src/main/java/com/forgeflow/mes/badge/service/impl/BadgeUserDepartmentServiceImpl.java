package com.forgeflow.mes.badge.service.impl;

import com.forgeflow.common.constant.UserConstants;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.DateUtils;
import com.forgeflow.common.utils.StringUtils;
import com.forgeflow.mes.badge.domain.BadgeUserDepartment;
import com.forgeflow.mes.badge.mapper.BadgeUserDepartmentMapper;
import com.forgeflow.mes.badge.service.IBadgeUserDepartmentService;
import com.forgeflow.mes.md.domain.MdWorkshop;
import com.forgeflow.mes.md.domain.MdWorkstation;
import com.forgeflow.mes.md.mapper.MdWorkshopMapper;
import com.forgeflow.mes.md.mapper.MdWorkstationMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class BadgeUserDepartmentServiceImpl implements IBadgeUserDepartmentService
{
    @Autowired
    private BadgeUserDepartmentMapper userDepartmentMapper;

    @Autowired
    private MdWorkshopMapper workshopMapper;

    @Autowired
    private MdWorkstationMapper workstationMapper;

    @Override
    public List<BadgeUserDepartment> selectByUserId(Long userId)
    {
        if (userId == null)
        {
            return new ArrayList<BadgeUserDepartment>();
        }
        return userDepartmentMapper.selectByUserId(userId);
    }

    @Override
    @Transactional
    public void replaceAssignments(Long userId, Long[] workshopIds, String operator)
    {
        if (userId == null || workshopIds == null)
        {
            return;
        }

        Set<Long> uniqueIds = new LinkedHashSet<Long>();
        for (Long workshopId : workshopIds)
        {
            if (workshopId == null)
            {
                continue;
            }
            MdWorkshop workshop = workshopMapper.selectMdWorkshopByWorkshopId(workshopId);
            if (workshop == null || !UserConstants.YES.equals(workshop.getEnableFlag()))
            {
                throw new ServiceException("选择的生产部门不存在或已停用");
            }
            uniqueIds.add(workshopId);
        }

        userDepartmentMapper.deleteByUserId(userId);
        if (uniqueIds.isEmpty())
        {
            return;
        }

        Date now = DateUtils.getNowDate();
        List<BadgeUserDepartment> items = new ArrayList<BadgeUserDepartment>();
        int index = 0;
        for (Long workshopId : uniqueIds)
        {
            BadgeUserDepartment item = new BadgeUserDepartment();
            item.setUserId(userId);
            item.setWorkshopId(workshopId);
            item.setPrimaryFlag(index == 0 ? UserConstants.YES : UserConstants.NO);
            item.setCreateBy(StringUtils.defaultIfEmpty(operator, "system"));
            item.setCreateTime(now);
            items.add(item);
            index++;
        }
        userDepartmentMapper.batchInsert(items);
    }

    @Override
    @Transactional
    public void deleteByUserIds(Long[] userIds)
    {
        if (userIds != null && userIds.length > 0)
        {
            userDepartmentMapper.deleteByUserIds(userIds);
        }
    }

    @Override
    public void enrichUsers(List<SysUser> users)
    {
        if (users == null || users.isEmpty())
        {
            return;
        }
        List<Long> userIds = users.stream()
                .map(SysUser::getUserId)
                .filter(id -> id != null)
                .collect(Collectors.toList());
        if (userIds.isEmpty())
        {
            return;
        }

        List<BadgeUserDepartment> assignments = userDepartmentMapper.selectByUserIds(userIds);
        Map<Long, List<BadgeUserDepartment>> byUser = new LinkedHashMap<Long, List<BadgeUserDepartment>>();
        for (BadgeUserDepartment assignment : assignments)
        {
            byUser.computeIfAbsent(assignment.getUserId(), key -> new ArrayList<BadgeUserDepartment>())
                    .add(assignment);
        }

        for (SysUser user : users)
        {
            List<BadgeUserDepartment> departments = byUser.get(user.getUserId());
            if (departments == null)
            {
                user.setProductionDeptIds(new Long[0]);
                user.setProductionDeptNames("");
                continue;
            }
            user.setProductionDeptIds(departments.stream()
                    .map(BadgeUserDepartment::getWorkshopId)
                    .toArray(Long[]::new));
            user.setProductionDeptNames(departments.stream()
                    .map(BadgeUserDepartment::getWorkshopName)
                    .collect(Collectors.joining("、")));
        }
    }

    @Override
    public MdWorkstation resolveAuthorizedWorkstation(Long userId, Long workshopId)
    {
        List<BadgeUserDepartment> assignments = selectByUserId(userId);
        if (assignments.isEmpty())
        {
            throw new ServiceException("当前账号尚未分配生产部门，请联系管理员");
        }

        Long selectedWorkshopId = workshopId;
        if (selectedWorkshopId == null)
        {
            if (assignments.size() > 1)
            {
                throw new ServiceException("当前账号可操作多个生产部门，请选择本次提交部门");
            }
            selectedWorkshopId = assignments.get(0).getWorkshopId();
        }

        boolean authorized = false;
        for (BadgeUserDepartment assignment : assignments)
        {
            if (selectedWorkshopId.equals(assignment.getWorkshopId()))
            {
                authorized = true;
                break;
            }
        }
        if (!authorized)
        {
            throw new ServiceException("当前账号无权在该生产部门提交进度");
        }

        return resolveEnabledWorkstation(selectedWorkshopId);
    }

    @Override
    public MdWorkstation resolveEnabledWorkstation(Long workshopId)
    {
        if (workshopId == null)
        {
            throw new ServiceException("请选择本次提交的生产部门");
        }

        MdWorkshop workshop = workshopMapper.selectMdWorkshopByWorkshopId(workshopId);
        if (workshop == null || !UserConstants.YES.equals(workshop.getEnableFlag()))
        {
            throw new ServiceException("选择的生产部门不存在或已停用");
        }

        MdWorkstation query = new MdWorkstation();
        query.setWorkshopId(workshopId);
        query.setEnableFlag(UserConstants.YES);
        List<MdWorkstation> stations = workstationMapper.selectMdWorkstationList(query);
        if (stations == null || stations.isEmpty())
        {
            throw new ServiceException("该生产部门没有可用的扫码入口，请联系管理员");
        }
        return stations.get(0);
    }

    @Override
    public List<MdWorkshop> selectReportableWorkshops(Long userId, boolean allDepartments)
    {
        Set<Long> assignedWorkshopIds = null;
        if (!allDepartments)
        {
            assignedWorkshopIds = selectByUserId(userId).stream()
                    .map(BadgeUserDepartment::getWorkshopId)
                    .collect(Collectors.toCollection(LinkedHashSet::new));
            if (assignedWorkshopIds.isEmpty())
            {
                return new ArrayList<MdWorkshop>();
            }
        }

        MdWorkshop workshopQuery = new MdWorkshop();
        workshopQuery.setEnableFlag(UserConstants.YES);
        List<MdWorkshop> workshops = workshopMapper.selectMdWorkshopList(workshopQuery);
        List<MdWorkshop> result = new ArrayList<MdWorkshop>();
        if (workshops == null)
        {
            return result;
        }

        for (MdWorkshop workshop : workshops)
        {
            if (workshop == null || workshop.getWorkshopId() == null)
            {
                continue;
            }
            if (!allDepartments && !assignedWorkshopIds.contains(workshop.getWorkshopId()))
            {
                continue;
            }

            MdWorkstation stationQuery = new MdWorkstation();
            stationQuery.setWorkshopId(workshop.getWorkshopId());
            stationQuery.setEnableFlag(UserConstants.YES);
            List<MdWorkstation> stations = workstationMapper.selectMdWorkstationList(stationQuery);
            if (stations != null && !stations.isEmpty())
            {
                result.add(workshop);
            }
        }
        return result;
    }
}
