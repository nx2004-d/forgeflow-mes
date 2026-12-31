package com.forgeflow.mes.order.coloring.v2;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.mes.order.quality.QualityGate;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.order.BusinessDateRange;
import com.forgeflow.mes.order.OrderArtworkService;
import com.forgeflow.mes.order.OrderFields;
import com.forgeflow.mes.order.ReviewArtwork;
import com.forgeflow.mes.order.PlatingService;
import com.forgeflow.mes.order.StagePhotoService;
import com.forgeflow.mes.order.StageExceptionService;
import com.forgeflow.mes.order.routing.ColoringReturn;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.ResultSetExtractor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.multipart.MultipartFile;
import java.util.*;

/**
 * Independent coloring workbench service (v2). All business data lives in the four
 * mes_coloring_* v2 tables; only workorder_id is retained to advance the main order.
 */
@Service
public class ColoringV2Service {
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private StageExceptionService stageExceptions;
    private boolean mobileEnabled;

    @org.springframework.beans.factory.annotation.Autowired(required=false)
    void enableMobile(com.forgeflow.mes.order.PlatingMobileService mobile) {
        mobileEnabled=true;
    }

    /** Production nodes that carry the coloring progress photos. */
    public static final String NODE_COLORING_PROCESS = "FORGEFLOW-N011";
    public static final String NODE_COLORING_SAMPLE_PROCESS = "FORGEFLOW-N013";
    /** The node that receives the inspection photos when the report is confirmed. */
    public static final String NODE_COLORING_SAMPLE = "FORGEFLOW-N014";
    /** The two nodes that are uploaded inside the progress step. */
    private static final List<String> PROGRESS_NODES = Arrays.asList(NODE_COLORING_PROCESS, NODE_COLORING_SAMPLE_PROCESS);
    private static final List<String> SNAPSHOT_TEXT_FIELDS = Arrays.asList(
        "serialNo", "orderNo", "orderDate", "designNo", "processRequirement", "currentStage");
    private static final List<String> TASK_BOARD_PRODUCTION_FIELDS = Arrays.asList(
        "id", "serialNo", "orderNo", "batchNo", "model", "styleName", "quantity", "orderQuantity", "assignedQty", "remainingQty", "assignmentPhase",
        "status", "currentStep", "todo", "artworkCount", "artworkId", "platingPending", "platingOrderQuantity", "rework", "rootSerialNo", "batchCode");

    /**
     * The steps of the coloring flow, in the order the operator walks through them.
     * The flow is strictly serial: only the current step accepts input, every later
     * step is read-only until the previous one is finished.
     */
    public static final String STEP_RECEIVE = "RECEIVE";
    public static final String STEP_ASSIGN = "ASSIGN";
    public static final String STEP_PROGRESS = "PROGRESS";
    public static final String STEP_INSPECT = "INSPECT";
    public static final String STEP_REPORT = "REPORT";
    public static final String STEP_DONE = "DONE";

    private final JdbcTemplate jdbc;
    private final BadgeFlowActionService flows;
    private final List<QrPayloadParser> parsers;
    private final BatchEvidenceStore files;
    private final StagePhotoService stagePhotos;
    private final ObjectMapper json;
    private final OrderArtworkService artworks;

    private static final String WORK_ORDER = " FROM mes_coloring_job j LEFT JOIN pro_workorder w ON w.workorder_id=j.workorder_id"
        + " LEFT JOIN mes_partial_rework_batch pb ON pb.workorder_id=w.workorder_id AND pb.parent_order_id IS NOT NULL"
        + " LEFT JOIN pro_workorder root_order ON root_order.workorder_id=pb.root_order_id";
    public static final String PENDING_INTAKE = com.forgeflow.mes.order.ExecutionGuard.LEGACY_FLOW+" AND s.workshop_code_snapshot='FORGEFLOW-N011'"
        + " AND s.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS') AND w.quantity>0"
        + " AND NOT EXISTS (SELECT 1 FROM mes_coloring_job j WHERE j.stage_id=s.stage_id AND j.status<>'DONE')"
        + " AND EXISTS (SELECT 1 FROM badge_order_stage sample_process WHERE sample_process.flow_id=s.flow_id"
        + " AND sample_process.seq_no>0 AND sample_process.workshop_code_snapshot='FORGEFLOW-N013')"
        + " AND EXISTS (SELECT 1 FROM badge_order_stage sample WHERE sample.flow_id=s.flow_id"
        + " AND sample.seq_no>0 AND sample.workshop_code_snapshot='FORGEFLOW-N014')";
    private static final String ACTIVE_INTAKE = " FROM badge_order_flow f"
        + " JOIN pro_workorder w ON w.workorder_id=f.workorder_id"
        + " JOIN badge_order_stage s ON s.stage_id=f.current_stage_id AND s.flow_id=f.flow_id"
        + " JOIN md_workshop d ON d.workshop_id=s.workshop_id AND d.enable_flag='Y'"
        + " LEFT JOIN mes_partial_rework_batch pb ON pb.workorder_id=w.workorder_id AND pb.parent_order_id IS NOT NULL"
        + " LEFT JOIN pro_workorder root ON root.workorder_id=pb.root_order_id"
        + " WHERE f.flow_status='ACTIVE' AND w.status<>'CANCELED' AND " + PENDING_INTAKE;
    private static final String SUMMARY_COLUMNS = "w.serial_no AS order_serial_no,w.workorder_code AS order_code,w.quantity AS order_quantity,"
        + "root_order.serial_no AS rootSerialNo,pb.batch_code AS batchCode,"
        + "(SELECT COUNT(*) FROM pro_workorder_artwork a WHERE a.workorder_id=COALESCE(pb.root_order_id,j.workorder_id) AND a.status='READY') AS artwork_count,"
        + "(SELECT a.artwork_id FROM pro_workorder_artwork a WHERE a.workorder_id=COALESCE(pb.root_order_id,j.workorder_id) AND a.status='READY' "
        + "ORDER BY a.sort_order,a.artwork_id LIMIT 1) AS artwork_id";

    public ColoringV2Service(JdbcTemplate jdbc, BadgeFlowActionService flows,
                             ObjectProvider<QrPayloadParser> parsers,
                             BatchEvidenceStore files,
                             ObjectProvider<StagePhotoService> stagePhotos,
                             ObjectMapper json, OrderArtworkService artworks) {
        this.jdbc = jdbc;
        this.flows = flows;
        List<QrPayloadParser> found = new ArrayList<>();
        parsers.orderedStream().forEach(found::add);
        this.parsers = found;
        this.files = files;
        this.stagePhotos = stagePhotos.getIfAvailable();
        this.json = json;
        this.artworks = artworks;
    }

    // ---------- access ----------

    private void access() {
        if (!canQueryColoring(SecurityUtils.getLoginUser()))
            throw bad("没有上色进度查看权限", 403);
    }

    private void requireOperator() {
        if (!canOperateColoring(SecurityUtils.getLoginUser()))
            throw bad("仅上色管理员可操作", 403);
    }

    public static boolean canOperateColoring(LoginUser user) {
        if (user == null || user.getUser() == null) return false;
        if (SecurityUtils.isAdmin(user.getUserId())) return true;
        return !"admin".equalsIgnoreCase(user.getUsername()) && user.getUser().getRoles() != null
            && user.getUser().getRoles().stream().anyMatch(role -> "coloring_operator".equals(role.getRoleKey()))
            && user.getPermissions() != null && user.getPermissions().contains("mes:coloring:work");
    }

    static boolean canQueryColoring(LoginUser user) {
        return canOperateColoring(user);
    }

    // ---------- listing & detail ----------

    @Transactional(readOnly = true)
    public Map<String, Object> designSnapshot() {
        access();
        return jdbc.query(
            "SELECT range_start, range_end, DATE_FORMAT(captured_at, '%Y-%m-%d %H:%i:%s') AS captured_at, rows_json "
                + "FROM mes_coloring_design_snapshot WHERE snapshot_id=1",
            (ResultSetExtractor<Map<String, Object>>) rs -> {
                if (!rs.next()) {
                    return Collections.singletonMap("rows", Collections.emptyList());
                }
                Map<String, Object> snapshot = new LinkedHashMap<>();
                snapshot.put("rangeStart", rs.getString("range_start"));
                snapshot.put("rangeEnd", rs.getString("range_end"));
                snapshot.put("capturedAt", rs.getString("captured_at"));
                snapshot.put("rows", snapshotRows(rs.getString("rows_json")));
                return snapshot;
            });
    }

