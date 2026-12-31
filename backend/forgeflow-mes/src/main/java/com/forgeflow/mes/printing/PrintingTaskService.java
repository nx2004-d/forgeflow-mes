package com.forgeflow.mes.printing;

import static com.forgeflow.mes.printing.PrintingData.*;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.quality.QualityGate;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.framework.web.service.PermissionService;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PrintingTaskService {
    private static final int PAGE_SIZE = 20;
    private static final String FROM = " FROM mes_print_task t JOIN mes_print_assignment a ON a.assignment_id=t.assignment_id"
        + " JOIN pro_workorder w ON w.workorder_id=a.workorder_id JOIN mes_print_person p ON p.person_id=a.person_id";
    private static final String TASK_COLUMNS = "SELECT t.task_id AS id,t.row_version AS `version`,a.assignment_id AS assignmentId,"
        + "a.workorder_id AS workorderId,w.workorder_code AS orderNo,CAST(w.serial_no AS CHAR) AS serialNo,a.design_no AS designNo,"
        + "a.related_workorder_id AS relatedWorkorderId,CAST(a.source_date AS CHAR) AS sourceDate,p.person_id AS personId,"
        + "p.person_name AS personName,t.color_display AS color,t.color_raw AS colorRaw,t.production_type AS type,"
        + "t.task_status AS status,a.product_version AS productVersion,a.part,a.print_position AS position,a.batch,a.notes,"
        + "t.completed_qty AS completedQty,t.target_qty AS targetQty,t.started_at AS startedAt,t.completed_at AS completedAt,"
        + "CAST(t.due_date AS CHAR) AS dueDate,w.status AS orderStatus" + PartialPrintingMerge.BATCH_FIELDS;
    private static final String OPEN = "t.task_status NOT IN ('DONE','SKIPPED')";
    private static final String SCREEN_COUNT = ",(SELECT COUNT(*) FROM mes_print_task_screen l WHERE l.task_id=t.task_id) AS screenCount";
    // The grouped order list and /my-orders must see the same live stages, including early or late receipts.
    static final String QUEUE_FROM = " FROM badge_order_flow f JOIN badge_order_stage s"
        + " ON s.flow_id=f.flow_id AND s.workorder_id=f.workorder_id AND s.seq_no>0"
        + " JOIN pro_workorder w ON w.workorder_id=f.workorder_id"
        + " JOIN md_workshop m ON m.workshop_id=s.workshop_id AND m.enable_flag='Y'"
        + " WHERE f.flow_status='ACTIVE' AND s.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS')"
        + " AND " + PartialPrintingMerge.PRINT_ORDER + " AND w.status<>'CANCELED'";
    static final String SAMPLE_STAGE = "s.workshop_code_snapshot='FORGEFLOW-N015'"
        + " AND (s.stage_id=f.current_stage_id OR (s.stage_status='IN_PROGRESS' AND (EXISTS ("
        + " SELECT 1 FROM mes_stage_exception_case c JOIN badge_order_stage next ON next.stage_id=c.target_stage_id"
        + " WHERE c.workorder_id=w.workorder_id AND c.source_stage_id=s.stage_id AND c.source_attempt_no=s.attempt_no"
        + " AND c.kind='EXCEPTION' AND c.status IN ('PENDING','APPROVED','REJECTED')"
        + " AND next.stage_id=f.current_stage_id AND next.attempt_no=c.target_attempt_no AND next.seq_no=s.seq_no+1"
        + " AND next.workshop_code_snapshot='FORGEFLOW-N016' AND next.stage_status='IN_PROGRESS') OR EXISTS ("
        + " SELECT 1 FROM mes_stage_exception_case c JOIN badge_order_stage sample_source ON sample_source.stage_id=c.source_stage_id"
        + " JOIN badge_order_stage color_parent ON color_parent.stage_id=f.current_stage_id AND color_parent.flow_id=s.flow_id"
        + " JOIN badge_order_stage color_process ON color_process.flow_id=s.flow_id AND color_process.seq_no=color_parent.seq_no+1"
        + " WHERE c.workorder_id=w.workorder_id AND c.target_stage_id=s.stage_id AND c.target_attempt_no=s.attempt_no"
        + " AND c.kind='EXCEPTION' AND c.status='PENDING' AND sample_source.attempt_no=c.source_attempt_no"
        + " AND sample_source.flow_id=s.flow_id AND sample_source.seq_no=s.seq_no-1 AND sample_source.workshop_code_snapshot='FORGEFLOW-N014'"
        + " AND color_parent.seq_no=s.seq_no-3 AND color_parent.workshop_code_snapshot='FORGEFLOW-N011'"
        + " AND color_parent.stage_status='IN_PROGRESS' AND color_process.workshop_code_snapshot='FORGEFLOW-N013'))))";
    static final String MOVEMENT_STAGE = "s.stage_id=f.current_stage_id AND s.workshop_code_snapshot IN ('FORGEFLOW-N016','FORGEFLOW-N017')";
    static final String DEPARTMENT = "EXISTS (SELECT 1 FROM badge_user_department d"
        + " WHERE d.workshop_id=s.workshop_id AND d.user_id=?)";
    // An old assignment and the rework handoff can share the same second.
    public static final String SAMPLE_ROUND = " AND (s.attempt_no=1 OR (a.created_at>=s.handed_off_at AND NOT EXISTS ("
        + "SELECT 1 FROM badge_order_flow_event prior WHERE prior.stage_id=s.stage_id AND prior.attempt_no<s.attempt_no"
        + " AND prior.event_type='PRINTING_TASK_ASSIGNED' AND prior.remark=CAST(a.assignment_id AS CHAR))))";
    static final String ASSIGNMENT_FROM = " FROM mes_print_assignment a JOIN mes_print_task t ON t.assignment_id=a.assignment_id";
    static final String SAMPLE_ASSIGNMENTS = ASSIGNMENT_FROM + " JOIN mes_print_person p ON p.person_id=a.person_id"
        + " WHERE a.workorder_id=s.workorder_id AND p.active=1 AND t.production_type='SAMPLE' AND " + OPEN + SAMPLE_ROUND;
    static final String SHARED_SAMPLE = "EXISTS (SELECT 1" + SAMPLE_ASSIGNMENTS + ")";

    static String queueAccess(List<Object> args) {
        long user = SecurityUtils.getUserId();
        Set<String> grants = SecurityUtils.getLoginUser().getPermissions();
        if (SecurityUtils.isAdmin(user) || grants != null
                && (grants.contains("badge:progress:report:any") || grants.contains("*:*:*"))) return "";
        args.add(user);
        return " AND (" + DEPARTMENT + " OR (s.workshop_code_snapshot='FORGEFLOW-N015' AND " + SHARED_SAMPLE + "))";
    }

    private static String orderTotals(List<Object> args) {
        String access = SecurityUtils.getAuthentication() == null ? " AND 1=0" : queueAccess(args);
        return " JOIN (SELECT a.workorder_id,"
            + "CASE WHEN MAX(t.task_status='EXCEPTION')=1 THEN 'EXCEPTION'"
            + " WHEN MAX(" + OPEN + ")=1 OR MAX(step.stage_id) IS NOT NULL THEN 'OPEN' ELSE 'DONE' END AS overall_status,"
            + " MAX(step.workshop_code_snapshot) AS printing_stage" + ASSIGNMENT_FROM
            + " LEFT JOIN (SELECT s.workorder_id,s.stage_id,s.workshop_code_snapshot" + QUEUE_FROM
            + " AND ((" + SAMPLE_STAGE + ") OR (" + MOVEMENT_STAGE + "))" + access
            + ") step ON step.workorder_id=a.workorder_id GROUP BY a.workorder_id) totals ON totals.workorder_id=a.workorder_id";
    }
    private final JdbcTemplate jdbc;
    private final PermissionService permissions;
    private final PrintingArchiveService archive;
    private final BadgeFlowActionService flowActions;

    public PrintingTaskService(JdbcTemplate jdbc, PermissionService permissions, PrintingArchiveService archive,
                               BadgeFlowActionService flowActions) {
        this.jdbc = jdbc;
        this.permissions = permissions;
        this.archive = archive;
        this.flowActions = flowActions;
    }

    public static class Query {
        public Long personId;
        public String personIds, search, status, type, sort, dateFrom, dateTo, activityDate;
        public int page = 1, groupByOrder;
        public void setPersonId(Long value) { personId = value; }
        public void setPersonIds(String value) { personIds = value; }
        public void setSearch(String value) { search = value; }
        public void setStatus(String value) { status = value; }
        public void setType(String value) { type = value; }
        public void setSort(String value) { sort = value; }
        public void setDateFrom(String value) { dateFrom = value; }
        public void setDateTo(String value) { dateTo = value; }
        public void setActivityDate(String value) { activityDate = value; }
        public void setPage(int value) { page = value; }
        public void setGroupByOrder(int value) { groupByOrder = value; }
    }

    public static class Person {
        public Long id;
        public String name, aliases;
        public Boolean active;
    }

    public static class Item {
        public Long id, version;
    }

    public static class Report {
        public String operationId, status, remark;
        public Long quantity;
        public List<Item> items;
    }

    public static class Adjustment {
        public Long version, personId, completedQty;
        public String dueDate, remark;
    }

    private static class Filter {
        final String sql;
        final List<Object> args;
        Filter(String sql, List<Object> args) { this.sql = sql; this.args = args; }
        Object[] values() { return args.toArray(); }
    }

    // A missing screen index must not stop work on confirmed, visible orders.
    // An unavailable archive cannot grant access to an older order or its artwork.
    private static class TaskArchive {
        boolean unavailable;
        <T> T read(Supplier<T> lookup, T fallback) {
            if (!unavailable) {
                try { return lookup.get(); }
                catch (ServiceException ex) {
                    if (!Integer.valueOf(503).equals(ex.getCode())) throw ex;
                    unavailable = true;
                }
            }
            return fallback;
        }
    }

    private Filter filter(Query query, boolean board, TaskArchive source) {
        boolean grouped = source != null;
        List<String> conditions = new ArrayList<>();
        List<Object> args = new ArrayList<>();
        if (grouped) {
            String day = activityDay(query.activityDate);
            conditions.add(PartialPrintingMerge.PRINT_ORDER);
            if (day == null) {
                List<String> eligible = new ArrayList<>();
                eligible.add("(" + LATEST_MAIN_ORDER + ")");
                eligible.add("(totals.printing_stage IS NOT NULL AND w.status<>'CANCELED')");
                eligible.add(PartialPrintingMerge.CHILD);
                source.read(archive::importedOrderDesigns, Collections.<Long,String>emptyMap()).forEach((orderId, design) -> {
                    eligible.add("(w.workorder_id=? AND UPPER(TRIM(w.design_no))=?)");
                    args.add(orderId);
                    args.add(design);
                });
                conditions.add("(" + String.join(" OR ", eligible) + ")");
            } else {
                conditions.add(ORDER_ACTIVITY_FILTER);
                args.add(day);
                args.add(day);
            }
        } else if (!board) conditions.add("("+LATEST_MAIN_ORDER+" OR "+PartialPrintingMerge.CHILD+")");
        Set<Long> personIds = selectedPersonIds(query.personId, query.personIds);
        if (!personIds.isEmpty()) {
            conditions.add(personIds.size() == 1 ? "p.person_id=?" : "p.person_id IN (" + marks(personIds.size()) + ")");
            args.addAll(personIds);
        }
        String search = field(query.search, 128, "搜索内容");
        if (!search.isEmpty()) {
            conditions.add("(a.design_no LIKE ? ESCAPE '!' OR w.workorder_code LIKE ? ESCAPE '!'"
                + " OR CONCAT_WS(' ',w.serial_no,(SELECT CONCAT_WS(' ',root.serial_no,root.workorder_code,b.batch_code) FROM mes_partial_rework_batch b JOIN pro_workorder root"
                + " ON root.workorder_id=b.root_order_id WHERE b.workorder_id=w.workorder_id)) LIKE ? ESCAPE '!'"
                + " OR t.color_raw LIKE ? ESCAPE '!' OR t.color_display LIKE ? ESCAPE '!')");
            for (int i = 0; i < 5; i++) args.add(like(search));
        }
        String status = field(query.status, 16, "状态");
        if (status.isEmpty()) status = board ? "ALL" : "OPEN";
        if (grouped && !"ALL".equals(status)) {
            if (!Arrays.asList("OPEN","DONE","EXCEPTION").contains(status)) throw error(400, "无效的整单印刷状态");
            conditions.add("totals.overall_status=?"); args.add(status);
        } else if ("OPEN".equals(status)) conditions.add(OPEN);
        else if (!"ALL".equals(status)) {
            if (!STATUSES.contains(status)) throw error(400, "无效的印刷状态");
            conditions.add("t.task_status=?"); args.add(status);
        }
        String type = field(query.type, 16, "生产类型");
        if (!type.isEmpty() && !"ALL".equals(type)) {
            if (!TYPES.contains(type)) throw error(400, "无效的生产类型");
            conditions.add("t.production_type=?"); args.add(type);
        }
        if (query.dateFrom != null && !query.dateFrom.isEmpty()) {
            conditions.add("a.source_date>=?"); args.add(Date.valueOf(confirmedDate(query.dateFrom, "起始日期")));
        }
        if (query.dateTo != null && !query.dateTo.isEmpty()) {
            conditions.add("a.source_date<=?"); args.add(Date.valueOf(confirmedDate(query.dateTo, "结束日期")));
        }
        return new Filter(conditions.isEmpty() ? " WHERE 1=1" : " WHERE " + String.join(" AND ", conditions), args);
    }

    public List<Map<String, Object>> people() {
        boolean admin = permissions.hasPermi("mes:printing:manage");
        return jdbc.queryForList("SELECT p.person_id AS id,p.person_name AS name,p.active,"
            + (admin ? "p.aliases," : "")
            + " (SELECT COUNT(*) FROM mes_print_task t JOIN mes_print_assignment a ON a.assignment_id=t.assignment_id"
            + " WHERE a.person_id=p.person_id AND " + OPEN + ") AS pending FROM mes_print_person p"
            + (admin ? "" : " WHERE p.active=1 OR EXISTS(SELECT 1 FROM mes_print_assignment a WHERE a.person_id=p.person_id)")
            + " ORDER BY p.active DESC,p.person_id");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void savePerson(Person input) {
        String name = required(input.name, 64, "派送人员姓名");
        String aliases = field(input.aliases, 512, "别名");
        List<Map<String, Object>> people = jdbc.queryForList("SELECT person_id,person_name,aliases FROM mes_print_person ORDER BY person_id FOR UPDATE");
        List<String> newNames = names(name, aliases);
        for (Map<String, Object> person : people) {
            if (input.id != null && id(person, "person_id") == input.id) continue;
            if (!Collections.disjoint(newNames, names((String) person.get("person_name"), (String) person.get("aliases")))) {
                throw error(409, "姓名或别名已分配给其他派送人员");
            }
        }
        boolean active = !Boolean.FALSE.equals(input.active);
        if (input.id == null) jdbc.update("INSERT INTO mes_print_person(person_name,aliases,active) VALUES(?,?,?)", name, aliases, active);
        else if (jdbc.update("UPDATE mes_print_person SET person_name=?,aliases=?,active=? WHERE person_id=?", name, aliases, active, input.id) == 0) {
            throw error(404, "派送人员不存在");
        }
    }

    static List<String> names(String name, String aliases) {
        List<String> names = new ArrayList<>();
        names.add(name);
        if (aliases != null) for (String alias : aliases.split("[,，、;；\\r\\n]+")) {
            if (!alias.trim().isEmpty()) names.add(alias.trim());
        }
        return names;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> tasks(Query query) {
        if (query.page < 1 || query.page > 100000) throw error(400, "无效的页码");
        String sort = "asc".equals(query.sort) ? " ASC" : " DESC";
        if (query.groupByOrder == 1) return groupedTasks(query, sort);
        Filter filter = filter(query, false, null);
        Long total = jdbc.queryForObject("SELECT COUNT(DISTINCT a.assignment_id)" + FROM + filter.sql, Long.class, filter.values());
        List<Object> pageArgs = new ArrayList<>(filter.args);
        pageArgs.add(PAGE_SIZE); pageArgs.add((query.page - 1) * PAGE_SIZE);
        List<Long> ids = jdbc.queryForList("SELECT a.assignment_id" + FROM + filter.sql
            + " GROUP BY a.assignment_id,a.source_date ORDER BY a.source_date" + sort + ",a.assignment_id" + sort
            + " LIMIT ? OFFSET ?", Long.class, pageArgs.toArray());
        List<Map<String, Object>> rows = Collections.emptyList();
        if (!ids.isEmpty()) {
            List<Object> rowArgs = new ArrayList<>(filter.args);
            rowArgs.addAll(ids);
            rows = jdbc.queryForList(TASK_COLUMNS + ",s.print_status AS overallStatus" + SCREEN_COUNT
                + FROM + " LEFT JOIN mes_print_order_state s ON s.workorder_id=a.workorder_id"
                + filter.sql + " AND a.assignment_id IN (" + marks(ids.size()) + ") ORDER BY a.source_date" + sort + ",a.assignment_id" + sort
                + ",t.color_key,FIELD(t.production_type,'SAMPLE','BULK','REPRINT','REWORK'),t.task_id", rowArgs.toArray());
        }
        return taskPage(rows, total, query.page, false);
    }

    private Map<String, Object> groupedTasks(Query query, String sort) {
        TaskArchive source = new TaskArchive();
        Filter filter = filter(query, false, source);
        List<Object> rowArgs = new ArrayList<>();
        String totals = orderTotals(rowArgs);
        String matchingOrders = FROM + totals + filter.sql;
        List<Object> pageArgs = new ArrayList<>(rowArgs);
        pageArgs.addAll(filter.args);
        Long total = jdbc.queryForObject("SELECT COUNT(DISTINCT a.workorder_id)" + matchingOrders, Long.class, pageArgs.toArray());
        pageArgs.add(PAGE_SIZE);
        pageArgs.add((query.page - 1) * PAGE_SIZE);
        List<Long> ids = jdbc.queryForList("SELECT w.workorder_id" + matchingOrders
            + " GROUP BY w.workorder_id ORDER BY " + ORDER_ACTIVITY_AT + sort + ",w.workorder_id" + sort
            + " LIMIT ? OFFSET ?", Long.class, pageArgs.toArray());
        if (ids.isEmpty()) return taskPage(Collections.emptyList(), total, query.page, source.unavailable);

        rowArgs.addAll(ids);
        rowArgs.addAll(ids);
        List<Map<String, Object>> rows = jdbc.queryForList(TASK_COLUMNS + ",totals.overall_status AS overallStatus" + SCREEN_COUNT
            + "," + PrintingOpeningArtwork.ORDER_ARTWORK_COUNT + " AS artworkCount," + PrintingPhotoFacts.LATEST_PHOTO_AT + " AS latestPhotoAt,"
            + ORDER_UPLOAD_DAY + " AS orderUploadedOn," + ORDER_MODIFIED_DAY + " AS orderModifiedOn"
            + ",totals.printing_stage AS printingStage,CASE WHEN " + LATEST_MAIN_ORDER + " THEN 1 ELSE 0 END AS latestMainOrder"
            + FROM + totals + " WHERE a.workorder_id IN (" + marks(ids.size()) + ")"
            + " ORDER BY FIELD(a.workorder_id," + marks(ids.size()) + "),a.assignment_id,t.color_key,"
            + "FIELD(t.production_type,'SAMPLE','BULK','REPRINT','REWORK'),t.task_id", rowArgs.toArray());
        Map<Long,Boolean> artworkAccess = new LinkedHashMap<>();
        for (Map<String,Object> row : rows) {
            boolean hasArtwork = id(row,"artworkCount") > 0;
            if (!"1".equals(String.valueOf(row.remove("latestMainOrder"))) && hasArtwork) {
                hasArtwork = artworkAccess.computeIfAbsent(id(row,"workorderId"),
                    orderId -> source.read(() -> archive.canViewOrderArtwork(orderId), false));
            }
            row.put("hasArtwork",hasArtwork);
        }
        return taskPage(rows, total, query.page, source.unavailable);
    }

    private Map<String, Object> taskPage(List<Map<String, Object>> rows, Long total, int page, boolean archiveUnavailable) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("rows", rows); result.put("total", total); result.put("page", page); result.put("pageSize", PAGE_SIZE);
        if (archiveUnavailable) result.put("archiveUnavailable", true);
        return result;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> board(Query query) {
        Filter filter = filter(query, true, null);
        Map<String, Object> totals = jdbc.queryForMap("SELECT COUNT(DISTINCT a.workorder_id) AS orders,COUNT(*) AS tasks,"
            + "COUNT(IF(" + OPEN + ",1,NULL)) AS open,COUNT(IF(t.production_type='SAMPLE' AND " + OPEN + ",1,NULL)) AS sample,"
            + "COUNT(IF(t.production_type='BULK' AND " + OPEN + ",1,NULL)) AS bulk,"
            + "COUNT(IF(t.task_status='DONE' AND t.completed_at>=CURRENT_DATE(),1,NULL)) AS todayDone,"
            + "COUNT(IF(t.task_status='EXCEPTION',1,NULL)) AS exceptions,COUNT(IF(t.production_type='REPRINT',1,NULL)) AS reprint,"
            + "COUNT(IF(t.production_type='REWORK',1,NULL)) AS rework,"
            + "COUNT(DISTINCT IF(t.task_status<>'SKIPPED' AND NOT EXISTS(SELECT 1 FROM mes_print_task_screen l WHERE l.task_id=t.task_id),a.workorder_id,NULL)) AS missingScreens,"
            + "COUNT(IF(t.due_date<CURRENT_DATE() AND " + OPEN + ",1,NULL)) AS overdue,COALESCE(SUM(t.completed_qty),0) AS reportedQuantity"
            + FROM + filter.sql, filter.values());
        totals.put("importIssues", jdbc.queryForObject("SELECT COUNT(*) FROM mes_print_import_row WHERE classification IN ('UNMATCHED','REVIEW')", Long.class));
        totals.put("people", jdbc.queryForList("SELECT p.person_id AS id,p.person_name AS name,COUNT(DISTINCT a.workorder_id) AS orders,"
            + "COUNT(IF(" + OPEN + ",1,NULL)) AS open" + FROM + filter.sql + " GROUP BY p.person_id,p.person_name ORDER BY p.person_id", filter.values()));
        totals.put("operators", jdbc.queryForList("SELECT e.operator_id AS id,MAX(e.operator_name) AS name,COUNT(*) AS count,"
            + "COALESCE(SUM(e.quantity_delta),0) AS quantity" + FROM + " JOIN mes_print_event e ON e.task_id=t.task_id"
            + filter.sql + " AND e.event_type='REPORT' AND e.new_status IN ('DONE','PARTIAL') GROUP BY e.operator_id ORDER BY count DESC,e.operator_id", filter.values()));
        return totals;
    }

    public List<Map<String, Object>> history(long taskId) {
        return jdbc.queryForList("SELECT event_id AS id,operator_name AS operatorName,person_name AS personName,event_type AS eventType,"
            + "old_status AS oldStatus,new_status AS newStatus,quantity_delta AS quantity,remark,started_at AS startedAt,"
            + "completed_at AS completedAt,occurred_at AS occurredAt FROM mes_print_event WHERE task_id=? ORDER BY event_id DESC LIMIT 200", taskId);
    }

    List<Map<String,Object>> photoOrderTasks(long orderId) {
        return jdbc.queryForList(TASK_COLUMNS + SCREEN_COUNT + FROM + " WHERE a.workorder_id=?"
            + " ORDER BY a.assignment_id,t.color_key,FIELD(t.production_type,'SAMPLE','BULK','REPRINT','REWORK'),t.task_id", orderId);
    }

    static Long reclassifiableTaskId(List<Map<String,Object>> tasks) {
        if (tasks.size() != 1) return null;
        Map<String,Object> task = tasks.get(0);
        Object type = task.get("type");
        // Dated import tasks retain the production type used to match subsequent allocation sheets.
        return task.get("sourceDate") == null && ("SAMPLE".equals(type) || "BULK".equals(type)) && "READY".equals(task.get("status"))
            && task.get("startedAt") == null && task.get("completedAt") == null && id(task, "completedQty") == 0
            ? id(task, "id") : null;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public int report(Report input) {
        return applyReport(input, null, null, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public int completePhotoTasks(long orderId, String productionType, String previousType, Report input) {
        return applyReport(input, orderId, productionType, previousType);
    }

    private int applyReport(Report input, Long photoOrderId, String productionType, String previousType) {
        String operationId = field(input.operationId, 36, "操作编号");
        try {
            operationId = UUID.fromString(operationId).toString();
            if (!operationId.equalsIgnoreCase(input.operationId)) throw new IllegalArgumentException();
        } catch (IllegalArgumentException ex) { throw error(400, "操作编号无效"); }
        if (input.items == null || input.items.isEmpty() || input.items.size() > 200) throw error(400, "每批请选择 1 至 200 项");
        Map<Long, Long> versions = new LinkedHashMap<>();
        for (Item item : input.items) {
            if (item == null || item.id == null || item.id < 1 || item.version == null || item.version < 0
                || versions.putIfAbsent(item.id, item.version) != null) throw error(400, "任务编号或版本无效");
        }
        List<Long> ids = new ArrayList<>(versions.keySet()); ids.sort(Comparator.naturalOrder());
        String status = field(input.status, 16, "状态");
        String remark = field(input.remark, 1000, "备注");
        long quantity = input.quantity == null ? 0L : input.quantity;
        if (!STATUSES.contains(status) || quantity < 0 || quantity > 1000000000L
            || (quantity != 0 && !"DONE".equals(status) && !"PARTIAL".equals(status))
            || ("PARTIAL".equals(status) && quantity == 0) || ("EXCEPTION".equals(status) && remark.isEmpty())) {
            throw error(400, "请核对状态、数量和异常备注");
        }
        boolean admin = permissions.hasPermi("mes:printing:manage");
        boolean correction = Arrays.asList("CONFIRM", "READY", "SKIPPED").contains(status);
        if (correction && !admin) throw error(403, "只能由印刷管理员纠正任务状态");
        if (correction && remark.isEmpty()) throw error(400, "请填写纠正原因");

        String items = ids.stream().map(id -> id + "=" + versions.get(id)).collect(Collectors.joining(","));
        String scope = photoOrderId == null ? "" : "PHOTO|" + photoOrderId + "|" + productionType + "|";
        if (previousType != null) scope += "TYPE_CHANGE|" + previousType + "|";
        String hash = sha256(scope + items + "|" + status + "|" + quantity + "|" + remark);
        long operator = SecurityUtils.getUserId();
        jdbc.update("INSERT INTO mes_print_operation(operator_id,operation_id,payload_hash) VALUES(?,?,?)"
            + " ON DUPLICATE KEY UPDATE operation_id=operation_id", operator, operationId, hash);
        Map<String, Object> receipt = jdbc.queryForMap("SELECT payload_hash,receipt_count FROM mes_print_operation"
            + " WHERE operator_id=? AND operation_id=? FOR UPDATE", operator, operationId);
        if (!hash.equals(receipt.get("payload_hash"))) throw error(409, "操作编号已用于不同报工内容");
        if (receipt.get("receipt_count") != null) return ((Number) receipt.get("receipt_count")).intValue();

        boolean canFinishSamples = "DONE".equals(status) && (photoOrderId == null || "SAMPLE".equals(productionType));
        List<Long> orders = lockTaskOrders(ids, canFinishSamples);
        if (photoOrderId != null) requirePhotoCompletion(orders, photoOrderId, productionType);
        if (previousType != null && (ids.size() != 1 || !ids.get(0).equals(reclassifiableTaskId(photoOrderTasks(photoOrderId))))) {
            throw error(409, "报工任务已变化，请刷新后核对生产类型");
        }
        Map<Long,Long> reportedSamples = new LinkedHashMap<>();
        for (long id : ids) {
            Map<String, Object> task = task(id);
            expectVersion(task, versions.get(id));
            String old = (String) task.get("status");
            if("SPLIT".equals(task.get("partialBatchState")) || (task.get("batchCode")!=null && "MERGED".equals(task.get("partialBatchState"))))
                throw error(409,"该订单或批次已转入批次汇总，历史报工记录不能再次更改");
            boolean protectedTask = terminal(old) || "CONFIRM".equals(old);
            String expectedType = previousType == null ? productionType : previousType;
            if (photoOrderId != null && (!expectedType.equals(task.get("type")) || protectedTask)) {
                throw error(409, "只能完成本订单本次生产类型中可报工的任务");
            }
            if ("CANCELED".equals(task.get("orderStatus")) && !correction) throw error(409, "主订单已取消，不能继续报工");
            if (protectedTask && !admin) throw error(409, "已完成、免做或待确认的任务不能报工");
            if (protectedTask && remark.isEmpty()) throw error(400, "请填写已归档或待确认任务的调整原因");
            long nextQuantity = id(task, "completedQty") + quantity;
            if(task.get("batchQuantity") instanceof Number && nextQuantity>((Number)task.get("batchQuantity")).longValue())
                throw error(409,"本次印刷报工数量不能超过本批实物数量");
            Number target = (Number) task.get("targetQty");
            if (target != null && (nextQuantity > target.longValue() || ("DONE".equals(status) && nextQuantity != target.longValue())
                || ("PARTIAL".equals(status) && nextQuantity >= target.longValue()))) throw error(409, "完成数量与任务目标数量不符");
            if ("SKIPPED".equals(status) && nextQuantity != 0) throw error(409, "已有实际报工数量的任务不能标记为免做");
            if (old.equals(status) && quantity == 0) continue;
            boolean actualReport = !correction && !protectedTask;
            String resultingType = previousType == null ? (String) task.get("type") : productionType;
            long workorderId = id(task, "workorderId");
            boolean sampleCompletion = canFinishSamples && !"DONE".equals(old) && "SAMPLE".equals(resultingType);
            Long sampleStage = sampleCompletion ? flowActions.printingSampleStageId(workorderId) : null;
            Long dispatchedAssignment = sampleStage == null ? null : currentSampleAssignment(workorderId, sampleStage);
            boolean flowSampleCompletion = sampleCompletion && (dispatchedAssignment != null
                ? dispatchedAssignment == id(task, "assignmentId") : stampingPilot(workorderId) || isFirstSampleStage(sampleStage));
            if (flowSampleCompletion) {
                if (!actualReport || nextQuantity < 1) throw error(409, "请通过实际样品报工登记完成件数");
                requireCurrentSampleStage(sampleStage);
                QualityGate.check(jdbc, sampleStage, "TASK-" + id, Math.toIntExact(nextQuantity));
            }
            if (previousType != null) {
                event(task, "TYPE_CHANGE", old, old, 0, null, null,
                    "生产类型 " + photoProductionLabel(previousType) + " → " + photoProductionLabel(productionType));
                jdbc.update("UPDATE mes_print_task SET production_type=? WHERE task_id=?", productionType, id);
                task.put("type", productionType);
            }
            Timestamp now = Timestamp.valueOf(LocalDateTime.now());
            Object started = task.get("startedAt");
            if (started == null && Arrays.asList("IN_PROGRESS", "PARTIAL", "DONE").contains(status)) started = now;
            Timestamp completed = "DONE".equals(status) ? now : null;
            jdbc.update("UPDATE mes_print_task SET task_status=?,completed_qty=?,started_at=?,completed_at=?,row_version=row_version+1 WHERE task_id=?",
                status, nextQuantity, started, completed, id);
            event(task, actualReport ? "REPORT" : "CORRECTION", old, status, quantity, started, completed, remark);
            if (flowSampleCompletion) reportedSamples.put(workorderId, dispatchedAssignment);
        }
        for (long order : orders) {
            refreshOrder(order);
            if (reportedSamples.containsKey(order) && samplesComplete(order, reportedSamples.get(order))) {
                flowActions.completePrintedSampleInTransaction(order, operationId);
            }
        }
        jdbc.update("UPDATE mes_print_operation SET receipt_count=? WHERE operator_id=? AND operation_id=?", ids.size(), operator, operationId);
        return ids.size();
    }

    private static String photoProductionLabel(String type) {
        return "SAMPLE".equals(type) ? "样品" : "大货";
    }

    private void requirePhotoCompletion(List<Long> orders, long orderId, String productionType) {
        if (orders.size() != 1 || orders.get(0) != orderId) throw error(409, "请选择本订单的报工任务");
        if (!productionType.equals(PrintingPhotoWorkflowService.currentType(jdbc, orderId))) {
            throw error(409, "生产类型已变化，请刷新后重新确认");
        }
        if (!PrintingPhotoFacts.hasSavedPhotos(jdbc, orderId)) throw error(409, "请先上传本订单的照片");
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public void adjust(long taskId, Adjustment input) {
        lockTaskOrders(Collections.singletonList(taskId), false);
        Map<String, Object> task = task(taskId);
        if("SPLIT".equals(task.get("partialBatchState")) || (task.get("batchCode")!=null && "MERGED".equals(task.get("partialBatchState"))))
            throw error(409,"该订单或批次已转入批次汇总，历史报工记录不能再次更改");
        expectVersion(task, input.version);
        if (input.personId == null && input.dueDate == null && input.completedQty == null) throw error(400, "请选择派送人员、交期或纠正数量");
        String remark = field(input.remark, 1000, "备注");
        if (input.personId != null && input.personId != id(task, "personId")) {
            Map<String, Object> person = activePerson(input.personId);
            long assignment = id(task, "assignmentId");
            for (Map<String, Object> previous : jdbc.queryForList(TASK_COLUMNS + FROM + " WHERE a.assignment_id=? ORDER BY t.task_id", assignment)) {
                String status = (String) previous.get("status");
                String change = "派送转交 " + previous.get("personName") + " → " + person.get("name");
                event(previous, "TRANSFER", status, status, 0, previous.get("startedAt"), previous.get("completedAt"), change);
            }
            jdbc.update("UPDATE mes_print_assignment SET person_id=? WHERE assignment_id=?", input.personId, assignment);
            jdbc.update("UPDATE mes_print_task SET row_version=row_version+1 WHERE assignment_id=?", assignment);
        }
        if (input.dueDate != null) {
            Date due = input.dueDate.isEmpty() ? null : Date.valueOf(confirmedDate(input.dueDate, "交期"));
            jdbc.update("UPDATE mes_print_task SET due_date=?,row_version=row_version+1 WHERE task_id=?", due, taskId);
            Map<String, Object> current = task(taskId);
            String status = (String) current.get("status");
            String change = "确认交期 " + (due == null ? "清除" : due.toString());
            event(current, "ADJUST", status, status, 0, current.get("startedAt"), current.get("completedAt"),
                remark.isEmpty() ? change : change + " · " + field(remark, 960, "备注"));
        }
        if (input.completedQty != null && input.completedQty != id(task, "completedQty")) {
            Map<String, Object> current = task(taskId);
            String status = (String) current.get("status");
            Number target = (Number) current.get("targetQty");
            long corrected = input.completedQty;
            if(task.get("batchQuantity") instanceof Number && corrected>((Number)task.get("batchQuantity")).longValue())
                throw error(409,"修正数量不能超过本批实物数量");
            boolean quantityStatus = Arrays.asList("READY", "IN_PROGRESS", "PARTIAL", "EXCEPTION", "DONE").contains(status);
            if (remark.isEmpty()) throw error(400, "请填写数量纠正原因");
            if (corrected < 0 || corrected > 1000000000L || (!quantityStatus && corrected != 0)
                || ("PARTIAL".equals(status) && corrected == 0) || (target != null && (corrected > target.longValue()
                    || ("DONE".equals(status) && corrected != target.longValue()) || ("PARTIAL".equals(status) && corrected >= target.longValue())))) {
                throw error(409, "纠正数量与任务状态或目标数量不符");
            }
            long previousQuantity = id(current, "completedQty");
            jdbc.update("UPDATE mes_print_task SET completed_qty=?,row_version=row_version+1 WHERE task_id=?", corrected, taskId);
            event(current, "QUANTITY_CORRECTION", status, status, corrected - previousQuantity, current.get("startedAt"), current.get("completedAt"), remark);
        }
    }

    Map<String, Object> activePerson(long personId) {
        List<Map<String, Object>> rows = jdbc.queryForList("SELECT person_id AS id,person_name AS name FROM mes_print_person WHERE person_id=? AND active=1", personId);
        if (rows.isEmpty()) throw error(400, "请选择有效的派送人员");
        return rows.get(0);
    }

    Map<String, Object> task(long id) {
        List<Map<String, Object>> rows = jdbc.queryForList(TASK_COLUMNS + FROM + " WHERE t.task_id=?", id);
        if (rows.isEmpty()) throw error(404, "印刷任务不存在");
        return rows.get(0);
    }

    private void expectVersion(Map<String, Object> task, Long version) {
        if (version == null || id(task, "version") != version) throw error(409, "任务已变化，请刷新后重新确认");
    }

    private List<Long> lockTaskOrders(List<Long> taskIds, boolean lockFlows) {
        List<Long> orders = jdbc.queryForList("SELECT DISTINCT a.workorder_id FROM mes_print_task t JOIN mes_print_assignment a"
            + " ON a.assignment_id=t.assignment_id WHERE t.task_id IN (" + marks(taskIds.size()) + ") ORDER BY a.workorder_id",
            Long.class, taskIds.toArray());
        if (lockFlows && !orders.isEmpty()) {
            // Match order editing's flow-before-workorder lock order when a report can advance a sample.
            jdbc.queryForList("SELECT f.workorder_id FROM badge_order_flow f WHERE f.workorder_id IN (" + marks(orders.size())
                + ") ORDER BY f.workorder_id FOR UPDATE", Long.class, orders.toArray());
        }
        lockOrders(orders);
        return orders;
    }

    void lockOrders(List<Long> orders) {
        if (orders.isEmpty()) return;
        List<Long> locked=jdbc.queryForList("SELECT w.workorder_id FROM pro_workorder w WHERE w.workorder_id IN (" + marks(orders.size())
            + ") AND "+com.forgeflow.mes.order.ExecutionGuard.LEGACY_ORDER+" ORDER BY w.workorder_id FOR UPDATE", Long.class, orders.toArray());
        if (!locked.containsAll(orders)) throw error(409,"请核对工单，按批次流转的订单请在印刷批次待办报工");
    }

    private boolean stampingPilot(long orderId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_stamping_order"
            + " WHERE workorder_id=?)", Boolean.class, orderId));
    }

    private void requireCurrentSampleStage(Long stageId) {
        Boolean ready = stageId == null ? false : jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM badge_order_stage"
            + " WHERE stage_id=? AND stage_status='IN_PROGRESS' AND workshop_code_snapshot='FORGEFLOW-N015')", Boolean.class, stageId);
        if (!Boolean.TRUE.equals(ready)) throw error(409, "工单进入印刷样品工序后才能报样品完成");
    }

    private Long currentSampleAssignment(long orderId, long stageId) {
        List<Long> rows = jdbc.queryForList("SELECT a.assignment_id FROM badge_order_stage s"
            + " JOIN badge_order_flow_event e ON e.stage_id=s.stage_id AND e.attempt_no=s.attempt_no"
            + " AND e.event_type='PRINTING_TASK_ASSIGNED' JOIN mes_print_assignment a"
            + " ON a.assignment_id=CAST(e.remark AS UNSIGNED) AND a.workorder_id=s.workorder_id"
            + " WHERE s.workorder_id=? AND s.stage_id=? ORDER BY e.event_id DESC LIMIT 1",
            Long.class, orderId, stageId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private boolean isFirstSampleStage(Long stageId) {
        return stageId != null && Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM badge_order_stage"
            + " WHERE stage_id=? AND attempt_no=1)",Boolean.class,stageId));
    }

    private boolean samplesComplete(long orderId,Long assignmentId) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT COUNT(IF(" + OPEN + ",1,NULL))=0"
            + " AND COUNT(IF(t.task_status='DONE' AND t.completed_qty>0 AND EXISTS ("
            + "SELECT 1 FROM mes_print_event e WHERE e.task_id=t.task_id AND e.workorder_id=a.workorder_id"
            + " AND e.production_type='SAMPLE' AND e.event_type='REPORT' AND e.new_status IN ('PARTIAL','DONE')"
            + " GROUP BY e.task_id HAVING SUM(e.quantity_delta)>0 AND MAX(e.new_status='DONE')=1"
            + "),1,NULL))>0 FROM mes_print_task t JOIN mes_print_assignment a ON a.assignment_id=t.assignment_id"
            + " WHERE a.workorder_id=? AND t.production_type='SAMPLE'"
            + (assignmentId==null ? "" : " AND a.assignment_id=?"), Boolean.class,
            assignmentId==null ? new Object[]{orderId} : new Object[]{orderId,assignmentId}));
    }

    void refreshOrder(long orderId) {
        Map<String, Object> state = jdbc.queryForMap("SELECT COUNT(*) AS total,COUNT(IF(t.task_status='DONE',1,NULL)) AS done,"
            + "COUNT(IF(t.task_status='SKIPPED',1,NULL)) AS skipped,COUNT(IF(t.task_status='EXCEPTION',1,NULL)) AS exception_count,"
            + "COUNT(IF(t.task_status='CONFIRM',1,NULL)) AS confirm_count,COUNT(IF(t.task_status IN ('IN_PROGRESS','PARTIAL'),1,NULL)) AS started"
            + " FROM mes_print_task t JOIN mes_print_assignment a ON a.assignment_id=t.assignment_id WHERE a.workorder_id=?", orderId);
        long total = id(state, "total"), done = id(state, "done"), skipped = id(state, "skipped");
        String status = "READY";
        if (id(state, "exception_count") > 0) status = "EXCEPTION";
        else if (id(state, "confirm_count") > 0) status = "CONFIRM";
        else if (total == done + skipped) status = done == 0 ? "SKIPPED" : "DONE";
        else if (done + id(state, "started") > 0) status = "IN_PROGRESS";
        jdbc.update("INSERT INTO mes_print_order_state(workorder_id,print_status) VALUES(?,?) ON DUPLICATE KEY UPDATE print_status=VALUES(print_status)", orderId, status);
    }

    void event(Map<String, Object> task, String kind, String from, String to, long quantity, Object started, Object completed, String remark) {
        jdbc.update("INSERT INTO mes_print_event(task_id,workorder_id,design_no,operator_id,operator_name,person_id,person_name,color_raw,"
            + "production_type,product_version,batch,event_type,old_status,new_status,quantity_delta,started_at,completed_at,remark)"
            + " VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", task.get("id"), task.get("workorderId"), task.get("designNo"),
            SecurityUtils.getUserId(), SecurityUtils.getUsername(), task.get("personId"), task.get("personName"), task.get("colorRaw"),
            task.get("type"), task.get("productVersion"), task.get("batch"), kind, from, to, quantity, started, completed, remark);
    }

    private static String marks(int size) { return String.join(",", Collections.nCopies(size, "?")); }
}
