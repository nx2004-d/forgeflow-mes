package com.forgeflow.mes.badge.mapper;

import com.forgeflow.mes.badge.domain.BadgePublicToken;
import org.apache.ibatis.annotations.Param;

import java.util.Collection;

/**
 * Customer public token mapper.
 */
public interface BadgePublicTokenMapper
{
    public BadgePublicToken selectActiveTokenByToken(String token);

    public BadgePublicToken selectActiveTokenByCardId(Long cardId);

    public BadgePublicToken selectActiveTokenByWorkorderId(Long workorderId);

    public int insertBadgePublicToken(BadgePublicToken badgePublicToken);

    public int deleteByWorkorderIds(@Param("workorderIds") Collection<Long> workorderIds);
}
