package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.order.quality.QualityLots;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
public class OperationsMetricsController {
    private final JdbcTemplate db;
    private final OperationsInsightService insights;

    public OperationsMetricsController(JdbcTemplate db,OperationsInsightService insights) {
        this.db = db;
        this.insights = insights;
    }

    @GetMapping("/mes/operations/metrics")
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public AjaxResult metrics(@RequestParam(value = "from", defaultValue = "") String from,
                              @RequestParam(value = "to", defaultValue = "") String to,
                              @RequestParam(value = "page", defaultValue = "1") int page) {
        if (!SecurityUtils.isAdmin(SecurityUtils.getUserId())) {
            throw new ServiceException("仅管理员可查看运营指标", 403);
        }
        String now = db.queryForObject("SELECT DATE_FORMAT(" + WorkshopTime.NOW + ",'%Y-%m-%d %H:%i:%s')", String.class);
        LocalDate today = LocalDate.parse(now.substring(0, 10));
        LocalDate last = WorkshopOverview.day(to, today);
        LocalDate first = from.isEmpty() ? last.minusDays(29) : WorkshopOverview.day(from, today);
        if (first.isAfter(last) || last.isAfter(first.plusDays(365)) || first.getYear() < 1000) {
            throw new ServiceException("请按先后顺序选择最多 366 天", 400);
        }
        if (page < 1) throw new ServiceException("页码应从 1 开始", 400);
        String start = first.toString(), end = last.plusDays(1).toString();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("from", start);
        result.put("to", last.toString());
        result.put("asOf", now);
        // Shipment confirmations are UTC. Use the latest confirmation per order, including short shipments.
        result.put("shipping", db.queryForMap("SELECT COUNT(*) AS shipped,COUNT(w.request_date) AS dated,"
            + "COUNT(IF(DATE(DATE_ADD(sh.closed,INTERVAL 8 HOUR))<=DATE(w.request_date),1,NULL)) AS onTime"
            + " FROM (SELECT workorder_id,MAX(closed_at) AS closed FROM mes_shipping_dispatch GROUP BY workorder_id"
            + " HAVING closed>=DATE_SUB(?,INTERVAL 8 HOUR) AND closed<DATE_SUB(?,INTERVAL 8 HOUR)) sh"
            + " JOIN pro_workorder w ON w.workorder_id=sh.workorder_id WHERE w.status<>'CANCELED'", start, end));

        result.put("quality", db.queryForList("SELECT CASE WHEN " + QualityLots.legacyUnverifiedSql("c")
            + " THEN 'unknown' WHEN " + QualityLots.initialSql("c") + " THEN 'initial' WHEN "
            + QualityLots.recheckSql("c") + " THEN 'recheck' END AS kind,"
            + "COUNT(*) AS checks,SUM(c.quantity) AS inspected,SUM(c.rejected) AS rejected"
            + " FROM mes_quality_check c JOIN badge_order_stage s ON s.stage_id=c.stage_id"
            + " JOIN pro_workorder w ON w.workorder_id=s.workorder_id WHERE c.created_at>=" + WorkshopTime.MIDNIGHT
            + " AND c.created_at<" + WorkshopTime.MIDNIGHT + " AND w.status<>'CANCELED'"
            + " GROUP BY kind HAVING kind IS NOT NULL", start, end));

        result.put("wait", db.queryForMap("SELECT COUNT(*) AS arrivals,COUNT(IF(secondsWaited>=0,1,NULL)) AS measured,"
            + "ROUND(AVG(IF(secondsWaited>=0,secondsWaited,NULL))/60,1) AS avgMinutes FROM ("
            + "SELECT TIMESTAMPDIFF(SECOND," + WorkshopTime.local("s.handed_off_at") + ","
            + WorkshopTime.STAGE_RECEIPT + ") AS secondsWaited FROM badge_order_stage s"
            + " JOIN pro_workorder w ON w.workorder_id=s.workorder_id WHERE s.seq_no>0 AND w.status<>'CANCELED'"
            + " AND s.stage_status NOT IN ('CANCELED','SKIPPED') AND s.handed_off_at>=" + WorkshopTime.MIDNIGHT
            + " AND s.handed_off_at<" + WorkshopTime.MIDNIGHT + ") arrivals", start, end));
        result.put("plating", plating(start, end, now, page));
        result.put("suppliers",insights.suppliers(start,end,now));
        return AjaxResult.success(result);
    }

    private List<Map<String, Object>> plating(String start, String end, String now, int page) {
        // Replacement receipts are already deducted by FIRST_PENDING on the original line.
        String common = " FROM mes_plating_dispatch d JOIN mes_plating_dispatch_line l ON l.dispatch_id=d.dispatch_id"
            + " JOIN pro_workorder w ON w.workorder_id=l.workorder_id";
        String fields = "SELECT l.workorder_id AS orderId,CAST(w.serial_no AS CHAR) AS serialNo,"
            + "d.dispatch_no AS dispatchNo,l.source_batch AS sourceBatch,l.dispatch_line_id AS lineId,";
        String pending = fields + "NULL AS replateId,d.supplier_name AS supplier,d.sent_at AS sent,"
            + "d.expected_return_at AS due," + PlatingService.FIRST_PENDING + " AS pending" + common
            + " WHERE l.is_remake=0 AND d.sent_at>=? AND d.sent_at<?"
            + " UNION ALL " + fields + "p.replate_dispatch_id,p.supplier_name,p.sent_at,p.expected_return_at,"
            + PlatingService.REPLATE_PENDING + common
            + " JOIN mes_plating_return_line r ON r.dispatch_line_id=l.dispatch_line_id"
            + " JOIN mes_plating_replate_dispatch p ON p.source_return_line_id=r.return_line_id"
            + " WHERE p.target_type IN ('ORIGINAL_SUPPLIER','OTHER_SUPPLIER') AND p.sent_at>=? AND p.sent_at<?";
        return db.queryForList("SELECT lots.*,COUNT(*) OVER() AS total,SUM(pending) OVER() AS pieces,"
            + "SUM(IF(due<?,pending,0)) OVER() AS latePieces,SUM(IF(due IS NULL,pending,0)) OVER() AS undated,"
            + "IF(due<?,1,0) AS overdue,DATE_FORMAT(sent,'%Y-%m-%d %H:%i') AS sentAt,"
            + "DATE_FORMAT(due,'%Y-%m-%d %H:%i') AS dueAt FROM (" + pending + ") lots WHERE pending>0"
            + " ORDER BY overdue DESC,due IS NULL,due,sent,lineId,replateId LIMIT 20 OFFSET ?",
            now, now, start, end, start, end, (page - 1L) * 20);
    }
}
