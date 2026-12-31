package com.forgeflow.mes.badge.mapper;

import com.forgeflow.mes.badge.domain.BadgeMiniManagerSummary;
import com.forgeflow.mes.badge.domain.BadgeOrderProgressBoard;
import com.forgeflow.mes.pro.domain.ProWorkorder;
import java.util.List;
import org.apache.ibatis.annotations.Param;

public interface BadgeMiniManagerMapper
{
    BadgeMiniManagerSummary selectOrderSummary(ProWorkorder query);
    List<BadgeOrderProgressBoard.OrderRow> selectBoardOrders(ProWorkorder query);
    List<BadgeOrderProgressBoard.DepartmentProgress> selectStageProgress(@Param("orderIds") List<Long> orderIds);
}
