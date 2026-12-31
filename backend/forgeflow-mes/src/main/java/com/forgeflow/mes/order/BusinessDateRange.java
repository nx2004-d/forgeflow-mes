package com.forgeflow.mes.order;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;

import static com.forgeflow.mes.order.OrderFields.bad;

/** Optional, inclusive business dates for lists. Column expressions come from server SQL. */
public final class BusinessDateRange {
    public static final BusinessDateRange UNFILTERED = new BusinessDateRange(null, null);
    private static final LocalDate LAST_SQL_DAY = LocalDate.of(9999, 12, 31);
    private final LocalDate first;
    private final LocalDate last;

    private BusinessDateRange(LocalDate first, LocalDate last) {
        this.first = first;
        this.last = last;
    }

    public static BusinessDateRange parse(String dateFrom, String dateTo) {
        LocalDate first = day(dateFrom);
        LocalDate last = day(dateTo);
        if (first != null && last != null && first.isAfter(last)) {
            throw bad("开始日期不能晚于结束日期");
        }
        return first == null && last == null ? UNFILTERED : new BusinessDateRange(first, last);
    }

    private static LocalDate day(String value) {
        if (value == null || value.isEmpty()) return null;
        try {
            if (value.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                LocalDate date = LocalDate.parse(value);
                if (date.getYear() >= 1000) return date;
            }
        } catch (DateTimeParseException ignored) {
            // Keep one response for invalid syntax and impossible days.
        }
        throw bad("日期格式应为 YYYY-MM-DD");
    }

    public boolean active() {
        return first != null || last != null;
    }

    public String dates(String column, List<Object> binds) {
        return bounds(column, binds, "?", false);
    }

    public String sessionTimes(String column, List<Object> binds) {
        return bounds(column, binds, WorkshopTime.MIDNIGHT, true);
    }

    public String beijingTimes(String column, List<Object> binds) {
        return bounds(column, binds, "CAST(? AS DATETIME)", true);
    }

    /** Stage entry comes from this stage’s handoff, with signature only when handoff is absent. */
    public String stageArrivals(String alias, List<Object> binds) {
        return active() ? beijingTimes(stageArrivalTime(alias), binds) : "";
    }

    public static String stageArrivalTime(String alias) {
        return "COALESCE(" + WorkshopTime.local(alias + ".handed_off_at")
            + "," + WorkshopTime.stageReceipt(alias) + ")";
    }

    private String bounds(String column, List<Object> binds, String placeholder, boolean timestamp) {
        String filter = "";
        if (first != null) {
            filter = " AND " + column + ">=" + placeholder;
            binds.add(first.toString());
        }
        if (last != null) {
            if (timestamp && LAST_SQL_DAY.equals(last)) {
                // MySQL has no representable midnight after its last DATETIME day.
                if (first == null) filter = " AND " + column + " IS NOT NULL";
            } else {
                filter += " AND " + column + (timestamp ? "<" : "<=") + placeholder;
                binds.add((timestamp ? last.plusDays(1) : last).toString());
            }
        }
        return filter;
    }
}
