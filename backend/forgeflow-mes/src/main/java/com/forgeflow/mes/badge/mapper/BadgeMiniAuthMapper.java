package com.forgeflow.mes.badge.mapper;

import com.forgeflow.mes.badge.domain.BadgeMiniBindCode;
import com.forgeflow.mes.badge.domain.BadgeMiniBinding;
import org.apache.ibatis.annotations.Param;

import java.util.Date;

public interface BadgeMiniAuthMapper
{
    BadgeMiniBinding selectBindingByOpenId(String openId);

    BadgeMiniBinding selectBindingByUserId(Long userId);

    int insertBinding(BadgeMiniBinding binding);

    int updateLastLogin(@Param("bindingId") Long bindingId, @Param("lastLoginTime") Date lastLoginTime);

    int deleteBindingByUserId(Long userId);

    int deleteBindingByUserIds(Long[] userIds);

    BadgeMiniBindCode selectBindCodeByHash(String codeHash);

    int insertBindCode(BadgeMiniBindCode bindCode);

    int invalidateCodesByUserId(Long userId);

    int invalidateCodesByUserIds(Long[] userIds);

    int markCodeUsed(@Param("codeId") Long codeId, @Param("usedTime") Date usedTime);
}
