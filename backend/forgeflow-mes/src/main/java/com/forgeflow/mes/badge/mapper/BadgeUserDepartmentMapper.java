package com.forgeflow.mes.badge.mapper;

import com.forgeflow.mes.badge.domain.BadgeUserDepartment;
import org.apache.ibatis.annotations.Param;

import java.util.List;

public interface BadgeUserDepartmentMapper
{
    List<BadgeUserDepartment> selectByUserId(Long userId);

    List<BadgeUserDepartment> selectByUserIds(@Param("userIds") List<Long> userIds);

    int deleteByUserId(Long userId);

    int deleteByUserIds(Long[] userIds);

    int batchInsert(@Param("items") List<BadgeUserDepartment> items);
}
