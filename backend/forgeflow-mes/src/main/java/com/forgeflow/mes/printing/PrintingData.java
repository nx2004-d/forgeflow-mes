package com.forgeflow.mes.printing;

import com.forgeflow.common.exception.ServiceException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

final class PrintingData {
    static final String LATEST_MAIN_ORDER = "w.parent_id=0 AND w.order_date=(SELECT MAX(latest.order_date)"
        + " FROM pro_workorder latest LEFT JOIN badge_order_flow f ON f.workorder_id=latest.workorder_id"
        + " WHERE latest.parent_id=0 AND "+com.forgeflow.mes.order.ExecutionGuard.LEGACY_FLOW+") AND "
        + com.forgeflow.mes.order.ExecutionGuard.LEGACY_ORDER;
    private static final String ORDER_UPLOADED_AT = "COALESCE(w.create_time,"
        + " (SELECT b.created_at FROM history_order_source h JOIN history_import_batch b ON b.source_sha256=h.source_sha256"
        + " WHERE h.workorder_id=w.workorder_id))";
    static final String ORDER_UPLOAD_DAY = beijingDay(ORDER_UPLOADED_AT);
    static final String ORDER_MODIFIED_DAY = beijingDay("w.update_time");
    static final String ORDER_ACTIVITY_AT = "COALESCE(GREATEST(" + ORDER_UPLOADED_AT
        + ",w.update_time),w.update_time," + ORDER_UPLOADED_AT + ")";
    static final String ORDER_ACTIVITY_FILTER = "(" + ORDER_UPLOAD_DAY + "=? OR " + ORDER_MODIFIED_DAY + "=?)";
    static final Set<String> TYPES = new HashSet<>(Arrays.asList("SAMPLE", "BULK", "REPRINT", "REWORK"));
    static final Set<String> STATUSES = new HashSet<>(Arrays.asList("CONFIRM", "READY", "IN_PROGRESS", "PARTIAL", "EXCEPTION", "DONE", "SKIPPED"));

    private PrintingData() { }

    private static String beijingDay(String timestamp) {
        // The database session clock is used for web creation, Excel import and updates.
        return "DATE_FORMAT(TIMESTAMPADD(SECOND,28800+TIMESTAMPDIFF(SECOND,CURRENT_TIMESTAMP(),UTC_TIMESTAMP()),"
            + timestamp + "), '%Y-%m-%d')";
    }

    static ServiceException error(int code, String message) {
        return new ServiceException(message, code);
    }

    static String field(String value, int limit, String name) {
        String clean = value == null ? "" : value.trim();
        if (clean.length() > limit || clean.indexOf(0) >= 0) throw error(400, name + "无效或超出长度限制");
        return clean;
    }

    static String required(String value, int limit, String name) {
        String clean = field(value, limit, name);
        if (clean.isEmpty()) throw error(400, "请填写" + name);
        return clean;
    }

    static Set<Long> selectedPersonIds(Long personId, String personIds) {
        String value = field(personIds, 2000, "派送人员");
        if (value.isEmpty()) return personId == null ? Collections.emptySet() : Collections.singleton(personId);
        String[] entries = value.split(",", -1);
        if (entries.length > 100) throw error(400, "最多选择100位派送人员");
        Set<Long> selected = new LinkedHashSet<>();
        for (String entry : entries) {
            if (!entry.matches("[1-9][0-9]{0,18}")) throw error(400, "无效的派送人员编号");
            try {
                selected.add(Long.valueOf(entry));
            } catch (NumberFormatException overflow) {
                throw error(400, "无效的派送人员编号");
            }
        }
        return selected;
    }

    static String colorKey(String value) {
        return field(value, 128, "色号").replaceAll("[\\s\\u00a0\\u3000]+", " ").trim()
            .toUpperCase(Locale.ROOT).replaceFirst("^PANTONE\\s+", "")
            .replaceAll("(?<=\\d)\\s*([CU])(?= |$)", " $1")
            .replaceAll("(?<=\\d)\\s+%", "%");
    }

    static String colorDisplay(String value) {
        String key = colorKey(value);
        return key.replaceFirst("^BLACK\\b", "Black").replaceFirst("^WHITE\\b", "White")
            .replaceFirst("^COOL GRAY\\b", "Cool Gray").replaceFirst("^WARM GRAY\\b", "Warm Gray");
    }

    static LocalDate date(String value) {
        try {
            return value != null && value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") ? LocalDate.parse(value) : null;
        } catch (DateTimeParseException ex) {
            return null;
        }
    }

    static LocalDate confirmedDate(String value, String label) {
        LocalDate date = date(value);
        if (date == null || date.getYear() < 1900) throw error(400, "请确认" + label + "的完整年份和日期");
        return date;
    }

    static String activityDay(String value) {
        return value == null || value.isEmpty() ? null : confirmedDate(value, "订单日期").toString();
    }

    static boolean terminal(String status) { return "DONE".equals(status) || "SKIPPED".equals(status); }

    static long id(Map<String, Object> row, String key) { return ((Number) row.get(key)).longValue(); }

    static String like(String value) {
        return "%" + value.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    static String sha256(String value) { return sha256(value.getBytes(StandardCharsets.UTF_8)); }

    static String sha256(byte[] bytes) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(bytes);
            StringBuilder hex = new StringBuilder(64);
            for (byte b : hash) hex.append(Character.forDigit((b & 255) >>> 4, 16)).append(Character.forDigit(b & 15, 16));
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