    private ArrayNode snapshotRows(String storedRows) {
        JsonNode data;
        try {
            data = json.readTree(storedRows);
        } catch (JsonProcessingException ex) {
            throw bad("上色设计号快照数据格式错误", 500);
        }
        if (!data.isArray()) {
            throw bad("上色设计号快照数据格式错误", 500);
        }
        ArrayNode rows = json.createArrayNode();
        for (JsonNode record : data) {
            ObjectNode row = rows.addObject();
            for (String field : SNAPSHOT_TEXT_FIELDS) {
                JsonNode value = record.path(field);
                if (!value.isTextual()) {
                    throw bad("上色设计号快照数据格式错误", 500);
                }
                row.set(field, value);
            }
            JsonNode quantity = record.path("quantity");
            if (!quantity.isNumber()) {
                throw bad("上色设计号快照数据格式错误", 500);
            }
            row.set("quantity", quantity);
        }
        return rows;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> jobs(Map<String, String> filters) {
        access();
        int page = page(filters.get("pageNum"), 1, Integer.MAX_VALUE);
        int size = page(filters.get("pageSize"), 10, 100);
        BusinessDateRange dates = BusinessDateRange.parse(filters.get("dateFrom"), filters.get("dateTo"));
        Map<String,Object> result = jobs(filters, dates, (long) (page - 1) * size, size);
        result.put("pageNum", page);
        result.put("pageSize", size);
        return result;
    }

    private Map<String,Object> jobs(Map<String,String> filters, BusinessDateRange dates, long offset, int size) {
        String search = c(filters.get("search"));
        String status = statusCode(c(filters.get("status")));
        // 待进度 selects the WAIT_ASSIGN rows whose split already covers the
        // received batch, so it needs a join instead of a status comparison.
        boolean progressOnly = "WAIT_ASSIGN_PROGRESS".equals(status);
        // 未分工 is the complementary subset: the split is still short.
        boolean assignOnly = "WAIT_ASSIGN_UNSPLIT".equals(status);
        // The three workbench filters required by the process review:
        // 未完成 = any job not yet done; 已完成 = done; 反馈 = jobs whose order has feedback.
        boolean unfinishedOnly = "UNFINISHED".equals(status);
        boolean feedbackOnly = "FEEDBACK".equals(status);
        StringBuilder where = new StringBuilder(" WHERE 1=1");
        List<Object> args = new ArrayList<>();
        if (!search.isEmpty()) {
            where.append(" AND (j.order_no LIKE ? OR w.workorder_code LIKE ? OR j.batch_no LIKE ? OR j.model LIKE ?"
                + " OR j.style_name LIKE ? OR CAST(w.serial_no AS CHAR) LIKE ? OR j.design_no LIKE ? OR CAST(root_order.serial_no AS CHAR) LIKE ? OR pb.batch_code LIKE ?)");
            for (int i=0;i<9;i++) args.add("%"+search+"%");
        }
        if (feedbackOnly) {
            // The feedback filter reads the table that ships with its own migration;
            // without it there is simply nothing to show.
            if (feedbackTablesReady())
                where.append(" AND EXISTS (SELECT 1 FROM mes_coloring_feedback fb WHERE fb.workorder_id=j.workorder_id)");
            else where.append(" AND 1=0");
        } else if ("ROUTE_REWORK".equals(status)) {
            where.append(" AND j.status<>'DONE' AND ").append(ColoringReturn.JOB_EXISTS);
        } else if (unfinishedOnly) {
            where.append(" AND j.status<>'DONE'");
        } else if (progressOnly) {
            where.append(" AND j.status='WAIT_ASSIGN' AND (COALESCE(j.received_qty, j.quantity) - COALESCE("
                + "(SELECT SUM(a.quantity) FROM mes_coloring_assignment a WHERE a.job_id=j.job_id AND a.voided=0),0)) <= 0");
        } else if (assignOnly) {
            where.append(" AND j.status='WAIT_ASSIGN' AND (COALESCE(j.received_qty, j.quantity) - COALESCE("
                + "(SELECT SUM(a.quantity) FROM mes_coloring_assignment a WHERE a.job_id=j.job_id AND a.voided=0),0)) > 0");
        } else if (!status.isEmpty()) { where.append(" AND j.status=?"); args.add(status); }
        String from = WORK_ORDER;
        if (dates.active()) {
            from += " JOIN badge_order_stage s ON s.stage_id=j.stage_id AND s.workorder_id=j.workorder_id"
                + " AND s.workshop_code_snapshot='FORGEFLOW-N011'";
            where.append(dates.stageArrivals("s", args));
            // A past job can retain the stage ID after a rework round. A later handoff
            // is never evidence for the initial arrival of the already-completed job.
            where.append(" AND (j.status<>'DONE' OR COALESCE(s.handed_off_at,s.received_at)<=j.updated_at)");
        }
        int total = jdbc.queryForObject("SELECT COUNT(*)" + from + where, Integer.class, args.toArray());
        List<Object> pageArgs = new ArrayList<>(args);
        pageArgs.add(size); pageArgs.add(offset);
        List<Map<String,Object>> rows = size == 0 ? Collections.emptyList() : jdbc.queryForList(
            "SELECT j.*," + SUMMARY_COLUMNS + from + where + " ORDER BY j.job_id DESC LIMIT ? OFFSET ?", pageArgs.toArray());
        rows.forEach(this::decorate);
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("rows", rows); result.put("total", total);
        return result;
    }

    @Transactional(readOnly = true)
    public Map<String,Object> taskBoard(Map<String,String> filters) {
        access();
        int page = page(filters.get("pageNum"), 1, Integer.MAX_VALUE);
        int size = page(filters.get("pageSize"), 10, 100);
        String status = c(filters.get("status"));
        BusinessDateRange dates = BusinessDateRange.parse(filters.get("dateFrom"), filters.get("dateTo"));
        String code = statusCode(status);
        boolean designOnly = "DESIGN".equalsIgnoreCase(status) || "设计订单".equals(status);
        boolean all = status.isEmpty() || "全部".equals(status) || "ALL".equalsIgnoreCase(status);
        // The three workbench tabs replace the old per-stage tabs. 未完成 covers every
        // unfinished item: the pending receipt queue, the design orders that have not
        // started yet, and the production tasks that are not done yet.
        boolean unfinished = "UNFINISHED".equals(code);
        // An unstarted design can be browsed without a range; it has no coloring arrival.
        boolean includeDesign = !dates.active() && (designOnly || all || unfinished);
        boolean routeRework="ROUTE_REWORK".equals(code);
        boolean includeIntake = !designOnly && (all || unfinished || routeRework || "WAIT_RECEIVE".equals(code));
        String search = c(filters.get("search"));
        long offset = (long) (page - 1) * size;
        List<Object> intakeParams=new ArrayList<>();
        String intakeSql=includeIntake?pendingIntakeQuery(search,routeRework,dates,intakeParams):null;
        long intakeTotal=includeIntake?jdbc.queryForObject("SELECT COUNT(*) FROM ("+intakeSql+") total",Long.class,intakeParams.toArray()):0;
        List<Map<String,Object>> rows = new ArrayList<>();
        if(offset<intakeTotal) {
            List<Object> args=new ArrayList<>(intakeParams);
            args.add(size); args.add(offset);
            List<Map<String,Object>> intake=jdbc.queryForList(intakeSql+" ORDER BY handedOffAt DESC,stageId DESC LIMIT ? OFFSET ?",args.toArray());
            for(Map<String,Object> item:intake) {
                item.remove("handedOffAt");
                item.put("rework",ColoringReturn.current(jdbc,n(item.get("stageId")),n(item.get("attemptNo"))));
            }
            rows.addAll(intake);
        }
        int productionTotal = 0;
        if (!designOnly) {
            Map<String,String> productionFilters = new LinkedHashMap<>(filters);
            // Only the unrestricted tab drops the production filter; the other tabs
            // keep their own completion or feedback condition.
            if (all) productionFilters.remove("status");
            Map<String,Object> production = jobs(productionFilters, dates, Math.max(0L, offset - intakeTotal), size - rows.size());
            productionTotal = ((Number) production.get("total")).intValue();
            @SuppressWarnings("unchecked")
            List<Map<String,Object>> productionRows = (List<Map<String,Object>>) production.get("rows");
            for (Map<String,Object> row : productionRows) {
                Map<String,Object> item = new LinkedHashMap<>();
                item.put("kind", "PRODUCTION");
                item.put("key", "production:" + row.get("id"));
                for (String field : TASK_BOARD_PRODUCTION_FIELDS) item.put(field, row.get(field));
                item.put("receivedQty", row.get("received_qty"));
                rows.add(item);
            }
        }

        List<Map<String,Object>> design = includeDesign ? taskBoardDesign(search) : Collections.emptyList();
        if (intakeTotal>0 && !design.isEmpty()) {
            List<Object> args=new ArrayList<>(intakeParams);
            for(Map<String,Object> item:design) args.add(item.get("serialNo"));
            Set<String> pendingSerials=new HashSet<>(jdbc.queryForList("SELECT serialNo FROM ("+intakeSql+") intake WHERE serialNo IN ("+
                String.join(",",Collections.nCopies(design.size(),"?"))+")",String.class,args.toArray()));
            design.removeIf(item -> pendingSerials.contains(item.get("serialNo")));
        }
        int designOffset = (int) Math.min(design.size(), Math.max(0L, offset - productionTotal - intakeTotal));
        int designEnd = Math.min(design.size(), designOffset + size - rows.size());
        rows.addAll(design.subList(designOffset, designEnd));

        Map<String,Object> result = new LinkedHashMap<>();
        result.put("rows", rows);
        result.put("total", (long) productionTotal + intakeTotal + design.size());
        result.put("pageNum", page);
        result.put("pageSize", size);
        result.put("reworkPendingCount",reworkPendingCount());
        return result;
    }

    private int reworkPendingCount() {
        long actor=SecurityUtils.getUserId();
        return ColoringReturn.pendingCount(jdbc,actor,SecurityUtils.isAdmin(actor));
    }

    private String pendingIntakeQuery(String search,boolean routeRework,BusinessDateRange dates,List<Object> params) {
        LoginUser actor = SecurityUtils.getLoginUser();
        String scope = ACTIVE_INTAKE;
        if (!actor.getUser().isAdmin()) {
            scope += " AND EXISTS (SELECT 1 FROM badge_user_department d"
                + " WHERE d.workshop_id=s.workshop_id AND d.user_id=?)";
            params.add(actor.getUserId());
        }
        if (!search.isEmpty()) {
            String term = "%" + search.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            scope += " AND (CAST(w.serial_no AS CHAR) LIKE ? ESCAPE '!'"
                + " OR w.workorder_code LIKE ? ESCAPE '!' OR w.design_no LIKE ? ESCAPE '!' OR CAST(root.serial_no AS CHAR) LIKE ? ESCAPE '!' OR pb.batch_code LIKE ? ESCAPE '!')";
            params.add(term);
            params.add(term);
            params.add(term);
            params.add(term);
            params.add(term);
        }
        scope += dates.stageArrivals("s",params);
        String select="SELECT 'INTAKE' AS kind,CONCAT('intake:',s.stage_id,':',s.attempt_no) AS `key`,"
            + " CAST(w.serial_no AS CHAR) AS serialNo,w.workorder_code AS payload,w.workorder_id AS workorderId,"
            + " s.stage_id AS stageId,s.attempt_no AS attemptNo,w.quantity,s.handed_off_at AS handedOffAt,"
            + "root.serial_no AS rootSerialNo,pb.batch_code AS batchCode,"
            + " CAST(0 AS UNSIGNED) AS artworkCount,'WAIT_RECEIVE' AS status"
            + scope;
        return routeRework?"SELECT pending.* FROM ("+select+") pending WHERE "+ColoringReturn.INTAKE_EXISTS:select;
    }

    private List<Map<String,Object>> taskBoardDesign(String search) {
        ArrayNode snapshot = jdbc.query("SELECT rows_json FROM mes_coloring_design_snapshot WHERE snapshot_id=1",
            (ResultSetExtractor<ArrayNode>) rs -> rs.next() ? snapshotRows(rs.getString("rows_json")) : json.createArrayNode());
        Map<Long,JsonNode> quantities = new TreeMap<>(Comparator.reverseOrder());
        for (JsonNode row : snapshot) {
            String serial = row.path("serialNo").asText();
            if (!search.isEmpty() && !serial.contains(search)) continue;
            long number;
            try { number = Long.parseLong(serial); }
            catch (NumberFormatException ex) { throw bad("设计订单流水号格式错误", 500); }
            if (number <= 0 || !Long.toString(number).equals(serial)) throw bad("设计订单流水号格式错误", 500);
            quantities.putIfAbsent(number, row.path("quantity"));
        }
        if (quantities.isEmpty()) return Collections.emptyList();

        String placeholders = String.join(",", Collections.nCopies(quantities.size(), "?"));
        List<Map<String,Object>> orders = jdbc.queryForList("SELECT w.serial_no,"
            + "EXISTS(SELECT 1 FROM mes_coloring_job j WHERE j.workorder_id=w.workorder_id) AS has_job,"
            + "(SELECT COUNT(*) FROM pro_workorder_artwork a WHERE a.workorder_id=w.workorder_id AND a.status='READY') AS artwork_count,"
            + "(SELECT a.artwork_id FROM pro_workorder_artwork a WHERE a.workorder_id=w.workorder_id AND a.status='READY' "
            + "ORDER BY a.sort_order,a.artwork_id LIMIT 1) AS artwork_id FROM pro_workorder w WHERE w.serial_no IN ("
            + placeholders + ")", quantities.keySet().toArray());
        Map<Long,Map<String,Object>> bySerial = new HashMap<>();
        for (Map<String,Object> order : orders) bySerial.put(((Number) order.get("serial_no")).longValue(), order);

        List<Map<String,Object>> rows = new ArrayList<>();
        for (Map.Entry<Long,JsonNode> entry : quantities.entrySet()) {
            long serial = entry.getKey();
            Map<String,Object> order = bySerial.getOrDefault(serial, Collections.emptyMap());
            Object hasJob = order.get("has_job");
            if (Boolean.TRUE.equals(hasJob) || hasJob instanceof Number && ((Number) hasJob).intValue() != 0) continue;
            Map<String,Object> item = new LinkedHashMap<>();
            item.put("kind", "DESIGN");
            item.put("key", "design:" + serial);
            item.put("serialNo", Long.toString(serial));
            item.put("quantity", entry.getValue().numberValue());
            item.put("artworkCount", order.getOrDefault("artwork_count", 0));
            item.put("artworkId", order.get("artwork_id"));
            rows.add(item);
        }
        return rows;
    }

    @Transactional(readOnly = true)
    public List<Map<String,Object>> designArtworks(long serialNo) {
        access();
        return artworks.coloringDesignList(serialNo);
    }

    @Transactional(readOnly = true)
    public OrderArtworkService.Content designArtworkContent(long serialNo, long artworkId, boolean thumbnail) {
        access();
        return artworks.coloringDesignContent(serialNo, artworkId, thumbnail);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> detail(long id) {
        access();
        List<Map<String,Object>> candidates = jdbc.queryForList("SELECT j.*,s.attempt_no AS attemptNo,"
            + "s.stage_status AS stageStatus,f.version AS flowVersion,f.current_stage_id AS currentStageId,"
            + "w.design_no AS orderDesignNo," + SUMMARY_COLUMNS + WORK_ORDER
            + " LEFT JOIN badge_order_stage s ON s.workorder_id=j.workorder_id AND s.stage_id=j.stage_id"
            + " LEFT JOIN badge_order_flow f ON f.flow_id=s.flow_id WHERE j.job_id=?", id);
        if (candidates.isEmpty()) throw bad("上色工单不存在", 404);
        Map<String,Object> job = candidates.get(0);
        Map<String,Object> result = new LinkedHashMap<>(job);
        if (job.get("stage_id") != null && "WAIT_RECEIVE".equals(val(job,"status"))) {
            long stageId = stageIdOf(job);
            Map<String,Object> stage = stage(stageId);
            Integer quantity = exceptionalIntakeQuantity(workorderOfRow(job), stageId, n(stage.get("attempt_no")));
            if (quantity != null) result.put("quantity", quantity);
        }
        result.put("id", id);
        result.put("batchNo", val(job, "batch_no"));
        result.put("workOrderNo", val(job, "order_no"));
        result.put("designNo", val(job, "design_no"));
        result.put("model", val(job, "model"));
        putOrderSummary(result);
        Map<String,Object> summary = assignmentSummary(id);
        result.put("todo", "REWORK".equals(val(job, "status")) ? "待返工" : stepLabel(currentStep(job, summary)));
        List<Map<String,Object>> shares=assignments(id);
        result.put("assignments", shares);
        List<Map<String,Object>> inspectionRows=inspections(id);
        result.put("inspections", inspectionRows);
        Integer sampleProcessQuantity = substageReceiptQuantity(job, NODE_COLORING_SAMPLE_PROCESS);
        Integer sampleQuantity = substageReceiptQuantity(job, NODE_COLORING_SAMPLE);
        Integer inspectionQuantity = sampleQuantity == null ? sampleProcessQuantity : sampleQuantity;
        Integer inspectionPending = inspectionQuantity == null ? null : pendingExceptionalInspection(id, inspectionQuantity);
        result.put("sampleProcessReceiptQuantity", sampleProcessQuantity);
        result.put("sampleReceiptQuantity", sampleQuantity);
        result.put("inspectionReceiptQuantity", inspectionQuantity);
        result.put("inspectionPendingQuantity", inspectionPending);
        result.put("inspectionProgress", inspectionProgress(id, inspectionPending));
        String inspectionHold = inspectionQuantity == null ? null : coloringReleaseHold(job, false);
        String reportHold = "WAIT_REPORT".equals(val(job, "status")) ? coloringReleaseHold(job, true) : null;
        result.put("inspectionBlockedReason", inspectionHold);
        result.put("reportBlockedReason", reportHold);
        List<Map<String,Object>> reportRows = reports(id);
        result.put("reports", reportRows);
        result.put("assignmentSummary", summary);
        result.put("platingPending",summary.get("platingPending"));
        result.put("platingOrderQuantity",summary.get("platingOrderQuantity"));
        result.put("platingBlockers", Boolean.TRUE.equals(summary.get("platingPending"))
            ? PlatingService.coloringBlockers(jdbc, id) : Collections.emptyList());
        result.put("upstreamPendingStage", Boolean.TRUE.equals(summary.get("platingPending"))
            ? upstreamPendingStage(job) : null);
        if ("DONE".equals(val(job, "status")) && !reportRows.isEmpty()) {
            Map<String,Object> handoff = reportedHandoff(id, val(reportRows.get(reportRows.size()-1), "operation_id"));
            result.put("nextStage", handoff.get("nextStage"));
        }
        result.put("progress", progress(id));
        // The feedback target is chosen from a list, and the operator only knows the
        // Chinese name of a workshop, so the whole stage chain of this order travels
        // with the detail instead of a free text field with a workshop code in it.
        result.put("stages", stagesOfWorkorder(workorderOfRow(job)));
        result.put("currentStep", currentStep(job, summary));
        Map<String,Object> returned=job.get("stage_id")==null?null:ColoringReturn.job(jdbc,stageIdOf(job),id,true);
        result.put("rework",returned);
        Map<String,Object> flags=stepFlags(job, summary, inspectionPending, inspectionHold, reportHold);
        if(!ColoringReturn.canReceive(returned)) flags.put("canReceive",false);
        result.put("stepFlags",flags);
        // The feedback tables ship with their own migration; the detail page must
        // still open when that migration has not been applied yet.
        result.put("feedbacks", feedbackTablesReady() ? feedbacksOfWorkorder(workorderOfRow(job)) : Collections.emptyList());
        result.put("sampleDecision", feedbackTablesReady() ? sampleDecision(id) : null);
        result.put("canOperate", canOperateColoring(SecurityUtils.getLoginUser()));
        if (job.get("stage_id") != null && !"DONE".equals(val(job,"status"))) {
            List<Map<String,Object>> originals=ReviewArtwork.originals(jdbc,workorderOfRow(job));
            result.put("artworkCount", originals.stream().filter(row->row.get("artworkId")!=null).count());
            result.put("artworkId", originals.size()==1 ? originals.get(0).get("artworkId") : null);
            List<Object> counts=new ArrayList<>();
            for (Map<String,Object> row : shares) counts.add(Arrays.asList(
                row.get("id"),row.get("worker_name"),row.get("quantity"),row.get("voided")));
            for (Map<String,Object> row : inspectionRows) counts.add(Arrays.asList(
                row.get("inspection_id"),row.get("assignment_id"),row.get("passed_qty"),row.get("rejected_qty"),row.get("rework_qty")));
            String scope=OrderFields.hash(Arrays.asList(
                originals, job.get("flowVersion"),job.get("currentStageId"),
                job.get("stage_id"), job.get("stageStatus"), job.get("attemptNo"), id, job.get("batch_no"),
                job.get("status"), job.get("quantity"), job.get("received_qty"), job.get("color_name"), job.get("color_code"),
                inspectionQuantity, inspectionPending, counts));
            List<Long> photos=jdbc.queryForList("SELECT photo_id FROM mes_coloring_progress_photo"
                +" WHERE job_id=? AND removed_at IS NULL ORDER BY photo_id",Long.class,id);
            result.put("reviewVersion",scope+"."+OrderFields.hash(photos));
        }
        return result;
    }

    private void checkReview(long id, Map<String,Object> body) {
        // Older mobile clients submit without a snapshot. New web requests carry the reviewed version.
        if (!body.containsKey("reviewVersion")) return;
        Object current = detail(id).get("reviewVersion");
        if (current == null || !current.equals(body.get("reviewVersion")))
            throw bad("上色批次、图稿、分工、照片或数量已变化，请刷新重新核对",409);
    }

    private long workorderOfRow(Map<String,Object> job) {
        Object value = job.get("workorder_id");
        return value instanceof Number ? ((Number)value).longValue() : 0L;
    }

    /**
     * Every stage of the order, in sequence, with the workshop name the operator
     * recognises. Used to offer the feedback target as a list instead of asking for
     * a workshop code, which nobody on the floor remembers.
     */
    private List<Map<String,Object>> stagesOfWorkorder(long workorderId) {
        return jdbc.queryForList(
            "SELECT s.stage_id, s.seq_no, s.workshop_code_snapshot AS workshop_code,"
                + " COALESCE(w.workshop_name, s.workshop_code_snapshot) AS workshop_name, s.stage_status"
                + " FROM badge_order_stage s LEFT JOIN md_workshop w ON w.workshop_code=s.workshop_code_snapshot"
                + " WHERE s.workorder_id=? AND s.seq_no>0 ORDER BY s.seq_no", workorderId);
    }

    /** Only identify a preceding stage when the main order actually points to it. */
    private Map<String,Object> upstreamPendingStage(Map<String,Object> job) {
        if ("DONE".equals(val(job, "status"))) return null;
        List<Map<String,Object>> rows = jdbc.queryForList(
            "SELECT p.stage_id AS stageId,p.workshop_name_snapshot AS workshopName,"
                + "p.workshop_code_snapshot AS workshopCode,p.stage_status AS status"
                + " FROM badge_order_flow f JOIN badge_order_stage p ON p.stage_id=f.current_stage_id AND p.flow_id=f.flow_id"
                + " JOIN badge_order_stage s ON s.stage_id=? AND s.flow_id=f.flow_id"
                + " WHERE f.workorder_id=? AND f.flow_status='ACTIVE' AND p.seq_no>0 AND p.seq_no<s.seq_no"
                + " AND CONCAT(s.stage_id,':',s.attempt_no)=?"
                + " AND p.stage_status NOT IN ('DONE','SKIPPED') AND p.workshop_code_snapshot NOT IN ('FORGEFLOW-N008','FORGEFLOW-N009')",
            job.get("stage_id"), workorderOfRow(job), job.get("source_record_id"));
        return rows.isEmpty() ? null : rows.get(0);
    }

    /**
     * The flow stage of a coloring job. The jobs migrated from the older sample
     * flow carry no stage, so the caller has to fail with a clear message instead
     * of dereferencing a null id.
     */
    private long stageIdOf(Map<String,Object> job) {
        Object value = job.get("stage_id");
        if (value == null) throw bad("该上色作业没有绑定上色工序，无法继续办理", 409);
        return ((Number) value).longValue();
    }

    /** Order-level feedback stream of a job's work order (public endpoint). */
    @Transactional(readOnly = true)
    public List<Map<String,Object>> feedbacks(long jobId) {
        access();
        return feedbacksOfWorkorder(workorderOf(jobId));
    }

    /** Order-level feedback stream shown in the coloring task detail. */
    private List<Map<String,Object>> feedbacksOfWorkorder(long workorderId) {
        return jdbc.queryForList(
            "SELECT feedback_id, workorder_id, job_id, source_stage, source_name, direction, target_stage,"
                + " content, created_by, DATE_FORMAT(created_at,'%Y-%m-%d %H:%i') AS created_at"
                + " FROM mes_coloring_feedback WHERE workorder_id=? ORDER BY feedback_id", workorderId);
    }

    /** The latest sample decision (bulk confirmation or abandonment) of a job, or null. */
    private Map<String,Object> sampleDecision(long jobId) {
        List<Map<String,Object>> rows = jdbc.queryForList(
            "SELECT decision_id, decision, reason, created_name,"
                + " DATE_FORMAT(created_at,'%Y-%m-%d %H:%i') AS created_at"
                + " FROM mes_coloring_sample_decision WHERE job_id=? ORDER BY decision_id DESC LIMIT 1", jobId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private void putOrderSummary(Map<String,Object> row) {
        row.put("serialNo", val(row, "order_serial_no"));
        row.put("orderNo", first(val(row, "order_code"), val(row, "order_no")));
        row.put("styleName", val(row, "style_name"));
        row.put("workorderId", row.get("workorder_id"));
        row.put("artworkCount", row.get("artwork_count"));
        row.put("artworkId", row.get("artwork_id"));
        row.put("orderQuantity", row.get("order_quantity"));
    }

    /**
     * The report records of a job. Every record carries the photos of the quality
     * inspection it confirms, so the photos stay visible after the report is done.
     */
    private List<Map<String,Object>> reports(long jobId) {
        List<Map<String,Object>> rows = jdbc.queryForList(
            "SELECT * FROM mes_coloring_report WHERE job_id=? ORDER BY report_id", jobId);
        for (Map<String,Object> row : rows) {
            row.put("photos", photoRows("SELECT " + PHOTO_COLUMNS + " FROM mes_coloring_progress_photo "
                + "WHERE job_id=? AND inspection_id IS NOT NULL AND removed_at IS NULL ORDER BY photo_id", jobId));
        }
        return rows;
    }

    /**
     * The inspection records of a job. Each record carries the photos that were
     * uploaded with it, so the report step can show the very photos the quality
     * check confirmed. The person of the split is carried along, so the page can
     * show who was inspected and how many of their pieces passed.
     */
    private static final String PHOTO_COLUMNS = "photo_id AS id,original_name AS originalName,mime_type AS mimeType,"
        + "size_bytes AS sizeBytes,created_at AS createdAt";

    /** Run a photo query and add the URL the page uses to fetch the bytes. */
    private List<Map<String,Object>> photoRows(String sql, Object... args) {
        List<Map<String,Object>> rows = jdbc.queryForList(sql, args);
        rows.forEach(row -> row.put("contentUrl", "/photos/" + val(row, "id") + "/content"));
        return rows;
    }

    private List<Map<String,Object>> inspections(long jobId) {
        List<Map<String,Object>> rows = jdbc.queryForList(
            "SELECT i.*, a.worker_name FROM mes_coloring_inspection i"
            + " LEFT JOIN mes_coloring_assignment a ON a.assignment_id=i.assignment_id"
            + " WHERE i.job_id=? ORDER BY i.inspection_id", jobId);
        for (Map<String,Object> row : rows) {
            // 每条质检记录只带自己那个人的照片，历史任务级记录（assignment_id 为空）带任务级照片。
            row.put("photos", photosOfInspection(jobId, n(row.get("inspection_id")), ownerOf(row.get("assignment_id"))));
        }
        return rows;
    }

    /** Match the owner within the same submission, including older photos linked to its first row. */
    private List<Map<String,Object>> photosOfInspection(long jobId, long inspectionId, Long owner) {
        String sql = "SELECT " + PHOTO_COLUMNS + " FROM mes_coloring_progress_photo "
            + "WHERE job_id=? AND removed_at IS NULL AND inspection_id IN ("
            + "SELECT sibling.inspection_id FROM mes_coloring_inspection sibling"
            + " JOIN mes_coloring_inspection target ON target.job_id=sibling.job_id"
            + " AND target.operation_id=sibling.operation_id WHERE target.inspection_id=? AND target.job_id=?)";
        if (owner == null) {
            return photoRows(sql + " AND assignment_id IS NULL AND inspection_id=? ORDER BY photo_id",
                jobId, inspectionId, jobId, inspectionId);
        }
        // Ownerless uploads from older clients stay visible on their original record.
        return photoRows(sql + " AND (assignment_id=? OR (assignment_id IS NULL AND inspection_id=?)) ORDER BY photo_id",
            jobId, inspectionId, jobId, owner, inspectionId);
    }

    /** 0 / null from jdbc both mean "没有归属"，统一成可比较的 Long。 */
    private Long ownerOf(Object value) {
        if (value == null) return null;
        long id = ((Number) value).longValue();
        return id > 0 ? id : null;
    }

    private Map<String,Object> assignmentSummary(long jobId) {
        Map<String,Object> job = mobileEnabled
            ? jdbc.queryForMap("SELECT j.quantity,j.received_qty,j.source_type,s.stage_status,w.quantity AS orderQuantity"
                +" FROM mes_coloring_job j LEFT JOIN badge_order_stage s ON j.stage_id=s.stage_id"
                +" LEFT JOIN pro_workorder w ON w.workorder_id=j.workorder_id WHERE j.job_id=?",jobId)
            : jdbc.queryForMap("SELECT quantity,received_qty FROM mes_coloring_job WHERE job_id=?", jobId);
        // The split is planned against the received quantity, not against the order
        // quantity: the shop floor only distributes what actually arrived.
        Object received = job.get("received_qty");
        int total = received == null ? ((Number)job.get("quantity")).intValue() : ((Number)received).intValue();
        Integer assigned = jdbc.queryForObject("SELECT COALESCE(SUM(quantity),0) FROM mes_coloring_assignment WHERE job_id=? AND voided=0", Integer.class, jobId);
        int a = assigned == null ? 0 : assigned;
        int remain = total - a;
        String phase = a == 0 ? "UNASSIGNED" : remain > 0 ? "PARTIAL" : "FULL";
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("total", total); result.put("assigned", a); result.put("remain", remain); result.put("phase", phase);
        // The split is full when nothing is left to distribute. This is the gate that
        // unlocks the progress step.
        result.put("assignedFull", remain <= 0);
        if (mobileEnabled && "STAGE_HANDOFF".equals(job.get("source_type"))) {
            result.put("platingPending","BLOCKED".equals(job.get("stage_status")));
            result.put("platingOrderQuantity",job.get("orderQuantity"));
        }
        return result;
    }

    /**
     * The step the operator is currently on. The flow is strictly serial: the
     * receive step comes first, then the split, then the progress photos, then the
     * quality inspection and finally the report. A later step stays read-only until
     * the previous one is finished.
     */
    private String currentStep(Map<String,Object> job, Map<String,Object> summary) {
        String status = val(job, "status");
        switch (status) {
            case "WAIT_RECEIVE": return STEP_RECEIVE;
            case "WAIT_ASSIGN":
                // Within the split status the assigned total decides whether the
                // operator is still splitting or already shooting progress photos.
                return Boolean.TRUE.equals(summary.get("assignedFull")) ? STEP_PROGRESS : STEP_ASSIGN;
            case "WAIT_INSPECT": return STEP_INSPECT;
            case "REWORK": return STEP_INSPECT;
            case "WAIT_REPORT": return STEP_REPORT;
            case "DONE": return STEP_DONE;
            default: return STEP_RECEIVE;
        }
    }

    /**
     * Guard a write against the serial flow. The step that owns the write must be
     * the current one, otherwise the operator jumped ahead.
     */
    private void requireStep(Map<String,Object> job, String step, String message) {
        Map<String,Object> summary = assignmentSummary(n(job.get("job_id")));
        String current = currentStep(job, summary);
        if (current.equals(step)) return;
        // A rework unlocks the split again so the manpower can be rearranged.
        if ("REWORK".equals(val(job, "status")) && STEP_ASSIGN.equals(step)) return;
        throw bad(message, 409);
    }

    /** The split may only be edited while it is still the current step. */
    private void requireAssignable(Map<String,Object> job) {
        String status = val(job, "status");
        if ("DONE".equals(status)) throw bad("已完成批次不可再修改分工", 409);
        if ("WAIT_INSPECT".equals(status) || "WAIT_REPORT".equals(status))
            throw bad("已进入质检，分工不可再修改", 409);
        if ("WAIT_RECEIVE".equals(status)) throw bad("请先确认收料再分工", 409);
    }

    /**
     * The progress step is only reachable once the whole received batch has been
     * distributed. Splitting the batch first is what makes the flow serial.
     * Once the progress has started the step stays open, so a correction of the
     * split can never trap the operator in a locked step.
     */
    private void requireSplitComplete(long jobId, Map<String,Object> job) {
        if (progressUnlocked(jobId)) return;
        Map<String,Object> summary = assignmentSummary(jobId);
        throw bad("请先完成分工（实收 " + summary.get("total") + " 件，还差 " + summary.get("remain") + " 件未分配）再上传进度照片", 409);
    }

    /**
     * Whether the progress step accepts new photos. The step opens when the split
     * covers the received batch, and it stays open once the progress has started.
     */
    private boolean progressUnlocked(long jobId) {
        Map<String,Object> summary = assignmentSummary(jobId);
        if (Boolean.TRUE.equals(summary.get("assignedFull"))) return true;
        Integer started = jdbc.queryForObject(
            "SELECT COUNT(*) FROM mes_coloring_progress WHERE job_id=? AND (completed=1 OR EXISTS ("
            + "SELECT 1 FROM mes_coloring_progress_photo p WHERE p.job_id=mes_coloring_progress.job_id "
            + "AND p.workshop_code=mes_coloring_progress.workshop_code AND p.removed_at IS NULL))",
            Integer.class, jobId);
        return started != null && started > 0;
    }

    /**
     * The per-step permission flags. The page uses them to decide which step shows
     * its input controls; a locked step shows its history only.
     */
    private Map<String,Object> stepFlags(Map<String,Object> job, Map<String,Object> summary, Integer inspectionPending,
                                         String inspectionHold, String reportHold) {
        String status = val(job, "status");
        long jobId = n(job.get("job_id"));
        boolean received = !"WAIT_RECEIVE".equals(status);
        boolean splitFull = Boolean.TRUE.equals(summary.get("assignedFull"));
        boolean rework = "REWORK".equals(status);
        boolean progressOpen = (status.equals("WAIT_ASSIGN") && splitFull) || rework;
        boolean finished = "DONE".equals(status);
        Map<String,Object> flags = new LinkedHashMap<>();
        flags.put("canReceive", "WAIT_RECEIVE".equals(status));
        flags.put("canAssign", (status.equals("WAIT_ASSIGN") || rework) && !splitFull);
        flags.put("canEditAssign", status.equals("WAIT_ASSIGN") || rework);
        boolean batchPending=Boolean.TRUE.equals(summary.get("platingPending"));
        boolean canProgress=progressOpen || batchPending && progressUnlocked(jobId);
        flags.put("canProgress", canProgress && !finished);
        flags.put("canCompleteProgress",canProgress && !finished && !batchPending);
        boolean supplementalInspection = inspectionPending != null && inspectionPending > 0 && status.equals("WAIT_REPORT");
        flags.put("canInspect", inspectionHold == null && (status.equals("WAIT_INSPECT") || rework || supplementalInspection));
        flags.put("canReport", reportHold == null && status.equals("WAIT_REPORT") && !supplementalInspection);
        flags.put("locked", finished);
        return flags;
    }

    private List<Map<String,Object>> assignments(long jobId) {
        return jdbc.queryForList("SELECT assignment_id AS id,worker_name,quantity,actor_name,created_at,"
            + "voided,voided_at,updated_at FROM mes_coloring_assignment WHERE job_id=? ORDER BY assignment_id", jobId);
    }

    private void decorate(Map<String,Object> job) {
        long id = ((Number) job.get("job_id")).longValue();
        job.put("id", id);
        putOrderSummary(job);
        job.put("batchNo", val(job, "batch_no"));
        job.put("workOrderNo", val(job, "order_no"));
        job.put("designNo", val(job, "design_no"));
        job.put("model", val(job, "model"));
        job.put("status", val(job, "status"));
        Map<String,Object> sum = assignmentSummary(id);
        job.put("assignedQty", sum.get("assigned")); job.put("assignmentPhase", sum.get("phase"));
        job.put("remainingQty", job.get("received_qty") == null ? null : sum.get("remain"));
        job.put("platingPending",sum.get("platingPending"));
        job.put("platingOrderQuantity",sum.get("platingOrderQuantity"));
        // The list shows the step the operator is on, so a fully split batch reads
        // as 待进度 instead of 待分工.
        String step = currentStep(job, sum);
        job.put("currentStep", step);
        job.put("todo", "REWORK".equals(val(job, "status")) ? "待返工" : stepLabel(step));
        job.put("rework",job.get("stage_id")==null?null:ColoringReturn.job(jdbc,stageIdOf(job),id,false));
    }

    /** The label of a flow step, used by the list and the detail header. */
    private String stepLabel(String step) {
        switch (step) {
            case STEP_RECEIVE: return "待收料";
            case STEP_ASSIGN: return "待分工";
            case STEP_PROGRESS: return "待进度";
            case STEP_INSPECT: return "待质检";
            case STEP_REPORT: return "待报工";
            case STEP_DONE: return "已完工";
            default: return step;
        }
    }

    /**
     * Translate a progress filter into the stored status code. The page sends the
     * Chinese label shown on the filter buttons, the raw code is accepted as well.
     * The "all" label means no filter at all.
     */
    private String statusCode(String filter) {
        String value = c(filter);
        if (value.isEmpty() || "全部".equals(value)) return "";
        switch (value) {
            // Process-review workbench filters: completion state + feedback.
            case "未完成": return "UNFINISHED";
            case "反馈": return "FEEDBACK";
            case "待收料": return "WAIT_RECEIVE";
            // 未分工 and 待进度 split the WAIT_ASSIGN rows by the assigned total.
            case "未分工": case "待分工": return "WAIT_ASSIGN_UNSPLIT";
            case "待质检": return "WAIT_INSPECT";
            case "待报工": return "WAIT_REPORT";
            case "待返工": return "REWORK";
            case "整单返工": case "返工任务": case "WHOLE_REWORK": return "ROUTE_REWORK";
            case "已完工": case "已完成": return "DONE";
            // 待进度 is the subset of WAIT_ASSIGN whose split already covers the
            // received batch; it is filtered by the assigned total, not by status.
            case "待进度": return "WAIT_ASSIGN_PROGRESS";
            default: return value;
        }
    }

    @Transactional(readOnly = true)
    public List<Map<String, Object>> artworks(long jobId) {
        access();
        return artworks.coloringList(workorderOf(jobId));
    }

    @Transactional(readOnly = true)
    public OrderArtworkService.Content artworkContent(long jobId, long artworkId, boolean thumbnail) {
        access();
        return artworks.coloringContent(workorderOf(jobId), artworkId, thumbnail);
    }

    // ---------- scan intake ----------

    /** Parse a QR payload and create a WAIT_RECEIVE job. Idempotent by source_record_id. */
    @Transactional
    public Map<String,Object> scan(String rawPayload, String sourceType) {
        requireOperator();
        if (c(rawPayload).isEmpty()) throw bad("二维码内容为空", 400);
        QrPayloadParser.Parsed parsed = null;
        for (QrPayloadParser parser : parsers) {
            parsed = parser.parse(rawPayload);
            if (parsed != null && parsed.orderNo != null && !parsed.orderNo.trim().isEmpty()) break;
            parsed = null;
        }
        if (parsed == null || parsed.orderNo == null) throw bad("二维码中未识别到工单号", 400);

        List<Map<String,Object>> workorders = jdbc.queryForList(
            "SELECT workorder_id,workorder_code,workorder_name,product_name,product_spc,quantity "
            + "FROM pro_workorder WHERE workorder_code=?", parsed.orderNo.trim());
        if (workorders.isEmpty()) throw bad("工单不存在：" + parsed.orderNo, 404);
        Map<String,Object> order = workorders.get(0);
        long workorderId = ((Number) order.get("workorder_id")).longValue();
        QrPayloadParser.Parsed scan = parsed;
        return flows.batchTransaction(workorderId, ctx -> registerScan(rawPayload, sourceType, scan, order,
            ctx.order().getCurrentStageId(), ctx.order().getFlowStatus()));
    }

    private Map<String,Object> registerScan(String rawPayload, String sourceType, QrPayloadParser.Parsed parsed,
                                           Map<String,Object> order, Long currentStageId, String flowStatus) {
        long workorderId = ((Number)order.get("workorder_id")).longValue();
        com.forgeflow.mes.order.ExecutionGuard.requireLegacy(jdbc,workorderId);

        String type = c(sourceType).isEmpty() ? "SCAN" : c(sourceType);
        if ("STAGE_HANDOFF".equalsIgnoreCase(type)) throw bad("自动交接批次由前序工序生成", 400);
        Map<String,Object> stage = currentStageId != null && "ACTIVE".equals(flowStatus)
            ? stage(currentStageId) : Collections.emptyMap();
        String status = val(stage, "stage_status");
        boolean coloring = NODE_COLORING_PROCESS.equals(val(stage, "workshop_code_snapshot"));
        boolean multi = coloring && "multi-v1".equals(flow(workorderId).get("template_version"));
        if(multi && "WAIT_RECEIVE".equals(status)) ColoringReturn.requireReceiver(jdbc,currentStageId,n(stage.get("attempt_no")));
        String sourceId = multi
            ? OrderFields.hash(Arrays.asList(type, rawPayload.trim(), currentStageId, stage.get("attempt_no")))
            : OrderFields.hash(Arrays.asList(type, rawPayload.trim()));
        List<Map<String,Object>> exists = jdbc.queryForList(
            "SELECT job_id FROM mes_coloring_job WHERE source_type=? AND source_record_id=?", type, sourceId);
        Integer exceptionQuantity = !coloring || !"IN_PROGRESS".equals(status) ? null
            : exceptionalIntakeQuantity(workorderId, currentStageId, n(stage.get("attempt_no")));
        if (exceptionQuantity != null) requireExceptionIntake(workorderId, stage, exceptionQuantity);
        if (!exists.isEmpty()) {
            long id = ((Number) exists.get(0).get("job_id")).longValue();
            if (exceptionQuantity != null) synchronizeUnstartedJob(id, currentStageId, exceptionQuantity);
            return scannedJob(id, true);
        }

        int quantity = parsed.quantity != null && parsed.quantity > 0
            ? parsed.quantity : (int)Math.round(((Number)order.get("quantity")).doubleValue());
        if(multi && "WAIT_RECEIVE".equals(status) && ColoringReturn.directReturn(ColoringReturn.current(jdbc,currentStageId,n(stage.get("attempt_no")))))
            quantity=n(order.get("quantity"));
        if (quantity < 1 || (multi && quantity > n(order.get("quantity")))) throw bad("请核对工单数量，扫码件数不得超过开单数量", 400);

        if (!coloring || !("WAIT_RECEIVE".equals(status) || "IN_PROGRESS".equals(status))) {
            throw bad("工单尚未到达上色工序，无法扫码录入", 409);
        }
        long stageId = currentStageId;
        if (stageOf(workorderId, NODE_COLORING_SAMPLE_PROCESS) == null || stageOf(workorderId, NODE_COLORING_SAMPLE) == null)
            throw bad("工单缺少上色打样工序，无法进入上色作业", 409);
        List<Long> activeJobs = jdbc.queryForList("SELECT job_id FROM mes_coloring_job WHERE stage_id=? AND status<>'DONE'",
            Long.class, stageId);
        if (activeJobs.size() > 1) throw bad("该工单已有多个待核对的上色作业", 409);
        if (activeJobs.size() == 1) {
            long id = activeJobs.get(0);
            if (exceptionQuantity != null) synchronizeUnstartedJob(id, stageId, exceptionQuantity);
            return scannedJob(id, true);
        }
        // 上游工序交接后会把本工序置为 IN_PROGRESS，此时实物已在电镀交接环节核实过实收，
        // 因此直接建待分工作业并预填实收数量，不再要求上色重新确认收料。
        boolean handedOver = "IN_PROGRESS".equals(status);
        if (exceptionQuantity != null) {
            quantity = exceptionQuantity;
        } else if (handedOver) {
            // 上游交接时实物已经点过数量，以交接单的实际交接数为准，避免与工单数量对不上。
            int handed = handedOverQuantity(stageId, false);
            if (handed > 0) quantity = handed;
        }

        String batchNo = "CV2-" + UUID.randomUUID().toString().substring(0, 8).toUpperCase(Locale.ROOT);
        String designNo = val(order, "product_name");
        String model = first(parsed.model, val(order, "product_spc"));
        String color = first(parsed.colorName, "");
        String colorCode = first(parsed.colorCode, "");
        String orderNo = val(order, "workorder_code");
        // 未收料时实收数量留空（不是 0）：数据库约束要求实收数量要么为空要么大于 0，
        // 收料动作落地后由 receive() 写入真实数字。
        Integer receivedQty = handedOver ? Integer.valueOf(quantity) : null;
        String status0 = handedOver ? "WAIT_ASSIGN" : "WAIT_RECEIVE";

        jdbc.update("INSERT INTO mes_coloring_job(workorder_id,stage_id,order_no,design_no,style_name,model,batch_no,"
            + "source_type,source_record_id,qr_payload,quantity,received_qty,color_name,color_code,remark,status,created_by) "
            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            workorderId, stageId, orderNo, designNo, val(order, "workorder_name"), model, batchNo,
            type, sourceId, truncate(rawPayload.trim(), 2000), quantity, receivedQty, color, colorCode,
            truncate(first(parsed.remark, ""), 1000), status0, SecurityUtils.getUserId());
        long id = jdbc.queryForObject("SELECT job_id FROM mes_coloring_job WHERE source_type=? AND source_record_id=?",
            Long.class, type, sourceId);
        if(multi) ColoringReturn.bindJob(jdbc,stageId,n(stage.get("attempt_no")),id);
        return scannedJob(id, false);
    }

    private Map<String,Object> scannedJob(long id, boolean duplicate) {
        Map<String,Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("duplicate", duplicate);
        out.put("job", detail(id));
        return out;
    }

    /** Existing unstarted jobs can use the receipt without adding a second receipt or changing the flow again. */
    private void synchronizeUnstartedJob(long jobId, long stageId, int quantity) {
        lock(jobId);
        Map<String,Object> job = job(jobId);
        if (!Objects.equals(job.get("stage_id"), stageId)) return;
        String status = val(job, "status");
        if ("WAIT_RECEIVE".equals(status) || ("WAIT_ASSIGN".equals(status)
            && scalar("SELECT COUNT(*) FROM mes_coloring_assignment WHERE job_id=? AND voided=0", jobId)==0)) {
            applyExceptionIntake(jobId, quantity);
        }
    }

    private void applyExceptionIntake(long jobId, int quantity) {
        jdbc.update("UPDATE mes_coloring_job SET quantity=?,received_qty=?,status='WAIT_ASSIGN' WHERE job_id=?",
            quantity, quantity, jobId);
    }

    private Integer exceptionalIntakeQuantity(long workorderId, long stageId, int attempt) {
        if (stageExceptions == null) return null;
        Long receipts = stageExceptions.exceptionReceiptQuantity(workorderId, stageId, attempt);
        if (receipts == null) return null;
        // The central total already includes linked native receipts. Some older plating handoffs have no central record.
        long actual = receipts + handedOverQuantity(stageId, true);
        if (actual < 0 || actual > Integer.MAX_VALUE) throw bad("上色异常实收数量超出可登记范围", 409);
        return (int) actual;
    }

    private Integer substageReceiptQuantity(Map<String,Object> job, String code) {
        if (stageExceptions == null || job.get("stage_id") == null) return null;
        long workorderId = workorderOfRow(job);
        Long stageId = stageOf(workorderId, code);
        if (stageId == null) return null;
        Long actual = stageExceptions.exceptionReceiptQuantity(workorderId, stageId, n(stage(stageId).get("attempt_no")));
        if (actual == null) return null;
        if (actual < 0 || actual > Integer.MAX_VALUE) throw bad("上色子工序实收件数超出可登记范围",409);
        return actual.intValue();
    }

    private void assertSubstageRelease(long workorderId, String code) {
        Long stageId = stageOf(workorderId, code);
        if (stageId != null) {
            stageExceptions.assertSpecializedReleaseAllowed(workorderId, stageId, n(stage(stageId).get("attempt_no")));
        }
    }

    private String coloringReleaseHold(Map<String,Object> job, boolean includeSample) {
        if (stageExceptions == null || job.get("stage_id") == null) return null;
        try {
            assertColoringRelease(workorderOfRow(job), stageIdOf(job), includeSample);
            return null;
        } catch (ServiceException blocked) {
            return blocked.getMessage();
        }
    }

    private void assertColoringRelease(long workorderId, long stageId, boolean includeSample) {
        stageExceptions.assertSpecializedReleaseAllowed(workorderId, stageId, n(stage(stageId).get("attempt_no")));
        assertSubstageRelease(workorderId, NODE_COLORING_SAMPLE_PROCESS);
        if (includeSample) assertSubstageRelease(workorderId, NODE_COLORING_SAMPLE);
    }

    private void requireExceptionIntake(long workorderId, Map<String,Object> stage, int quantity) {
        Long actorId = SecurityUtils.getUserId();
        if (!SecurityUtils.isAdmin(actorId)
            && scalar("SELECT COUNT(*) FROM badge_user_department WHERE user_id=? AND workshop_id=?",
                actorId, stage.get("workshop_id")) == 0)
            throw bad("仅本工序的上色人员可确认异常实收", 403);
        if (quantity <= 0 || scalar("SELECT COUNT(*) FROM pro_workorder WHERE workorder_id=? AND quantity>=?",
                workorderId, quantity) == 0)
            throw bad("上色异常实收件数无效，请先核对签收记录", 409);
    }

    /**
     * The pieces the upstream stage actually handed over to this coloring stage.
     * Returns 0 when no handoff record exists, so the caller can keep its own
     * quantity instead of guessing.
     */
    private int handedOverQuantity(long stageId, boolean onlyUnlinked) {
        Integer sum = jdbc.queryForObject(
            "SELECT COALESCE(SUM(hl.received_quantity),0) FROM mes_plating_handoff_line hl"
                + " JOIN mes_plating_handoff h ON h.handoff_id=hl.handoff_id"
                + " LEFT JOIN mes_plating_inspection i ON i.inspection_id=hl.inspection_id"
                + " JOIN mes_plating_return_line r ON r.return_line_id=COALESCE(hl.coat_return_line_id,i.return_line_id)"
                + " JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id"
                + " JOIN badge_order_stage source_stage ON source_stage.stage_id=l.stage_id AND source_stage.attempt_no=l.stage_attempt_no"
                + " JOIN badge_order_stage target_stage ON target_stage.stage_id=h.next_stage_id AND target_stage.workorder_id=l.workorder_id"
                + " LEFT JOIN mes_stage_exception_native_receipt native_receipt ON native_receipt.native_type='PLATING_HANDOFF_LINE'"
                + " AND native_receipt.native_id=hl.handoff_line_id"
                + " LEFT JOIN mes_stage_exception_case signed_case ON signed_case.case_id=native_receipt.case_id"
                + " WHERE h.next_stage_id=? AND hl.received_quantity>0 AND hl.received_at IS NOT NULL"
                + " AND (?=0 OR native_receipt.native_id IS NULL)"
                + " AND (native_receipt.native_id IS NULL OR (signed_case.target_stage_id=target_stage.stage_id"
                + " AND signed_case.target_attempt_no=target_stage.attempt_no))",
            Integer.class, stageId, onlyUnlinked);
        return sum == null ? 0 : sum;
    }

    // ---------- receive ----------

    @Transactional
    public Map<String,Object> receive(long id, Map<String,Object> body) {
        requireOperator();
        String operation = norm(String.valueOf(body.get("operationId")));
        int received = positive(body.get("receivedQty"), "实收数量");
        return flows.batchTransaction(workorderOf(id), ctx -> {
            lock(id);
            Map<String,Object> replay = prior(operation, id, "RECEIVE");
            if (replay != null) return replay;
            Map<String,Object> job = job(id);
            if (!"WAIT_RECEIVE".equals(val(job,"status"))) throw bad("该批次已收料", 409);
            long stageId = stageIdOf(job);
            requireCurrentStage(ctx.order().getCurrentStageId(), ctx.order().getFlowStatus(), stageId);
            long workorderId = workorderOfRow(job);
            Map<String,Object> stage = stage(stageId);
            ColoringReturn.requireReceiver(jdbc,stageId,n(stage.get("attempt_no")));
            Map<String,Object> returned=ColoringReturn.current(jdbc,stageId,n(stage.get("attempt_no")));
            if(ColoringReturn.directReturn(returned) && received!=n(job.get("quantity"))) throw bad("本次为整单返工，请按整单数量核对实收",409);
            if ("multi-v1".equals(flow(workorderId).get("template_version")) && received > n(job.get("quantity")))
                throw bad("上色实收件数超过本批计划，请先核对交接", 409);
            Integer exceptional = exceptionalIntakeQuantity(workorderId, stageId, n(stage.get("attempt_no")));
            if (exceptional != null && "IN_PROGRESS".equals(val(stage,"stage_status"))) {
                requireExceptionIntake(workorderId, stage, exceptional);
                if (received != exceptional) throw bad("请按本轮异常签收实收 " + exceptional + " 件确认收料", 409);
                applyExceptionIntake(id, exceptional);
                int version = n(flow(workorderId).get("version"));
                recordReceiveOperation(workorderId, stageId, operation, ctx.actorId(), version, version);
            } else {
                if (stageExceptions != null) stageExceptions.assertFirstReceiptAllowed(workorderId, stageId);
                jdbc.update("UPDATE mes_coloring_job SET received_qty=?,status='WAIT_ASSIGN' WHERE job_id=?", received, id);
                advanceReceive(job, operation, ctx.actorId());
            }
            return receipt(operation, id);
        });
    }

    // ---------- assignment (append-only history) ----------

    @Transactional
    public Map<String,Object> assignmentReceipt(long id, String operationId) {
        requireOperator();
        String operation = norm(operationId);
        // Serialize with an assignment still committing after a lost HTTP response.
        lock(id);
        return assignmentReceiptLocked(id, operation);
    }

    private Map<String,Object> assignmentReceiptLocked(long id, String operation) {
        List<Map<String,Object>> saved = jdbc.queryForList("SELECT job_id,assignment_id,actor_user_id,worker_name,quantity,voided"
            + " FROM mes_coloring_assignment WHERE operation_id=?", operation);
        Map<String,Object> result = receipt(operation, id);
        result.put("found", !saved.isEmpty());
        if (saved.isEmpty()) return result;
        Map<String,Object> row = saved.get(0);
        if (((Number) row.get("job_id")).longValue() != id
                || ((Number) row.get("actor_user_id")).longValue() != SecurityUtils.getUserId())
            throw bad("未查到本次分工回执", 404);
        result.put("id", row.get("assignment_id"));
        result.put("quantity", n(row.get("quantity")));
        result.put("workerName", row.get("worker_name"));
        result.put("voided", Boolean.TRUE.equals(row.get("voided")) || "1".equals(val(row, "voided")));
        return result;
    }

    @Transactional
    public Map<String,Object> assign(long id, Map<String,Object> body) {
        requireOperator();
        String operation = norm(String.valueOf(body.get("operationId")));
        String worker = c(Objects.toString(body.get("workerName"), ""));
        if (worker.isEmpty() || worker.length() > 128) throw bad("分工人员姓名须为 1-128 字", 400);
        int quantity = positive(body.get("quantity"), "分配数量");
        lock(id);
        Map<String,Object> saved = assignmentReceiptLocked(id, operation);
        if (Boolean.TRUE.equals(saved.get("found"))) {
            if (!worker.equals(saved.get("workerName")) || quantity != n(saved.get("quantity"))
                    || Boolean.TRUE.equals(saved.get("voided")))
                throw bad("原分工已变更或与本次提交不一致，请核对分工记录，勿重复派工", 409);
            saved.put("summary", assignmentSummary(id));
            return saved;
        }
        Map<String,Object> job = job(id);
        requireAssignable(job);
        Map<String,Object> sum = assignmentSummary(id);
        if ((body.containsKey("expectedAssigned") && nonnegative(body.get("expectedAssigned"), "原已分配数") != n(sum.get("assigned")))
                || (body.containsKey("expectedReceived") && nonnegative(body.get("expectedReceived"), "原实收数") != n(sum.get("total"))))
            throw bad("实收或已分配数量发生变化，请刷新后核对剩余数量再分工", 409);
        int remain = ((Number)sum.get("remain")).intValue();
        // The split is planned against the received quantity; once everything is
        // distributed no further row may be appended.
        if (remain <= 0) throw bad("分工已分配完毕（实收 " + sum.get("total") + " 件），如需调整请修改或作废已有记录", 409);
        if(mobileEnabled && "STAGE_HANDOFF".equals(job.get("source_type")) && quantity>remain)
            throw bad("分工不能超过电镀累计实收，当前可分配 " + remain + " 件",409);
        Map<String,Object> out = receipt(operation, id);
        out.put("quantity", quantity);
        out.put("workerName", worker);
        jdbc.update("INSERT INTO mes_coloring_assignment(job_id,operation_id,worker_name,quantity,actor_user_id,actor_name) "
            + "VALUES (?,?,?,?,?,?)", id, operation, worker, quantity, SecurityUtils.getUserId(), SecurityUtils.getUsername());
        long assignId = jdbc.queryForObject("SELECT assignment_id FROM mes_coloring_assignment WHERE operation_id=?", Long.class, operation);
        out.put("id", assignId);
        out.put("overAllocated", quantity > remain);
        out.put("remain", remain - quantity);
        out.put("summary", assignmentSummary(id));
        return out;
    }

    // ---------- assignment edit / void ----------

    /**
     * Edit an existing split row. The ledger row is updated in place and the
     * before/after values are written to the log table, so the change stays
     * traceable. Voided rows cannot be edited.
     */
    @Transactional
    public Map<String,Object> updateAssignment(long id, long assignmentId, Map<String,Object> body) {
        requireOperator();
        String operation = norm(String.valueOf(body.get("operationId")));
        String worker = c(Objects.toString(body.get("workerName"), ""));
        if (worker.isEmpty() || worker.length() > 128) throw bad("分工人员姓名须为 1-128 字", 400);
        int quantity = positive(body.get("quantity"), "分配数量");
        lock(id);
        if (assignmentLog(operation, id) != null) return receipt(operation, id);
        Map<String,Object> row = assignment(id, assignmentId);
        if (n(row.get("voided")) > 0) throw bad("该分工已作废，请重新追加分工", 409);
        Map<String,Object> job = job(id);
        requireAssignable(job);
        String beforeWorker = val(row, "worker_name");
        int beforeQty = n(row.get("quantity"));
        if(mobileEnabled && "STAGE_HANDOFF".equals(job.get("source_type"))
                && quantity-beforeQty>n(assignmentSummary(id).get("remain")))
            throw bad("修改后的分工总数不能超过电镀累计实收",409);
        jdbc.update("UPDATE mes_coloring_assignment SET worker_name=?,quantity=?,updated_at=NOW(),updated_by=? "
            + "WHERE assignment_id=? AND job_id=?", worker, quantity, SecurityUtils.getUserId(), assignmentId, id);
        writeAssignmentLog(operation, id, assignmentId, "EDIT", beforeWorker, beforeQty, worker, quantity);
        Map<String,Object> out = new LinkedHashMap<>(receipt(operation, id));
        out.put("summary", assignmentSummary(id));
        return out;
    }

    /**
     * Void a split row. The row is kept for traceability but no longer counts
     * towards the assigned total.
     */
    @Transactional
    public Map<String,Object> voidAssignment(long id, long assignmentId, Map<String,Object> body) {
        requireOperator();
        String operation = norm(String.valueOf(body.get("operationId")));
        lock(id);
        if (assignmentLog(operation, id) != null) return receipt(operation, id);
        Map<String,Object> row = assignment(id, assignmentId);
        if (n(row.get("voided")) > 0) throw bad("该分工已作废", 409);
        Map<String,Object> job = job(id);
        requireAssignable(job);
        String worker = val(row, "worker_name");
        int quantity = n(row.get("quantity"));
        jdbc.update("UPDATE mes_coloring_assignment SET voided=1,voided_at=NOW(),voided_by=? "
            + "WHERE assignment_id=? AND job_id=?", SecurityUtils.getUserId(), assignmentId, id);
        writeAssignmentLog(operation, id, assignmentId, "VOID", worker, quantity, null, null);
        Map<String,Object> out = new LinkedHashMap<>(receipt(operation, id));
        out.put("summary", assignmentSummary(id));
        return out;
    }

    private Map<String,Object> assignment(long jobId, long assignmentId) {
        List<Map<String,Object>> rows = jdbc.queryForList(
            "SELECT * FROM mes_coloring_assignment WHERE assignment_id=? AND job_id=?", assignmentId, jobId);
        if (rows.isEmpty()) throw bad("分工记录不存在", 404);
        return rows.get(0);
    }

    /** The replay row of an assignment action, or null when the request is new. */
    private Map<String,Object> assignmentLog(String operation, long jobId) {
        List<Map<String,Object>> rows = jdbc.queryForList(
            "SELECT * FROM mes_coloring_assignment_log WHERE operation_id=?", operation);
        if (rows.isEmpty()) return null;
        Map<String,Object> row = rows.get(0);
        if (n(row.get("job_id")) != jobId) throw bad("操作编号已用于其他任务", 409);
        return row;
    }

    private void writeAssignmentLog(String operation, long jobId, long assignmentId, String action,
                                    String beforeWorker, Integer beforeQty, String afterWorker, Integer afterQty) {
        jdbc.update("INSERT INTO mes_coloring_assignment_log(job_id,assignment_id,operation_id,action,"
            + "before_worker_name,before_quantity,after_worker_name,after_quantity,actor_user_id,actor_name) "
            + "VALUES (?,?,?,?,?,?,?,?,?,?)",
            jobId, assignmentId, operation, action, beforeWorker, beforeQty, afterWorker, afterQty,
            SecurityUtils.getUserId(), SecurityUtils.getUsername());
    }

    // ---------- production progress ----------

    /**
     * The progress nodes of a job, in production order. Each node carries its own
     * photos and reports whether it is completed. The nodes are resolved by
     * workshop code, so the same job works with any production node catalogue.
     *
     * Only the two nodes that the progress step fills are listed here. The sample
     * node (上色打样样品) is fed by the quality inspection, so its photos live with
     * the inspection record and are shown in the inspection and report steps.
     */
    @Transactional(readOnly = true)
    public List<Map<String,Object>> progress(long id) {
        access();
        Map<String,Object> job = job(id);
        long workorder = n(job.get("workorder_id"));
        List<Map<String,Object>> nodes = new ArrayList<>();
        for (String code : PROGRESS_NODES) {
            Map<String,Object> node = new LinkedHashMap<>();
            node.put("workshopCode", code);
            node.put("workshopName", workshopName(code));
            Long stageId = stageOf(workorder, code);
            node.put("stageId", stageId);
            node.put("available", stageId != null);
            Integer done = jdbc.queryForObject(
                "SELECT COUNT(*) FROM mes_coloring_progress WHERE job_id=? AND workshop_code=? AND completed=1",
                Integer.class, id, code);
            node.put("completed", done != null && done > 0);
            // Both listed nodes are filled inside the progress step itself.
            node.put("uploadable", true);
            node.put("photos", photos(id, code));
            nodes.add(node);
        }
        return nodes;
    }

    /**
     * Upload a progress photo for one production node and publish it to the progress
     * board gallery of the matching stage.
     */
    @Transactional
    public Map<String,Object> uploadProgressPhoto(long id, String workshopCode, String operationId,
                                                   MultipartFile upload) {
        requireOperator();
        String code = c(workshopCode).toUpperCase(Locale.ROOT);
        if (!PROGRESS_NODES.contains(code)) throw bad("不支持的上色进度节点", 400);
        if (upload == null || upload.isEmpty()) throw bad("请选择图片", 400);
        String operation = norm(operationId);
        lock(id);
        StagePhotoService.PreparedPhoto photo = StagePhotoService.prepare(upload);
        Map<String,Object> replay = priorPhoto(id, operation, code, null, photo.sha);
        if (replay != null) return replay;
        Map<String,Object> job = job(id);
        if ("WAIT_RECEIVE".equals(val(job, "status"))) throw bad("请先确认收料", 409);
        // The progress photos only start once the whole received batch is split.
        requireSplitComplete(id, job);
        long workorder = n(job.get("workorder_id"));
        Long stageId = stageOf(workorder, code);
        if (stageId == null) throw bad("该工单没有" + workshopName(code) + "工序，无法上传进度照片", 409);
        long photoId = storePhoto(id, code, operation, photo, null, null);
        publishToStage(workorder, stageId, code, operation, photo);
        Map<String,Object> out = new LinkedHashMap<>(receipt(operation, id));
        out.put("photoId", photoId);
        out.put("photos", photos(id, code));
        return out;
    }

    /**
     * Replace one uploaded progress photo with a new image. The old photo is soft
     * deleted so it also disappears from the administrator progress board, and the
     * new image takes its place.
     */
    @Transactional
    public Map<String,Object> replaceProgressPhoto(long id, long photoId, String operationId, MultipartFile upload) {
        requireOperator();
        if (upload == null || upload.isEmpty()) throw bad("请选择图片", 400);
        String operation = norm(operationId);
        lock(id);
        Map<String,Object> existing = progressPhoto(id, photoId);
        String code = val(existing, "workshop_code");
        StagePhotoService.PreparedPhoto photo = StagePhotoService.prepare(upload);
        Map<String,Object> replay = priorPhoto(id, operation, code, photoId, photo.sha);
        if (replay != null) return replay;
        if (existing.get("removed_at") != null) throw bad("该照片已移除或已被替换，请刷新后核对", 409);
        Map<String,Object> job = job(id);
        if ("WAIT_RECEIVE".equals(val(job, "status"))) throw bad("请先确认收料", 409);
        // A reported batch is final: its photos are no longer edited.
        if ("DONE".equals(val(job, "status"))) throw bad("已报工的批次不可再修改照片", 409);
        long workorder = n(job.get("workorder_id"));
        Long stageId = stageOf(workorder, code);
        if (stageId == null) throw bad("该工单没有" + workshopName(code) + "工序", 409);

        Long inspectionId = null;
        Long assignmentId = null;
        if (existing.get("inspection_id") != null) {
            long bound = n(existing.get("inspection_id"));
            if (bound > 0) inspectionId = bound;
        }
        // 质检照片带着分工走：替换后仍属于原来那个人，不能变成任务级照片。
        if (existing.get("assignment_id") != null) {
            long owner = n(existing.get("assignment_id"));
            if (owner > 0) assignmentId = owner;
        }
        long newId = storePhoto(id, code, operation, photo, inspectionId, assignmentId);
        // The old photo is retired: it stays in the ledger but no longer shows.
        jdbc.update("UPDATE mes_coloring_progress_photo SET removed_at=NOW(),removed_by=?,replaced_by=? "
            + "WHERE photo_id=? AND job_id=?", SecurityUtils.getUserId(), newId, photoId, id);
        publishToStage(workorder, stageId, code, operation, photo);
        // The new photo takes the place of the old one on the board.
        hideFromStageBoard(existing, operation);
        Map<String,Object> out = new LinkedHashMap<>(receipt(operation, id));
        out.put("photoId", newId);
        out.put("photos", photos(id, code));
        return out;
    }

    /**
     * Soft delete one uploaded progress photo. The row stays for traceability and
     * the administrator progress board hides it as well.
     */
    @Transactional
    public Map<String,Object> deleteProgressPhoto(long id, long photoId, String operationId) {
        requireOperator();
        String operation = norm(operationId);
        lock(id);
        Map<String,Object> existing = progressPhoto(id, photoId);
        if (existing.get("removed_at") != null) throw bad("该照片已删除", 409);
        // A reported batch is final: its photos are no longer edited.
        if ("DONE".equals(val(job(id), "status"))) throw bad("已报工的批次不可再修改照片", 409);
        jdbc.update("UPDATE mes_coloring_progress_photo SET removed_at=NOW(),removed_by=? WHERE photo_id=? AND job_id=?",
            SecurityUtils.getUserId(), photoId, id);
        hideFromStageBoard(existing, operation);
        Map<String,Object> out = new LinkedHashMap<>(receipt(operation, id));
        out.put("photos", photos(id, val(existing, "workshop_code")));
        return out;
    }

    /**
     * Hide a deleted coloring photo from the administrator progress board. The
     * board only shows the photos of the current stage round, so the published
     * photo is retired with the shared removal ledger.
     */
    private void hideFromStageBoard(Map<String,Object> coloringPhoto, String operation) {
        if (coloringPhoto.get("stage_photo_id") == null) return;
        long stagePhotoId = n(coloringPhoto.get("stage_photo_id"));
        if (stagePhotoId <= 0) return;
        Integer published = jdbc.queryForObject(
            "SELECT COUNT(*) FROM badge_order_stage_photo WHERE photo_id=?", Integer.class, stagePhotoId);
        if (published == null || published == 0) return;
        Integer removed = jdbc.queryForObject(
            "SELECT COUNT(*) FROM badge_order_stage_photo_removal WHERE photo_id=?", Integer.class, stagePhotoId);
        if (removed != null && removed > 0) return;
        // The removal carries its own request id so it never collides with the
        // operation id that published the photo.
        String removalOperation = norm(UUID.randomUUID().toString());
        String hash = OrderFields.hash(Arrays.asList("COLORING_PHOTO_REMOVAL", stagePhotoId, removalOperation));
        jdbc.update("INSERT INTO badge_order_stage_photo_removal(photo_id,operation_id,request_hash,removed_by) "
            + "VALUES (?,?,?,?)", stagePhotoId, removalOperation, hash, SecurityUtils.getUserId());
    }

    @Transactional
    public Map<String,Object> progressPhotoReceipt(long jobId, String operationId) {
        requireOperator();
        String operation = norm(operationId);
        lock(jobId);
        Map<String,Object> result = priorPhoto(jobId, operation, null, null, null);
        if (result == null) throw bad("未查到本次照片回执", 404);
        return result;
    }

    private Map<String,Object> priorPhoto(long jobId, String operation, String code, Long replacedPhotoId, String sha) {
        List<Map<String,Object>> rows = jdbc.queryForList(
            "SELECT p.photo_id,p.job_id,p.workshop_code,p.created_by,p.sha256,p.removed_at,old.photo_id AS original_id"
            + " FROM mes_coloring_progress_photo p LEFT JOIN mes_coloring_progress_photo old"
            + " ON old.job_id=p.job_id AND old.replaced_by=p.photo_id WHERE p.operation_id=?", operation);
        if (rows.isEmpty()) return null;
        Map<String,Object> row = rows.get(0);
        if (((Number) row.get("job_id")).longValue() != jobId
                || ((Number) row.get("created_by")).longValue() != SecurityUtils.getUserId()) {
            if (sha == null) return null;
            throw bad("照片操作编号与本次任务不一致，请核对原记录", 409);
        }
        Long original = ownerOf(row.get("original_id"));
        boolean removed = row.get("removed_at") != null;
        if (sha != null && (removed || !sha.equals(row.get("sha256")) || !code.equals(row.get("workshop_code"))
                || !Objects.equals(replacedPhotoId, original)))
            throw bad("原照片已变更或与本次提交不一致，请核对原回执", 409);
        Map<String,Object> result = receipt(operation, jobId);
        result.put("photoId", row.get("photo_id"));
        result.put("workshopCode", row.get("workshop_code"));
        result.put("replacedPhotoId", original);
        result.put("removed", removed);
        if (sha != null) result.put("photos", photos(jobId, code));
        return result;
    }

    /** The stored photo row of a job. */
    private Map<String,Object> progressPhoto(long jobId, long photoId) {
        List<Map<String,Object>> rows = jdbc.queryForList(
            "SELECT * FROM mes_coloring_progress_photo WHERE photo_id=? AND job_id=?", photoId, jobId);
        if (rows.isEmpty()) throw bad("照片不存在", 404);
        return rows.get(0);
    }

    /**
     * Store one photo of a progress node and return its identifier. Inspection
     * photos also carry the split row they belong to, so each person's evidence
     * stays attached to that person instead of the whole batch.
     */
    private long storePhoto(long jobId, String code, String operation, StagePhotoService.PreparedPhoto photo,
                            Long inspectionId, Long assignmentId) {
        String key = files.save(UUID.randomUUID().toString(), photo.bytes, photo.mime);
        jdbc.update("INSERT INTO mes_coloring_progress_photo(job_id,progress_id,workshop_code,inspection_id,assignment_id,original_name,storage_key,"
            + "mime_type,sha256,size_bytes,width_px,height_px,operation_id,created_by) "
            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            jobId, progressRow(jobId, code), code, inspectionId, assignmentId, photo.name, key, photo.mime, photo.sha,
            photo.bytes.length, photo.image.width, photo.image.height, operation, SecurityUtils.getUserId());
        List<Long> created = jdbc.queryForList(
            "SELECT photo_id FROM mes_coloring_progress_photo WHERE operation_id=?", Long.class, operation);
        if (created.isEmpty()) throw bad("上色照片保存失败", 500);
        return created.get(0);
    }

    /** Mark one progress node as completed. All nodes must be completed before inspection. */
    public Map<String,Object> completeProgress(long id, String workshopCode) {
        requireOperator();
        String code = c(workshopCode).toUpperCase(Locale.ROOT);
        if (!PROGRESS_NODES.contains(code)) throw bad("不支持的上色进度节点", 400);
        return flows.batchTransaction(workorderOf(id), ctx -> completeProgress(id, code, ctx.order().getCurrentStageId(),
            ctx.order().getFlowStatus(), "multi-v1".equals(ctx.order().getTemplateVersion())));
    }

    private Map<String,Object> completeProgress(long id, String code, Long currentStageId, String flowStatus, boolean multi) {
        lock(id);
        Map<String,Object> job = job(id);
        if ("WAIT_RECEIVE".equals(val(job, "status"))) throw bad("请先确认收料", 409);
        requireSplitComplete(id, job);
        if(mobileEnabled && "STAGE_HANDOFF".equals(job.get("source_type"))) {
            requireCurrentStage(currentStageId,flowStatus,stageIdOf(job));
            if(!Boolean.TRUE.equals(assignmentSummary(id).get("assignedFull")))
                throw bad("请先分配新签收的电镀件，再完成整单进度",409);
        }
        long workorder = workorderOfRow(job);
        Long stageId = stageOf(workorder, code);
        if (stageId == null) throw bad("该工单没有" + workshopName(code) + "工序", 409);
        if (NODE_COLORING_SAMPLE_PROCESS.equals(code)) {
            Integer receipt = substageReceiptQuantity(job, code);
            if (receipt != null) {
                requireCurrentStage(currentStageId, flowStatus, stageIdOf(job));
                if (receipt <= 0) throw bad("打样过程本轮没有有效实收，请先核对签收记录", 409);
            }
        }
        if (multi) {
            requireCurrentStage(currentStageId, flowStatus, stageIdOf(job));
            if (scalar("SELECT COUNT(*) FROM mes_coloring_progress WHERE job_id=? AND workshop_code=? AND completed=1", id, code) == 0)
                QualityGate.check(jdbc, stageId);
        }
        progressRow(id, code);
        jdbc.update("UPDATE mes_coloring_progress SET completed=1, completed_at=NOW(), completed_by=?, "
            + "updated_at=NOW() WHERE job_id=? AND workshop_code=?", SecurityUtils.getUserId(), id, code);
        // The job may continue to inspection once every progress node is done.
        boolean allDone = true;
        for (String node : PROGRESS_NODES) {
            Integer done = jdbc.queryForObject(
                "SELECT COUNT(*) FROM mes_coloring_progress WHERE job_id=? AND workshop_code=? AND completed=1",
                Integer.class, id, node);
            if (done == null || done == 0) { allDone = false; break; }
        }
        if (allDone && "WAIT_ASSIGN".equals(val(job, "status"))) {
            jdbc.update("UPDATE mes_coloring_job SET status='WAIT_INSPECT' WHERE job_id=?", id);
        }
        Map<String,Object> out = new LinkedHashMap<>();
        out.put("progress", progress(id));
        out.put("status", val(job(id), "status"));
        return out;
    }

    // ---------- inspection ----------

    public Map<String,Object> inspect(long id, Map<String,Object> body) {
        return inspect(id, body, null);
    }

    /**
     * Record a quality inspection. Every person who received a share is inspected on
     * their own: the request carries one entry per split row and the entry accounts
     * for the pieces that person still owes. The optional photos are stored on the
     * job and published to the 上色打样样品 stage so the administrator sees them in
     * the progress board gallery.
     */
    public Map<String,Object> inspect(long id, Map<String,Object> body, List<MultipartFile> uploads) {
        requireOperator();
        String operation = norm(String.valueOf(body.get("operationId")));
        return flows.batchTransaction(workorderOf(id), ctx -> inspectLocked(id, body, uploads, operation,
            ctx.order().getCurrentStageId(), ctx.order().getFlowStatus(), "multi-v1".equals(ctx.order().getTemplateVersion())));
    }

    private Map<String,Object> inspectLocked(long id, Map<String,Object> body, List<MultipartFile> uploads, String operation,
                                              Long currentStageId, String flowStatus, boolean multi) {
        // 照片按人挂载：总数与归属一起先校验，免得写完质检行才发现照片对不上人。
        // 张数上限由 inspectionPhotoOwners 统一把关（单次 20 张、每人 6 张）。
        List<Long> photoOwners = inspectionPhotoOwners(body, uploads);
        lock(id);
        Map<Long,Map<String,Object>> entries = inspectionEntries(body);
        List<Map<String,Object>> saved = inspectionRows(operation);
        if (!saved.isEmpty()) {
            if (!sameInspection(id, entries, saved) || !sameInspectionPhotos(id, operation, photoOwners, uploads))
                throw bad("原质检已入账，本次明细或照片与原记录不一致。请核对原回执，勿重复提交", 409);
            return inspectionResult(id, operation, saved);
        }
        Map<String,Object> job = job(id);
        checkReview(id,body);
        if (body.containsKey("reviewVersion")) requireCurrentStage(currentStageId,flowStatus,stageIdOf(job));
        if ("WAIT_RECEIVE".equals(val(job,"status"))) throw bad("请先确认收料", 409);
        Integer sampleProcessQuantity = substageReceiptQuantity(job, NODE_COLORING_SAMPLE_PROCESS);
        Integer sampleQuantity = substageReceiptQuantity(job, NODE_COLORING_SAMPLE);
        Integer inspectionQuantity = sampleQuantity == null ? sampleProcessQuantity : sampleQuantity;
        Integer due = inspectionQuantity == null ? null : pendingExceptionalInspection(id, inspectionQuantity);
        // The inspection is only open once the progress step has been finished.
        String jobStatus = val(job, "status");
        if (!"WAIT_INSPECT".equals(jobStatus) && !"REWORK".equals(jobStatus)
            && !("WAIT_REPORT".equals(jobStatus) && due != null && due > 0))
            throw bad("请先完成上色进度后再质检", 409);
        requireProgressCompleted(id);
        if (inspectionQuantity != null) {
            long workorderId = workorderOfRow(job), stageId = stageIdOf(job);
            requireCurrentStage(currentStageId, flowStatus, stageId);
            assertColoringRelease(workorderId, stageId, false);
            if (due <= 0) throw bad("打样质检没有剩余的实收件数，请先核对签收和质检记录",409);
        }

        // 分人质检：每个分到活的人都要单独报质检数量。
        List<Map<String,Object>> shares = activeAssignments(id);
        if (shares.isEmpty()) throw bad("尚无有效分工，无法分人质检", 409);
        List<Map<String,Object>> plan = new ArrayList<>();
        int reworkTotal = 0;
        long countedTotal = 0;
        for (Map<String,Object> share : shares) {
            long assignmentId = ((Number) share.get("assignment_id")).longValue();
            String worker = val(share, "worker_name");
            int remaining = n(share.get("remaining"));
            Map<String,Object> entry = entries.get(assignmentId);
            if (entry == null) continue; // 本轮没轮到这个人，待检数量保持不变。
            int passed = nonnegative(entry.get("passedQty"), "「" + worker + "」合格数量");
            int rejected = nonnegative(entry.get("rejectedQty"), "「" + worker + "」不合格数量");
            int rework = nonnegative(entry.get("reworkQty"), "「" + worker + "」待返工数量");
            if (rework > rejected) throw bad("「" + worker + "」待返工数量不能超过不合格数量", 400);
            long counted = (long) passed + rejected;
            if (counted < 1) throw bad("「" + worker + "」至少要填 1 件质检数量", 400);
            if (due == null && counted > remaining)
                throw bad("「" + worker + "」本次质检 " + counted + " 件，超过其待检 " + remaining + " 件", 400);
            Map<String,Object> item = new LinkedHashMap<>();
            item.put("assignmentId", assignmentId);
            item.put("workerName", worker);
            item.put("passed", passed);
            item.put("rejected", rejected);
            item.put("rework", rework);
            item.put("reason", truncate(c(Objects.toString(entry.get("reason"), "")), 1000));
            plan.add(item);
            reworkTotal += rework;
            countedTotal += counted;
        }
        if (plan.isEmpty()) throw bad("请按人分别录入质检数量", 400);
        if (plan.size() != entries.size()) throw bad("分工记录已变更，请重新核对本次质检明细", 409);
        Long resumeCheckId = body.containsKey("resumeCheckId") ? positiveId(body.get("resumeCheckId"), "待交原表") : null;
        if (resumeCheckId != null && (!multi || entries.size() != 1 || plan.size() != 1))
            throw bad("续交时请仅核对待提交原表的这一项分工", 409);
        // 照片只能挂在"本次真正检了活的人"名下，否则会留下没有质检记录的孤儿照片。
        if (!photoOwners.isEmpty()) {
            Set<Long> planned = new HashSet<>();
            for (Map<String,Object> item : plan) planned.add((Long) item.get("assignmentId"));
            for (Long owner : photoOwners) {
                if (owner != null && !planned.contains(owner)) {
                    throw bad("照片归属的人员与本次质检明细不一致，请重新选择照片", 400);
                }
            }
        }
        if (due != null && countedTotal > due)
            throw bad("本次质检合计超过打样实收待检的 " + due + " 件",409);

        if (multi) {
            requireCurrentStage(currentStageId, flowStatus, stageIdOf(job));
            Long stageId = stageOf(workorderOfRow(job), NODE_COLORING_SAMPLE);
            if (stageId == null) throw bad("缺少上色打样样品工序，请主管核对路线",409);
            for (Map<String,Object> item : plan) {
                long owner = (Long) item.get("assignmentId");
                // Reworked pieces may leave the settled quantity unchanged. Use the prior committed inspection instead.
                Long previous = jdbc.queryForObject("SELECT COALESCE(MAX(inspection_id),0) FROM mes_coloring_inspection"
                    + " WHERE job_id=? AND assignment_id=?", Long.class, id, owner);
                int photoIndex = photoOwners.indexOf(owner);
                if (photoIndex < 0 && plan.size()==1) photoIndex = photoOwners.indexOf(null);
                int rejected = (int)item.get("rejected");
                // A defect may open a separate confirmation before this transaction saves its files.
                if (rejected > 0 && photoIndex >= 0) StagePhotoService.prepare(uploads.get(photoIndex));
                Map<String,Object> source = new LinkedHashMap<>();
                source.put("reworkQty",item.get("rework"));
                source.put("reason",item.get("reason"));
                String batchKey = "ASSIGN-" + owner + "-" + previous;
                QualityGate.requirePending(jdbc, stageId, batchKey, resumeCheckId);
                QualityGate.checkExisting(jdbc, stageId, batchKey,
                    (int)item.get("passed"), rejected, photoIndex >= 0, source);
            }
        }
        long actorId = SecurityUtils.getUserId();
        String actorName = SecurityUtils.getUsername();
        for (Map<String,Object> item : plan) {
            jdbc.update("INSERT INTO mes_coloring_inspection(job_id,assignment_id,operation_id,passed_qty,rejected_qty,rework_qty,reason,actor_user_id,actor_name) "
                + "VALUES (?,?,?,?,?,?,?,?,?)", id, item.get("assignmentId"), operation,
                item.get("passed"), item.get("rejected"), item.get("rework"),
                ((String)item.get("reason")).isEmpty() ? null : item.get("reason"), actorId, actorName);
        }
        List<Map<String,Object>> written = inspectionRows(operation);
        if (written.size() != plan.size()) throw bad("质检编号已用于其他任务，请核对原记录", 409);
        long inspectId = ((Number)written.get(0).get("inspection_id")).longValue();
        Map<Long,Long> inspectionByOwner = new HashMap<>();
        for (Map<String,Object> row : written) {
            inspectionByOwner.put(ownerOf(row.get("assignment_id")), ((Number)row.get("inspection_id")).longValue());
        }
        saveInspectionPhotos(id, inspectId, inspectionByOwner, uploads, photoOwners);
        // The quality inspection confirms the 上色打样样品 node, so the sample node
        // counts as completed as soon as every person has been inspected.
        Integer pending = inspectionQuantity == null ? null : pendingExceptionalInspection(id, inspectionQuantity);
        boolean allInspected = pending == null ? pendingInspectableByShare(id) == 0 : pending == 0;
        if (allInspected) completeSampleNode(id);
        String next = reworkTotal > 0 ? "REWORK" : allInspected ? "WAIT_REPORT" : "WAIT_INSPECT";
        jdbc.update("UPDATE mes_coloring_job SET status=? WHERE job_id=?", next, id);
        Map<String,Object> out = inspectionResult(id, operation, written);
        out.put("status", next);
        out.put("inspectionProgress", inspectionProgress(id, pending));
        return out;
    }

    @Transactional
    public Map<String,Object> inspectionReceipt(long jobId, String operationId) {
        requireOperator();
        String operation = norm(operationId);
        lock(jobId);
        List<Map<String,Object>> rows = inspectionRows(operation);
        if (rows.isEmpty() || !ownsInspection(jobId, rows)) throw bad("未查到本次质检回执", 404);
        return inspectionResult(jobId, operation, rows);
    }

    private List<Map<String,Object>> inspectionRows(String operation) {
        return jdbc.queryForList("SELECT inspection_id,job_id,assignment_id,actor_user_id,passed_qty,rejected_qty,rework_qty,reason"
            + " FROM mes_coloring_inspection WHERE operation_id=? ORDER BY inspection_id", operation);
    }

    private boolean ownsInspection(long jobId, List<Map<String,Object>> rows) {
        long actor = SecurityUtils.getUserId();
        return rows.stream().allMatch(r -> ((Number) r.get("job_id")).longValue() == jobId
            && ((Number) r.get("actor_user_id")).longValue() == actor);
    }

    private boolean sameInspection(long jobId, Map<Long,Map<String,Object>> entries, List<Map<String,Object>> saved) {
        if (entries.size() != saved.size() || !ownsInspection(jobId, saved)) return false;
        for (Map<String,Object> row : saved) {
            Map<String,Object> entry = entries.get(ownerOf(row.get("assignment_id")));
            if (entry == null || nonnegative(entry.get("passedQty"), "合格数量") != n(row.get("passed_qty"))
                    || nonnegative(entry.get("rejectedQty"), "不合格数量") != n(row.get("rejected_qty"))
                    || nonnegative(entry.get("reworkQty"), "待返工数量") != n(row.get("rework_qty"))
                    || !truncate(c(val(entry,"reason")), 1000).equals(val(row,"reason"))) return false;
        }
        return true;
    }

    private boolean sameInspectionPhotos(long jobId, String operation, List<Long> owners, List<MultipartFile> uploads) {
        List<Map<String,Object>> photos = jdbc.queryForList("SELECT p.assignment_id,p.sha256"
            + " FROM mes_coloring_progress_photo p JOIN mes_coloring_inspection i ON i.inspection_id=p.inspection_id"
            + " WHERE i.job_id=? AND i.operation_id=? AND NOT EXISTS (SELECT 1 FROM mes_coloring_progress_photo old"
            + " WHERE old.job_id=p.job_id AND old.replaced_by=p.photo_id) ORDER BY p.photo_id", jobId, operation);
        if (photos.size() != owners.size()) return false;
        for (int i = 0; i < photos.size(); i++) {
            if (!Objects.equals(owners.get(i), ownerOf(photos.get(i).get("assignment_id")))
                    || !StagePhotoService.prepare(uploads.get(i)).sha.equals(photos.get(i).get("sha256"))) return false;
        }
        return true;
    }

    // 首次和重放均从已写入的分人明细取数，不把表单或任务累计量当成本次回执。
    private Map<String,Object> inspectionResult(long jobId, String operation, List<Map<String,Object>> rows) {
        Map<String,Object> result = receipt(operation, jobId);
        result.put("id", rows.get(0).get("inspection_id"));
        List<Map<String,Object>> items = new ArrayList<>();
        long passed = 0, rejected = 0, rework = 0;
        for (Map<String,Object> row : rows) {
            Map<String,Object> item = new LinkedHashMap<>();
            item.put("assignmentId", row.get("assignment_id"));
            item.put("passedQty", row.get("passed_qty"));
            item.put("rejectedQty", row.get("rejected_qty"));
            item.put("reworkQty", row.get("rework_qty"));
            passed += n(row.get("passed_qty"));
            rejected += n(row.get("rejected_qty"));
            rework += n(row.get("rework_qty"));
            items.add(item);
        }
        result.put("items", items);
        result.put("passedQty", passed);
        result.put("rejectedQty", rejected);
        result.put("reworkQty", rework);
        return result;
    }

    private int pendingExceptionalInspection(long jobId, int quantity) {
        return (int) Math.max(0, (long) quantity - settledInspectionQuantity(jobId));
    }

    private long settledInspectionQuantity(long jobId) {
        return jdbc.queryForObject(
            "SELECT COALESCE(SUM(passed_qty+rejected_qty-rework_qty),0) FROM mes_coloring_inspection WHERE job_id=?",
            Long.class, jobId);
    }

    /**
     * The split rows of a job that are still in force, each with the quantity the
     * person still owes. A piece that was rejected and marked for rework counts as
     * unsettled again, so it can be inspected once more after the rework.
     */
    private List<Map<String,Object>> activeAssignments(long jobId) {
        List<Map<String,Object>> rows = jdbc.queryForList(
            "SELECT a.assignment_id, a.worker_name, a.quantity,"
            + " COALESCE((SELECT SUM(i.passed_qty+i.rejected_qty-i.rework_qty) FROM mes_coloring_inspection i"
            + "   WHERE i.assignment_id=a.assignment_id),0) AS settled"
            + " FROM mes_coloring_assignment a WHERE a.job_id=? AND a.voided=0 ORDER BY a.assignment_id", jobId);
        for (Map<String,Object> row : rows) {
            row.put("remaining", Math.max(0, n(row.get("quantity")) - n(row.get("settled"))));
        }
        return rows;
    }

    /** The pieces of the job that are still waiting for a per-person inspection. */
    private int pendingInspectableByShare(long jobId) {
        int pending = 0;
        for (Map<String,Object> row : activeAssignments(jobId)) pending += n(row.get("remaining"));
        return pending;
    }

    /**
     * True when the job still carries the old task-level inspection rows. Those rows
     * covered the whole batch at once, so the per-person rule does not apply to them.
     */
    private boolean hasLegacyInspection(long jobId) {
        return scalar("SELECT COUNT(*) FROM mes_coloring_inspection WHERE job_id=? AND assignment_id IS NULL", jobId) > 0;
    }

    /**
     * The per-person inspection state of a job: how many pieces each person got,
     * how many are already settled and how many are still owed.
     */
    private List<Map<String,Object>> inspectionProgress(long jobId, Integer sharedRemaining) {
        List<Map<String,Object>> rows = activeAssignments(jobId);
        for (Map<String,Object> row : rows) {
            long assignmentId = n(row.get("assignment_id"));
            List<Map<String,Object>> sums = jdbc.queryForList(
                "SELECT COALESCE(SUM(passed_qty),0) AS passed, COALESCE(SUM(rejected_qty),0) AS rejected,"
                + " COALESCE(SUM(rework_qty),0) AS rework FROM mes_coloring_inspection WHERE assignment_id=?",
                assignmentId);
            Map<String,Object> total = sums.isEmpty() ? new LinkedHashMap<String,Object>() : sums.get(0);
            int passed = n(total.get("passed"));
            int rejected = n(total.get("rejected"));
            row.put("passed", passed);
            row.put("rejected", rejected);
            row.put("rework", n(total.get("rework")));
            row.put("inspected", passed + rejected);
            row.put("good", passed);
            // 已经拍过的照片跟着人员走，返工时操作员能看到这个人之前传了什么。
            row.put("photos", photoRows("SELECT " + PHOTO_COLUMNS + " FROM mes_coloring_progress_photo "
                + "WHERE job_id=? AND inspection_id IS NOT NULL AND assignment_id=? AND removed_at IS NULL ORDER BY photo_id",
                jobId, assignmentId));
            if (sharedRemaining != null) row.put("remaining", sharedRemaining);
        }
        return rows;
    }

    /**
     * The per-person entries of an inspection request. The JSON body carries them as
     * a list, the multipart form carries them as a JSON string.
     */
    private Map<Long,Map<String,Object>> inspectionEntries(Map<String,Object> body) {
        Map<Long,Map<String,Object>> entries = new LinkedHashMap<>();
        Object raw = body.get("items");
        if (raw == null) return entries;
        List<Map<String,Object>> items = new ArrayList<>();
        if (raw instanceof List) {
            for (Object item : (List<?>) raw) {
                if (item instanceof Map) items.add((Map<String,Object>) item);
            }
        } else if (raw instanceof String && !((String) raw).trim().isEmpty()) {
            try {
                for (JsonNode node : json.readTree((String) raw)) {
                    if (!node.isObject()) continue;
                    Map<String,Object> item = new LinkedHashMap<>();
                    java.util.Iterator<Map.Entry<String,JsonNode>> fields = node.fields();
                    while (fields.hasNext()) {
                        Map.Entry<String,JsonNode> field = fields.next();
                        item.put(field.getKey(), field.getValue().isNumber()
                            ? field.getValue().numberValue() : field.getValue().asText());
                    }
                    items.add(item);
                }
            } catch (JsonProcessingException ex) {
                throw bad("质检明细格式错误", 400);
            }
        }
        for (Map<String,Object> item : items) {
            long assignmentId = positiveId(item.get("assignmentId"), "分工记录");
            if (entries.containsKey(assignmentId)) throw bad("同一分工重复提交了质检数量", 400);
            entries.put(assignmentId, item);
        }
        return entries;
    }

    /** Mark the 上色打样样品 node as completed by the quality inspection. */
    private void completeSampleNode(long jobId) {
        progressRow(jobId, NODE_COLORING_SAMPLE);
        jdbc.update("UPDATE mes_coloring_progress SET completed=1, completed_at=NOW(), completed_by=?, "
            + "updated_at=NOW() WHERE job_id=? AND workshop_code=? AND completed=0",
            SecurityUtils.getUserId(), jobId, NODE_COLORING_SAMPLE);
    }

    /**
     * The two progress nodes must be completed before the quality inspection starts.
     * Only the progress nodes are checked; the inspection node keeps its own row but
     * is not part of this gate.
     */
    private void requireProgressCompleted(long id) {
        for (String code : PROGRESS_NODES) {
            Integer done = jdbc.queryForObject(
                "SELECT COUNT(*) FROM mes_coloring_progress WHERE job_id=? AND workshop_code=? AND completed=1",
                Integer.class, id, code);
            if (done == null || done == 0) throw bad("请先完成上色进度后再质检", 409);
        }
    }

    /**
     * Store the inspection photos and publish them to the 上色打样样品 stage. Each
     * photo keeps the split row it belongs to, and owners[i] describes uploads[i].
     */
    private void saveInspectionPhotos(long jobId, long firstInspectionId, Map<Long,Long> inspectionByOwner,
                                      List<MultipartFile> uploads, List<Long> owners) {
        if (uploads == null || uploads.isEmpty()) return;
        Map<String,Object> job = job(jobId);
        long workorder = n(job.get("workorder_id"));
        Long stageId = stageOf(workorder, NODE_COLORING_SAMPLE);
        for (int i = 0; i < uploads.size(); i++) {
            StagePhotoService.PreparedPhoto photo = StagePhotoService.prepare(uploads.get(i));
            Long owner = owners != null && i < owners.size() ? owners.get(i) : null;
            String operation = norm(UUID.randomUUID().toString());
            long inspectionId = owner == null ? firstInspectionId : inspectionByOwner.get(owner);
            storePhoto(jobId, NODE_COLORING_SAMPLE, operation, photo, inspectionId, owner);
            if (stageId != null) publishToStage(workorder, stageId, NODE_COLORING_SAMPLE, operation, photo);
        }
    }

    /**
     * Parse the per-photo owner list of an inspection request. The JSON body carries
     * it as a list, the multipart form as a JSON string aligned with the uploaded
     * files. A request without owners keeps the old task-level behaviour, so older
     * callers still work; owners[i] == null means "not tied to a person".
     */
    private List<Long> inspectionPhotoOwners(Map<String,Object> body, List<MultipartFile> uploads) {
        int count = uploads == null ? 0 : uploads.size();
        List<Long> owners = new ArrayList<>();
        for (int i = 0; i < count; i++) owners.add(null);
        if (count == 0) return owners;
        if (count > 20) throw bad("一次最多上传 20 张照片", 400);

        Object raw = body.get("photoOwners");
        if (raw == null) return owners;
        List<Object> values = new ArrayList<>();
        if (raw instanceof List) {
            values.addAll((List<?>) raw);
        } else if (raw instanceof String && !((String) raw).trim().isEmpty()) {
            try {
                for (JsonNode node : json.readTree((String) raw)) values.add(node.isNumber() ? node.numberValue() : null);
            } catch (JsonProcessingException ex) {
                throw bad("照片归属格式错误", 400);
            }
        }
        if (values.size() != count) throw bad("照片归属与照片数量不一致，请重新选择照片", 400);

        Map<Long,Integer> perOwner = new HashMap<>();
        for (int i = 0; i < count; i++) {
            Object value = values.get(i);
            Long owner = null;
            if (value instanceof Number) {
                long id = ((Number) value).longValue();
                if (id > 0) owner = id;
            }
            if (owner != null) {
                int used = perOwner.containsKey(owner) ? perOwner.get(owner) : 0;
                if (used >= 6) throw bad("每人最多上传 6 张照片", 400);
                perOwner.put(owner, used + 1);
            }
            owners.set(i, owner);
        }
        return owners;
    }

    // ---------- report (advances main work order + progress board) ----------

    @Transactional(isolation=org.springframework.transaction.annotation.Isolation.READ_COMMITTED)
    public Map<String,Object> report(long id, Map<String,Object> body) {
        requireOperator();
        String operation = norm(String.valueOf(body.get("operationId")));
        Long inspectionId = positiveId(body.get("inspectionId"), "质检记录");
        return flows.batchTransaction(workorderOf(id), ctx -> {
            lock(id);
            if (prior(operation, id, "REPORT") != null) {
                if (scalar("SELECT COUNT(*) FROM mes_coloring_report WHERE job_id=? AND operation_id=? AND inspection_id=?",
                        id,operation,inspectionId)==0) throw bad("原报工对应的质检记录不同，请核对原回执",409);
                return reportedHandoff(id, operation);
            }
            checkReview(id,body);
            Map<String,Object> job = job(id);
            // The report step is only open after a quality inspection was recorded.
            if (!"WAIT_REPORT".equals(val(job, "status"))) throw bad("请先完成质检再报工", 409);
            List<Map<String,Object>> inspection = jdbc.queryForList(
                "SELECT passed_qty FROM mes_coloring_inspection WHERE inspection_id=? AND job_id=?", inspectionId, id);
            if (inspection.isEmpty()) throw bad("质检记录不存在", 404);
            if (scalar("SELECT COUNT(*) FROM mes_coloring_report WHERE inspection_id=?", inspectionId) > 0)
                throw bad("该质检已报工", 409);
            boolean pilotHandoff = isPilotPlatingHandoff(job);
            Integer sampleQuantity = substageReceiptQuantity(job, NODE_COLORING_SAMPLE);
            Integer inspectionQuantity = sampleQuantity == null ? substageReceiptQuantity(job, NODE_COLORING_SAMPLE_PROCESS) : sampleQuantity;
            // 分人质检：报工数量取全单合格合计，每个人的合格数都要算进来。
            int good = scalar("SELECT COALESCE(SUM(passed_qty),0) FROM mes_coloring_inspection WHERE job_id=?", id);
            // 每个人都检完才允许报工。历史任务级质检记录不受这条限制。
            boolean legacyInspection = hasLegacyInspection(id);
            if (inspectionQuantity == null && !legacyInspection && pendingInspectableByShare(id) != 0)
                throw bad("仍有人员未完成质检，无法放行上色报工", 409);
            if (inspectionQuantity != null) {
                if (settledInspectionQuantity(id) != inspectionQuantity || good > inspectionQuantity)
                    throw bad("打样质检件数与本轮实收不一致，请先核对后再报工",409);
            }
            if (inspectionQuantity == null && pilotHandoff && good > n(job.get("received_qty")))
                throw bad("上色合格数量超过实收交接数量，请核对分工质检", 409);
            if (inspectionQuantity == null && pilotHandoff && legacyInspection) {
                if (pendingInspectable(id) != 0
                    || scalar("SELECT COALESCE(SUM(rework_qty),0) FROM mes_coloring_inspection WHERE job_id=?",id) != 0)
                    throw bad("仍有待检或待返工件数，无法放行上色报工",409);
            }
            if (good < 1) throw bad("无合格品不可报工", 409);

            long stageId = stageIdOf(job);
            requireCurrentStage(ctx.order().getCurrentStageId(), ctx.order().getFlowStatus(), stageId);
            Map<String,Object> advanced = advanceComplete(job, operation, good, ctx.actorId(), pilotHandoff, inspectionQuantity);
            jdbc.update("INSERT INTO mes_coloring_report(job_id,inspection_id,operation_id,quantity,flow_advanced,actor_user_id,actor_name) "
                + "VALUES (?,?,?,?,?,?,?)", id, inspectionId, operation, good, 1,
                SecurityUtils.getUserId(), SecurityUtils.getUsername());
            jdbc.update("UPDATE mes_coloring_job SET status='DONE' WHERE job_id=?", id);
            Map<String,Object> out = new LinkedHashMap<>(receipt(operation, id));
            out.put("flowAdvanced", true);
            out.put("quantity", good);
            out.put("flow", advanced);
            return out;
        });
    }

    /** Read the recorded successor of this report rather than the order's potentially later current stage. */
    private Map<String,Object> reportedHandoff(long id, String operation) {
        Map<String,Object> row = jdbc.queryForMap(
            "SELECT r.quantity,r.flow_advanced,o.result_version,o.result_flow_status,o.result_current_stage_id,"
                + "s.stage_id,s.stage_status,s.workshop_name_snapshot,s.workshop_code_snapshot"
                + " FROM mes_coloring_report r JOIN mes_coloring_job j ON j.job_id=r.job_id"
                + " LEFT JOIN badge_order_flow_operation o ON o.workorder_id=j.workorder_id AND o.operation_id=r.operation_id"
                + " AND o.action_name='COLORING_REPORT_DONE'"
                + " LEFT JOIN badge_order_stage s ON s.stage_id=o.result_current_stage_id AND s.workorder_id=j.workorder_id"
                + " WHERE r.job_id=? AND r.operation_id=?", id, operation);
        Map<String,Object> out = receipt(operation, id);
        out.put("quantity", row.get("quantity"));
        Object flowAdvanced = row.get("flow_advanced");
        out.put("flowAdvanced", Boolean.TRUE.equals(flowAdvanced) || flowAdvanced instanceof Number && n(flowAdvanced) != 0);
        if (row.get("result_version") == null) return out;
        Map<String,Object> advance = new LinkedHashMap<>();
        advance.put("version", row.get("result_version"));
        advance.put("flowStatus", row.get("result_flow_status"));
        advance.put("currentStageId", row.get("result_current_stage_id"));
        advance.put("nextStageName", row.get("workshop_name_snapshot"));
        advance.put("nextStageStatus", row.get("stage_status"));
        out.put("flow", advance);
        if (row.get("stage_id") != null) {
            Map<String,Object> next = new LinkedHashMap<>();
            next.put("stageId", row.get("stage_id"));
            next.put("workshopName", row.get("workshop_name_snapshot"));
            next.put("workshopCode", row.get("workshop_code_snapshot"));
            next.put("status", row.get("stage_status"));
            out.put("nextStage", next);
        }
        return out;
    }

    /** The bytes of an uploaded coloring photo. */
    @Transactional(readOnly = true)
    public Map<String,Object> photo(long photoId) {
        access();
        Map<String,Object> row = jdbc.queryForMap(
            "SELECT original_name,mime_type,storage_key FROM mes_coloring_progress_photo WHERE photo_id=? AND removed_at IS NULL",
            photoId);
        java.nio.file.Path file = files.path(val(row, "storage_key"));
        byte[] bytes;
        try { bytes = java.nio.file.Files.readAllBytes(file); }
        catch (java.io.IOException e) { throw bad("照片文件暂不可用", 503); }
        Map<String,Object> out = new LinkedHashMap<>();
        out.put("originalFilename", val(row, "original_name"));
        out.put("mimeType", val(row, "mime_type"));
        out.put("bytes", bytes);
        return out;
    }

    // ---------- feedback (order-level, written from the coloring module) ----------

    /**
     * The feedback and sample decision tables ship with their own migration. The
     * coloring workbench must keep working on an installation where that migration
     * has not been applied yet, so the new reads are skipped until the tables exist.
     */
    private volatile Boolean feedbackTablesReady;

    private boolean feedbackTablesReady() {
        Boolean ready = feedbackTablesReady;
        if (ready != null) return ready;
        int count = scalar("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema=DATABASE()"
            + " AND table_name IN ('mes_coloring_feedback','mes_coloring_sample_decision')");
        ready = count == 2;
        feedbackTablesReady = ready;
        return ready;
    }

    /** Add an order-level feedback entry. Idempotent by operationId. */
    @Transactional
    public Map<String,Object> addFeedback(long id, Map<String,Object> body) {
        requireOperator();
        if (!feedbackTablesReady()) throw bad("反馈表尚未初始化，请先执行数据库迁移", 503);
        String operation = norm(String.valueOf(body.get("operationId")));
        long jobId = id;
        // The first write of an operation has no stored row yet, so the lookup must
        // tolerate an empty result instead of failing the whole request.
        List<Long> existing = jdbc.queryForList(
            "SELECT feedback_id FROM mes_coloring_feedback WHERE source_record_id=? LIMIT 1", Long.class, operation);
        if (!existing.isEmpty()) {
            Map<String,Object> done = new LinkedHashMap<>();
            done.put("feedbackId", existing.get(0));
            done.put("duplicate", true);
            return done;
        }
        String content = c(String.valueOf(body.get("content") == null ? "" : body.get("content")));
        if (content.isEmpty()) throw bad("请填写反馈内容", 400);
        if (content.length() > 2000) throw bad("反馈内容不能超过 2000 字", 400);
        String direction = c(String.valueOf(body.get("direction") == null ? "" : body.get("direction")));
        if (!"TO_PREVIOUS".equals(direction) && !"TO_NEXT".equals(direction))
            throw bad("反馈方向无效", 400);
        String targetStage = c(String.valueOf(body.get("targetStage") == null ? "" : body.get("targetStage")));
        if (targetStage.length() > 64) throw bad("目标工序不能超过 64 字", 400);
        long workorder = workorderOf(jobId);
        String actorName = SecurityUtils.getUsername();
        long actorId = SecurityUtils.getUserId();
        jdbc.update("INSERT INTO mes_coloring_feedback"
                + " (workorder_id,job_id,source_record_id,source_stage,source_name,direction,target_stage,content,created_by)"
                + " VALUES (?,?,?,'COLORING',?,?,?,?,?)",
            workorder, jobId, operation.isEmpty() ? null : operation, actorName, direction,
            targetStage.isEmpty() ? null : targetStage, content, actorId);
        Long feedbackId = jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        Map<String,Object> out = new LinkedHashMap<>();
        out.put("feedbackId", feedbackId);
        out.put("feedbacks", feedbacksOfWorkorder(workorder));
        return out;
    }

    // ---------- sample decision (bulk confirmation / abandonment archival) ----------

    /** Record a customer decision on the sample; the original work order stays untouched. */
    @Transactional
    public Map<String,Object> decideSample(long id, Map<String,Object> body) {
        requireOperator();
        if (!feedbackTablesReady()) throw bad("打样决策表尚未初始化，请先执行数据库迁移", 503);
        String decision = c(String.valueOf(body.get("decision") == null ? "" : body.get("decision")));
        if (!"BULK".equals(decision) && !"ABANDON".equals(decision))
            throw bad("打样决策无效", 400);
        String reason = truncate(c(String.valueOf(body.get("reason") == null ? "" : body.get("reason"))), 1000);
        if ("ABANDON".equals(decision) && reason.isEmpty()) throw bad("放弃打样必须填写原因", 400);
        Map<String,Object> job = job(id);
        long workorder = workorderOfRow(job);
        // Only the sample stage can decide: inspection must be recorded.
        if (scalar("SELECT COUNT(*) FROM mes_coloring_inspection WHERE job_id=?", id) == 0)
            throw bad("请先完成打样质检再登记客户决定", 409);
        // A retried request must not create a second decision record.
        String operation = norm(String.valueOf(body.get("operationId")));
        List<Long> replay = jdbc.queryForList(
            "SELECT decision_id FROM mes_coloring_sample_decision WHERE operation_id=? LIMIT 1", Long.class, operation);
        if (!replay.isEmpty()) {
            Map<String,Object> done = new LinkedHashMap<>();
            done.put("id", id);
            done.put("decisionId", replay.get(0));
            done.put("duplicate", true);
            done.put("sampleDecision", sampleDecision(id));
            return done;
        }
        String actorName = SecurityUtils.getUsername();
        long actorId = SecurityUtils.getLoginUser().getUserId();
        jdbc.update("INSERT INTO mes_coloring_sample_decision"
                + " (job_id,workorder_id,operation_id,decision,reason,created_by,created_name) VALUES (?,?,?,?,?,?,?)",
            id, workorder, operation, decision, reason.isEmpty() ? null : reason, actorId, actorName);
        Map<String,Object> out = new LinkedHashMap<>();
        out.put("id", id);
        out.put("sampleDecision", sampleDecision(id));
        return out;
    }

    // ---------- helpers ----------

    private void requireCurrentStage(Long currentStageId, String flowStatus, long stageId) {
        if (!"ACTIVE".equals(flowStatus) || !Objects.equals(currentStageId, stageId))
            throw bad("当前上色工序已变化，请刷新后核对工单", 409);
    }

    /** Resolve the stage of a production node by workshop code (never by a stored id). */
    private Long stageOf(long workorderId, String workshopCode) {
        List<Long> rows = jdbc.queryForList(
            "SELECT stage_id FROM badge_order_stage WHERE workorder_id=? AND workshop_code_snapshot=? "
            + "AND seq_no > 0 ORDER BY seq_no LIMIT 1", Long.class, workorderId, workshopCode);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private String workshopName(String workshopCode) {
        List<String> rows = jdbc.queryForList(
            "SELECT workshop_name FROM md_workshop WHERE workshop_code=?", String.class, workshopCode);
        return rows.isEmpty() ? workshopCode : rows.get(0);
    }

    /** The progress row of a node, created on demand. */
    private long progressRow(long jobId, String workshopCode) {
        List<Long> existing = jdbc.queryForList(
            "SELECT progress_id FROM mes_coloring_progress WHERE job_id=? AND workshop_code=?",
            Long.class, jobId, workshopCode);
        if (!existing.isEmpty()) return existing.get(0);
        jdbc.update("INSERT INTO mes_coloring_progress(job_id,workshop_code,workshop_name) VALUES (?,?,?)",
            jobId, workshopCode, workshopName(workshopCode));
        List<Long> created = jdbc.queryForList(
            "SELECT progress_id FROM mes_coloring_progress WHERE job_id=? AND workshop_code=?",
            Long.class, jobId, workshopCode);
        if (created.isEmpty()) throw bad("上色进度节点创建失败", 500);
        return created.get(0);
    }

    /** Photos of a node, exposed to the coloring page. */
    private List<Map<String,Object>> photos(long jobId, String workshopCode) {
        List<Map<String,Object>> rows = jdbc.queryForList("SELECT photo_id AS id,original_name AS originalName,mime_type AS mimeType,"
            + "size_bytes AS sizeBytes,created_at AS createdAt FROM mes_coloring_progress_photo "
            + "WHERE job_id=? AND workshop_code=? AND removed_at IS NULL ORDER BY photo_id",
            jobId, workshopCode);
        rows.forEach(row -> row.put("contentUrl", "/photos/" + val(row, "id") + "/content"));
        return rows;
    }

    /**
     * Publish the photo to the progress board gallery of the matching stage, so the
     * administrator sees it in the order detail progress view.
     */
    private void publishToStage(long workorderId, Long stageId, String workshopCode,
                                String operation, StagePhotoService.PreparedPhoto photo) {
        if (stagePhotos == null) return;
        Map<String,Object> stage = jdbc.queryForMap(
            "SELECT attempt_no FROM badge_order_stage WHERE stage_id=?", stageId);
        int attempt = stage.get("attempt_no") == null ? 1 : n(stage.get("attempt_no"));
        String hash = OrderFields.hash(Arrays.asList("COLORING_PROGRESS", workshopCode, operation, photo.sha));
        stagePhotos.saveColoringEvidence(workorderId, stageId, attempt, operation, hash, photo);
        // Remember the published photo so a later delete can retire it from the board.
        Integer published = jdbc.queryForObject(
            "SELECT photo_id FROM badge_order_stage_photo WHERE operation_id=?", Integer.class, operation);
        if (published != null && published > 0) {
            jdbc.update("UPDATE mes_coloring_progress_photo SET stage_photo_id=? WHERE operation_id=?",
                published, operation);
        }
    }

    private Map<String,Object> prior(String operation, long jobId, String type) {
        String table;
        switch (type) {
            case "RECEIVE": table = "badge_order_flow_operation"; break;
            case "REPORT": table = "mes_coloring_report"; break;
            default: throw bad("未知操作类型", 400);
        }
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM " + table + " WHERE operation_id=?", Integer.class, operation);
        if (count == null || count == 0) return null;
        if ("RECEIVE".equals(type)) {
            // Flow operation has workorder_id, not job_id; replayer simply returns stored receipt.
            return Collections.singletonMap("duplicate", true);
        }
        List<Long> owners = jdbc.queryForList("SELECT job_id FROM " + table + " WHERE operation_id=?", Long.class, operation);
        if (!owners.isEmpty() && n(owners.get(0)) != jobId) throw bad("操作编号已用于其他任务", 409);
        return Collections.singletonMap("duplicate", true);
    }

    private Map<String,Object> receipt(String operation, long jobId) {
        Map<String,Object> out = new LinkedHashMap<>();
        out.put("operationId", operation); out.put("jobId", jobId);
        return out;
    }

    /**
     * Advance the main work order on receive. Mirrors BadgeFlowActionService.receiveColoring
     * but resolves the stage by the linked job, so it also works when the coloring workshop
     * is named differently (e.g. the '表面处理' sample stage).
     */
    private void advanceReceive(Map<String,Object> job, String operation, long actorId) {
        long workorder = n(job.get("workorder_id")), stageId = n(job.get("stage_id"));
        Map<String,Object> flow = flow(workorder);
        Map<String,Object> stage = stage(stageId);
        if (!"WAIT_RECEIVE".equals(val(stage, "stage_status"))) throw bad("上色工序未处于待接收状态", 409);
        jdbc.update("UPDATE badge_order_stage SET stage_status='IN_PROGRESS',received_at=NOW(),received_by=?,updated_at=NOW() WHERE stage_id=?", actorId, stageId);
        insertEvent(flow, stageId, n(stage.get("attempt_no")), "RECEIVED_STARTED", "WAIT_RECEIVE", "IN_PROGRESS", operation, actorId, "上色收料确认（独立工作台）");
        long version = n(flow.get("version")) + 1;
        jdbc.update("UPDATE badge_order_flow SET version=?,updated_at=NOW() WHERE workorder_id=?", version, workorder);
        recordReceiveOperation(workorder, stageId, operation, actorId, n(flow.get("version")), version);
    }

    private void recordReceiveOperation(long workorder, long stageId, String operation, long actorId,
                                        long previousVersion, long version) {
        String hash = OrderFields.hash(Arrays.asList("COLORING_RECEIVE", stageId, previousVersion));
        jdbc.update("INSERT INTO badge_order_flow_operation(workorder_id,operation_id,actor_user_id,action_name,scope_stage_id,request_hash,result_version,result_flow_status,result_current_stage_id,created_at) "
            + "VALUES (?,?,?,?,?,?,?,'ACTIVE',?,NOW())", workorder, operation, actorId, "COLORING_RECEIVE", stageId, hash, version, stageId);
    }

    /** Advance the main work order on report, including handoff to the next stage. */
    private Map<String,Object> advanceComplete(Map<String,Object> job, String operation, int quantity, long actorId,
                                               boolean pilotHandoff, Integer inspectionQuantity) {
        long workorder = n(job.get("workorder_id")), stageId = n(job.get("stage_id"));
        Map<String,Object> flow = flow(workorder);
        Map<String,Object> stage = stage(stageId);
        if (!"IN_PROGRESS".equals(val(stage, "stage_status")))
            throw bad("上色工序状态不允许报工", 409);
        int attempt = n(stage.get("attempt_no"));
        if (stageExceptions != null) {
            assertColoringRelease(workorder, stageId, true);
            Integer actual = exceptionalIntakeQuantity(workorder, stageId, attempt);
            if (actual != null) {
                requireExceptionIntake(workorder, stage, actual);
                if (actual != n(job.get("received_qty")) || (inspectionQuantity == null && quantity > actual))
                    throw bad("异常实收件数与上色作业不一致，请先核对分工和品检再报工", 409);
            }
        }
        if (pilotHandoff && !(stageId+":"+attempt).equals(val(job,"source_record_id")))
            throw bad("上色工序轮次已变化，请打开当前批次",409);
        int sequence = n(stage.get("seq_no"));
        List<Map<String,Object>> sampleNodes = jdbc.queryForList(
            "SELECT stage_id,attempt_no,workshop_code_snapshot,stage_status FROM badge_order_stage"
                + " WHERE flow_id=? AND seq_no IN (?,?) ORDER BY seq_no", flow.get("flow_id"), sequence+1, sequence+2);
        boolean finishSampleNodes = sampleNodes.size() == 2
            && NODE_COLORING_SAMPLE_PROCESS.equals(val(sampleNodes.get(0), "workshop_code_snapshot"))
            && NODE_COLORING_SAMPLE.equals(val(sampleNodes.get(1), "workshop_code_snapshot"));
        boolean multi = "multi-v1".equals(flow.get("template_version"));
        if ((pilotHandoff || multi) && !finishSampleNodes) throw bad("工单缺少相邻的上色打样工序", 409);
        int lastSeq = finishSampleNodes ? sequence+2 : sequence;
        List<Map<String,Object>> nextStages = jdbc.queryForList(
            "SELECT stage_id,seq_no,stage_status,attempt_no,workshop_code_snapshot,workshop_name_snapshot FROM badge_order_stage"
                + " WHERE workorder_id=? AND seq_no>? ORDER BY seq_no LIMIT 1",
            workorder, lastSeq);
        Long nextId = nextStages.isEmpty() ? null : (long) n(nextStages.get(0).get("stage_id"));
        String flowStatus = nextId == null ? "WAIT_CLOSE" : "ACTIVE";
        Map<String,Object> next = nextId == null ? Collections.emptyMap() : nextStages.get(0);
        if (multi && (!"FORGEFLOW-N026".equals(val(next, "workshop_code_snapshot"))
            || !"BLOCKED".equals(val(next, "stage_status")) || n(next.get("seq_no")) != lastSeq+1))
            throw bad("上色后应接上色样品品检，请主管核对路线与当前状态",409);
        boolean printingAlreadyStarted = finishSampleNodes && isProvisionalPrintingReceipt(workorder, sampleNodes.get(1), next);
        if (nextId != null && pilotHandoff && !"BLOCKED".equals(val(next, "stage_status")) && !printingAlreadyStarted)
            throw bad("上色后续工序状态已变化",409);

        jdbc.update("UPDATE badge_order_stage SET stage_status='DONE',completed_at=NOW(),completed_by=?,updated_at=NOW() WHERE stage_id=?", actorId, stageId);
        insertEvent(flow, stageId, n(stage.get("attempt_no")), "STAGE_COMPLETED", "IN_PROGRESS", "DONE", operation, actorId, "上色报工完成，累计合格 " + quantity + " 件");
        if (finishSampleNodes) completeColoringNodes(job,flow,sampleNodes,operation,actorId);
        if (nextId != null && !printingAlreadyStarted) {
            // 下一道工序统一置为待接收，由该部门自己确认接收后再开工。这与工序看板
            // 上其他部门交接后的状态一致，也避免上色单方面替印刷决定开工时点。
            String targetStatus = "WAIT_RECEIVE";
            jdbc.update("UPDATE badge_order_stage SET stage_status=?,handed_off_at=NOW(),updated_at=NOW() WHERE stage_id=?",
                targetStatus, nextId);
            insertEvent(flow, nextId, n(next.get("attempt_no")), "HANDOFF_READY", val(next, "stage_status"), targetStatus, operation + ":next", actorId, "上色报工完成，累计合格 " + quantity + " 件");
        } else if (nextId == null) {
            insertEvent(flow, null, null, "ALL_STAGES_COMPLETED", "ACTIVE", flowStatus, operation + ":wait", actorId, "上色报工完成");
        }
        long version = n(flow.get("version")) + 1;
        jdbc.update("UPDATE badge_order_flow SET flow_status=?,current_stage_id=?,version=?,updated_at=NOW() WHERE workorder_id=?", flowStatus, nextId, version, workorder);
        String hash = OrderFields.hash(Arrays.asList("COLORING_REPORT_DONE", stageId, n(flow.get("version")), quantity, nextId));
        jdbc.update("INSERT INTO badge_order_flow_operation(workorder_id,operation_id,actor_user_id,action_name,scope_stage_id,request_hash,result_version,result_flow_status,result_current_stage_id,created_at) "
            + "VALUES (?,?,?,?,?,?,?,?,?,NOW())", workorder, operation, actorId, "COLORING_REPORT_DONE", stageId, hash, version, flowStatus, nextId);
        Map<String,Object> out = new LinkedHashMap<>();
        out.put("version", version); out.put("flowStatus", flowStatus); out.put("currentStageId", nextId);
        out.put("nextStageName", next.get("workshop_name_snapshot"));
        out.put("nextStageStatus", nextId == null ? null : printingAlreadyStarted ? "IN_PROGRESS" : "WAIT_RECEIVE");
        return out;
    }

    private boolean isProvisionalPrintingReceipt(long workorderId, Map<String,Object> sample, Map<String,Object> target) {
        return stageExceptions != null && "FORGEFLOW-N015".equals(val(target,"workshop_code_snapshot"))
            && "IN_PROGRESS".equals(val(target,"stage_status"))
            && stageExceptions.allowsLocalWork(workorderId, ((Number) target.get("stage_id")).longValue(), n(target.get("attempt_no")),
                ((Number) sample.get("stage_id")).longValue(), n(sample.get("attempt_no")));
    }

    private boolean isPilotPlatingHandoff(Map<String,Object> job) {
        return "STAGE_HANDOFF".equals(val(job,"source_type"))
            && ("multi-v1".equals(flow(workorderOfRow(job)).get("template_version"))
                || scalar("SELECT COUNT(*) FROM mes_stamping_order WHERE workorder_id=?",job.get("workorder_id")) == 1);
    }

    private void completeColoringNodes(Map<String,Object> job, Map<String,Object> flow,
                                       List<Map<String,Object>> nodes, String operation, long actorId) {
        for (Map<String,Object> node : nodes) {
            long stageId=n(node.get("stage_id"));
            String from = val(node,"stage_status");
            if (!"BLOCKED".equals(from) && (!"IN_PROGRESS".equals(from) || stageExceptions == null
                || stageExceptions.exceptionReceiptQuantity(workorderOfRow(job), stageId, n(node.get("attempt_no"))) == null))
                throw bad("上色子工序状态已变化，请重新核对",409);
            if(jdbc.update("UPDATE badge_order_stage s JOIN mes_coloring_progress p ON p.job_id=?"
                + " AND p.workshop_code=s.workshop_code_snapshot AND p.completed=1 AND p.completed_at IS NOT NULL"
                + " SET s.stage_status='DONE',s.completed_at=p.completed_at,s.completed_by=p.completed_by,s.updated_at=NOW()"
                + " WHERE s.stage_id=? AND s.stage_status=?",job.get("job_id"),stageId,from)!=1)
                throw bad("上色子工序缺少本批次的完成记录，请核对报工",409);
            insertEvent(flow,stageId,n(node.get("attempt_no")),"STAGE_COMPLETED",from,"DONE",
                operation+":node:"+stageId,actorId,"同批上色作业已记录本工序实际完成");
        }
    }

    private void insertEvent(Map<String,Object> flow, Long stageId, Integer attempt, String type, String from, String to, String operation, long actorId, String remark) {
        jdbc.update("INSERT INTO badge_order_flow_event(flow_id,workorder_id,stage_id,event_type,attempt_no,from_status,to_status,"
            + "actor_user_id,remark,operation_id,source,created_at) VALUES (?,?,?,?,?,?,?,?,?,?,'AUTHENTICATED_API',NOW())",
            n(flow.get("flow_id")), n(flow.get("workorder_id")), stageId, type, attempt, from, to, actorId, remark, operation);
    }

    private Map<String,Object> flow(long workorder) {
        List<Map<String,Object>> rows = jdbc.queryForList("SELECT * FROM badge_order_flow WHERE workorder_id=?", workorder);
        if (rows.isEmpty()) throw bad("工单流转不存在", 404);
        return rows.get(0);
    }

    private Map<String,Object> stage(long stageId) {
        List<Map<String,Object>> rows = jdbc.queryForList("SELECT * FROM badge_order_stage WHERE stage_id=?", stageId);
        if (rows.isEmpty()) throw bad("上色工序不存在", 404);
        return rows.get(0);
    }

    private Map<String,Object> job(long id) {
        List<Map<String,Object>> found = jdbc.queryForList("SELECT * FROM mes_coloring_job WHERE job_id=?", id);
        if (found.isEmpty()) throw bad("上色任务不存在", 404);
        return found.get(0);
    }

    private long workorderOf(long id) { return ((Number)job(id).get("workorder_id")).longValue(); }

    private void lock(long id) {
        if (jdbc.queryForList("SELECT job_id FROM mes_coloring_job WHERE job_id=? FOR UPDATE", Long.class, id).isEmpty())
            throw bad("上色任务不存在", 404);
    }

    private int pendingInspectable(long id) {
        int received = firstInt(jdbc.queryForObject("SELECT received_qty FROM mes_coloring_job WHERE job_id=?", Integer.class, id));
        int inspected = firstInt(jdbc.queryForObject("SELECT COALESCE(SUM(passed_qty+rejected_qty),0) FROM mes_coloring_inspection WHERE job_id=?", Integer.class, id));
        return Math.max(0, received - inspected);
    }

    private static int firstInt(Integer v) { return v == null ? 0 : v; }

    private String norm(Object value) {
        String v = c(Objects.toString(value, ""));
        if (!v.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) throw bad("操作编号必须是 UUID", 400);
        return v.toLowerCase(Locale.ROOT);
    }

    private int positive(Object value, String label) {
        int number = integer(value, label);
        if (number < 1) throw bad(label + "必须大于零", 400);
        return number;
    }

    private int nonnegative(Object value, String label) {
        int number = integer(value, label);
        if (number < 0) throw bad(label + "不能为负", 400);
        return number;
    }

    private int integer(Object value, String label) {
        if (value == null || c(value.toString()).isEmpty()) throw bad("请填写" + label, 400);
        try { return new java.math.BigDecimal(value.toString()).intValueExact(); }
        catch (Exception ex) { throw bad(label + "必须为非负整数", 400); }
    }

    private long positiveId(Object value, String label) {
        try {
            long id = Long.parseLong(Objects.toString(value, ""));
            if (id > 0) return id;
        } catch (Exception ignored) { }
        throw bad(label + "无效", 400);
    }

    private int scalar(String sql, Object... args) {
        Integer v = jdbc.queryForObject(sql, Integer.class, args);
        return v == null ? 0 : v;
    }

    private int page(Object value, int def, int max) {
        try { int v = Integer.parseInt(Objects.toString(value, "")); return v > 0 && v <= max ? v : def; }
        catch (Exception ignored) { return def; }
    }

    private static String c(String value) { return value == null ? "" : value.trim(); }
    private static String val(Map<String,Object> row, String key) { return Objects.toString(row.get(key), ""); }
    private static String first(String a, String b) { return a == null || a.isEmpty() ? Objects.toString(b, "") : a; }
    private static String truncate(String value, int max) { return value == null ? "" : value.length() <= max ? value : value.substring(0, max); }
    private static int n(Object value) { return value == null ? 0 : ((Number)value).intValue(); }
    private static ServiceException bad(String message, int code) { return new ServiceException(message, code); }
}
