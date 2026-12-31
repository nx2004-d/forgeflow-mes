package com.forgeflow.mes.badge.service;

import com.forgeflow.mes.badge.domain.BadgePublicLink;
import com.forgeflow.mes.badge.domain.BadgePublicOrder;

/**
 * Customer-facing badge progress service.
 */
public interface IBadgePublicService
{
    public BadgePublicOrder selectPublicOrderByToken(String token);

    public BadgePublicLink publishOrder(Long workorderId, String webOrigin, String apiBaseUrl, String createBy);

    public BadgePublicLink publishCard(Long cardId, String webOrigin, String apiBaseUrl, String createBy);
}
