package com.forgeflow.mes.badge.service;

import com.forgeflow.mes.badge.domain.BadgeOrderProgressBoard;
import com.forgeflow.mes.pro.domain.ProWorkorder;

public interface IBadgeOrderProgressService
{
    public BadgeOrderProgressBoard selectBoard(ProWorkorder query);
}
