package com.forgeflow.mes.badge.service;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.mes.badge.domain.BadgeUserDepartment;
import com.forgeflow.mes.md.domain.MdWorkshop;
import com.forgeflow.mes.md.domain.MdWorkstation;

import java.util.List;

public interface IBadgeUserDepartmentService
{
    List<BadgeUserDepartment> selectByUserId(Long userId);

    void replaceAssignments(Long userId, Long[] workshopIds, String operator);

    void deleteByUserIds(Long[] userIds);

    void enrichUsers(List<SysUser> users);

    MdWorkstation resolveAuthorizedWorkstation(Long userId, Long workshopId);

    MdWorkstation resolveEnabledWorkstation(Long workshopId);

    List<MdWorkshop> selectReportableWorkshops(Long userId, boolean allDepartments);
}
