package com.forgeflow.mes.staff;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Read-only summary of open orders referencing the original production nodes. */
@RestController
@RequestMapping("/mes/staff/workshops")
@PreAuthorize("@ss.hasPermi('mes:md:workshop:list')")
public class StaffWorkshopImpactController {
    private final JdbcTemplate db;

    public StaffWorkshopImpactController(JdbcTemplate db) {
        this.db = db;
    }

    @GetMapping("/impact")
    public AjaxResult impact() {
        if (!Long.valueOf(1L).equals(SecurityUtils.getUserId())) {
            throw new ServiceException("工序关联在途订单检查仅限超级管理员", 403);
        }
        // Include open-order stage snapshots, including upcoming stages and excluding retired attempts.
        return AjaxResult.success(db.queryForList(
                "SELECT s.workshop_id AS workshopId, COUNT(DISTINCT s.workorder_id) AS relatedOrders, "
                + "COUNT(DISTINCT CASE WHEN s.stage_status NOT IN ('DONE','SKIPPED','CANCELED') "
                + "THEN s.workorder_id END) AS unfinishedOrders "
                + "FROM badge_order_stage s JOIN badge_order_flow f ON f.flow_id=s.flow_id "
                + "JOIN pro_workorder w ON w.workorder_id=s.workorder_id "
                + "WHERE f.flow_status IN ('ACTIVE','ON_HOLD','WAIT_CLOSE') "
                + "AND w.status NOT IN ('FINISHED','CANCELED') AND s.seq_no>0 "
                + "AND s.stage_status NOT IN ('SKIPPED','CANCELED') GROUP BY s.workshop_id"));
    }
}
