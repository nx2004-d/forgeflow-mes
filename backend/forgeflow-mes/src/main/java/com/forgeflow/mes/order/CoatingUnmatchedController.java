package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import java.sql.Timestamp;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/mes/coating")
public class CoatingUnmatchedController {
    private final JdbcTemplate jdbc;
    private final PlatingRequestService requests;

    public CoatingUnmatchedController(JdbcTemplate jdbc, PlatingRequestService requests) {
        this.jdbc = jdbc;
        this.requests = requests;
    }

    public static class Arrival {
        public String operationId, batch, location, actualAt;
        public BigDecimal quantity;
    }

    @PostMapping("/unmatched")
    @PreAuthorize("@ss.hasPermi('badge:flow:receive')")
    public AjaxResult record(@RequestHeader(value="Idempotency-Key", required=false) String key,
                             @RequestBody Arrival input) {
        checkStation();
        return AjaxResult.success(requests.execute(key, input.operationId, "coating/unmatched", input,
                this::checkStation, () -> save(input)));
    }

    private void checkStation() {
        Long actor = SecurityUtils.getUserId();
        Integer assigned = jdbc.queryForObject("SELECT COUNT(*) FROM md_workshop w "
                + "WHERE w.workshop_code='FORGEFLOW-N011' AND w.enable_flag='Y' "
                + "AND (? OR EXISTS(SELECT 1 FROM badge_user_department d WHERE d.workshop_id=w.workshop_id AND d.user_id=?))",
                Integer.class, SecurityUtils.isAdmin(actor), actor);
        if (assigned == null || assigned == 0) throw new ServiceException("仅上色接收岗位可登记实物", 403);
    }

    private Map<String,Object> save(Arrival input) {
        String batch = input.batch == null ? "" : input.batch.trim();
        String location = input.location == null ? "" : input.location.trim();
        if (batch.isEmpty() || batch.length() > 120 || location.isEmpty() || location.length() > 120)
            throw new ServiceException("请填写实物标识、正整数件数和所在工位", 400);
        int quantity;
        try {
            quantity = input.quantity == null ? 0 : input.quantity.intValueExact();
        } catch (ArithmeticException invalid) {
            throw new ServiceException("到货件数须为正整数", 400);
        }
        if (quantity < 1) throw new ServiceException("到货件数须为正整数", 400);
        LocalDateTime actual;
        try {
            actual = LocalDateTime.parse(input.actualAt);
        } catch (RuntimeException invalid) {
            throw new ServiceException("请填写实际到货时间", 400);
        }
        LocalDateTime now = jdbc.queryForObject("SELECT NOW()", Timestamp.class).toLocalDateTime();
        if (actual.isAfter(now.plusMinutes(1)) || actual.getYear() < 1000)
            throw new ServiceException("实际到货时间无效", 400);
        String reason = "上色实物待核对 · " + quantity + " 件 · " + location + " · 实际到货 " + actual;
        jdbc.update("INSERT INTO mes_plating_scan_review(stage_key,lane,batch_code,plating_color,reason,actor_id,actor_name) "
                        + "VALUES ('ANY','COATING',?,'',?,?,?)",
                batch, reason, SecurityUtils.getUserId(), SecurityUtils.getUsername());
        Long review = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        jdbc.update("INSERT INTO mes_coat_unmatched_arrival(review_id,quantity,location,actual_at) VALUES (?,?,?,?)",
                review, quantity, location, Timestamp.valueOf(actual));
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("reviewId", review);
        result.put("quantity", quantity);
        result.put("status", "PENDING_REVIEW");
        return result;
    }
}
