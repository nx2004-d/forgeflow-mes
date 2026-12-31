package com.forgeflow.mes.order.coloring;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.order.OrderFields;
import com.forgeflow.mes.order.StagePhotoService;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.multipart.MultipartFile;
import java.nio.file.Files;
import java.util.*;

@Service
public class ColoringWorkService {
    private static final int MAX_DEFECT_ROWS = 30;
    private static final int DEFAULT_PAGE_SIZE = 10;
    private static final int MAX_PAGE_SIZE = 100;
    private static final ObjectMapper JSON = new ObjectMapper().enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private static final String TOTAL_COLUMNS =
        "COALESCE(SUM(CASE WHEN a.action_type='RECEIVE' THEN a.received_qty END),0) AS received, "
        + "COALESCE(SUM(CASE WHEN a.action_type='RECEIVE' THEN a.available_qty END),0) AS confirmed, "
        + "COALESCE(SUM(CASE WHEN a.action_type='INSPECT' THEN a.quantity END),0) AS inspected, "
        + "COALESCE(SUM(CASE WHEN a.action_type='INSPECT' THEN a.rework_qty WHEN a.action_type='REINSPECT' "
        + "THEN a.rework_qty-a.quantity END),0) AS rework, "
        + "COALESCE(SUM(CASE WHEN a.action_type='REPORT' THEN a.passed_qty END),0) AS qualified, "
        + "COALESCE(SUM(CASE WHEN a.action_type IN ('INSPECT','REINSPECT') AND NOT EXISTS "
        + "(SELECT 1 FROM mes_coloring_action r WHERE r.related_action_id=a.action_id AND r.action_type='REPORT') "
        + "THEN 1 ELSE 0 END),0) AS pending_reports, "
        + "COALESCE(SUM(CASE WHEN a.action_type IN ('INSPECT','REINSPECT') THEN a.rejected_qty-a.rework_qty END),0) AS rejected";
    private static final String ACTION_TIME_COLUMNS =
        ", DATE_FORMAT(MIN(CASE WHEN a.action_type='RECEIVE' THEN a.created_at END), '%Y-%m-%d %H:%i') AS received_at"
        + ", DATE_FORMAT(MAX(o.created_at), '%Y-%m-%d %H:%i') AS completed_at";
    private static final String TIMED_ACTIONS =
        " FROM mes_coloring_action a JOIN mes_coloring_batch b ON b.batch_id=a.batch_id"
        + " LEFT JOIN badge_order_flow_operation o ON o.workorder_id=b.workorder_id AND o.operation_id=a.operation_id"
        + " AND a.action_type IN ('REPORT','HANDOFF') AND o.action_name IN ('COLORING_REPORT_DONE','COLORING_HANDOFF')";
    private static final String EFFECTIVE_STATUS_SQL =
        "CASE WHEN b.status IN ('WAIT_RECEIVE','DONE','NO_QUALIFIED') THEN b.status "
        + "WHEN COALESCE(t.pending_reports,0)>0 THEN 'WAIT_REPORT' "
        + "WHEN COALESCE(t.rework,0)>0 THEN 'REWORK' "
        + "WHEN b.status='WAIT_HANDOFF' AND COALESCE(t.confirmed,0)<=COALESCE(t.inspected,0) "
        + "AND COALESCE(t.pending_reports,0)=0 THEN 'WAIT_HANDOFF' ELSE 'WAIT_INSPECT' END";
    private static final Totals EMPTY_TOTALS = new Totals(Collections.emptyMap());
    private final JdbcTemplate jdbc;
    private final BadgeFlowActionService flows;
    private final BatchEvidenceStore files;
    private final StagePhotoService stagePhotos;
    public ColoringWorkService(JdbcTemplate jdbc, BadgeFlowActionService flows, BatchEvidenceStore files) {
        this(jdbc, flows, files, null);
    }
    @Autowired
    public ColoringWorkService(JdbcTemplate jdbc, BadgeFlowActionService flows, BatchEvidenceStore files, StagePhotoService stagePhotos) {
        this.jdbc = jdbc;
        this.flows = flows;
        this.files = files;
        this.stagePhotos = stagePhotos;
    }

    @Transactional(readOnly = true)
    public Map<String,Object> batches(Map<String,String> filters) {
        access();
        int requestedPage = pageNumber(filters.get("pageNum"), 1, Integer.MAX_VALUE);
        int pageSize = pageNumber(filters.get("pageSize"), DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE);
        String search = c(filters.get("search"));
        String source = c(filters.get("source"));
        String status = batchStatusFilter(filters.get("status"));
        String pattern = "%" + search + "%";
        boolean derivedStatus = Arrays.asList("WAIT_REPORT", "REWORK", "WAIT_INSPECT", "WAIT_HANDOFF").contains(status);
        StringBuilder fromSql = new StringBuilder(" FROM mes_coloring_batch b JOIN pro_workorder w ON w.workorder_id=b.workorder_id");
        if (derivedStatus) {
            fromSql.append(" LEFT JOIN (SELECT a.batch_id, ").append(TOTAL_COLUMNS)
                .append(" FROM mes_coloring_action a GROUP BY a.batch_id) t ON t.batch_id=b.batch_id");
        }
        fromSql.append(" WHERE (?='' OR b.order_no LIKE ? OR COALESCE(b.design_no,'') LIKE ? "
            + "OR COALESCE(b.style_name,'') LIKE ? OR b.batch_no LIKE ?) AND (?='' OR b.source_name=?)");
        List<Object> parameters = new ArrayList<>(Arrays.asList(search, pattern, pattern, pattern, pattern, source, source));
        java.sql.Date from = filterDate(filters.get("dateFrom"));
        java.sql.Date to = filterDate(filters.get("dateTo"));
        if (from != null) {
            fromSql.append(" AND b.handoff_date>=?");
            parameters.add(from);
        }
        if (to != null) {
            fromSql.append(" AND b.handoff_date<=?");
            parameters.add(to);
        }
        if (!status.isEmpty()) {
            fromSql.append(" AND ").append(derivedStatus ? EFFECTIVE_STATUS_SQL : "b.status").append("=?");
            parameters.add(status);
        }

        long total = jdbc.queryForObject("SELECT COUNT(*)" + fromSql, Long.class, parameters.toArray());
        long lastPage = total == 0 ? 1 : (total - 1) / pageSize + 1;
        int pageNum = (int) Math.min(requestedPage, lastPage);
        List<Map<String,Object>> rows = new ArrayList<>();
        if (total > 0) {
            parameters.add(pageSize);
            parameters.add((pageNum - 1L) * pageSize);
            List<Map<String,Object>> page = jdbc.queryForList(
                "SELECT b.*,w.design_no AS order_design,w.product_name" + fromSql
                    + " ORDER BY b.handoff_date,b.batch_id LIMIT ? OFFSET ?", parameters.toArray());
            Map<Long,Totals> totalsByBatch = pageTotals(page);
            for (Map<String,Object> batch : page) {
                long id = longValue(batch.get("batch_id"));
                rows.add(summary(batch, totalsByBatch.getOrDefault(id, EMPTY_TOTALS)));
            }
        }
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("rows", rows);
        result.put("total", total);
        result.put("pageNum", pageNum);
        result.put("pageSize", pageSize);
        result.put("sources", jdbc.queryForList("SELECT DISTINCT source_name FROM mes_coloring_batch "
            + "WHERE source_name<>'' ORDER BY source_name", String.class));
        return result;
    }

    private int pageNumber(String value, int fallback, int max) {
        String requested = c(value);
        if (requested.isEmpty()) return fallback;
        try {
            return (int) Math.min(max, Math.max(1L, Long.parseLong(requested)));
        } catch (NumberFormatException ex) {
            throw bad("页码和每页条数须为整数", 400);
        }
    }

    private String batchStatusFilter(String value) {
        switch (c(value)) {
            case "": return "";
            case "待收料": case "WAIT_RECEIVE": return "WAIT_RECEIVE";
            case "待质检": case "WAIT_INSPECT": return "WAIT_INSPECT";
            case "待报工": case "WAIT_REPORT": return "WAIT_REPORT";
            case "待返工": case "REWORK": return "REWORK";
            case "已完成": case "DONE": return "DONE";
            case "无合格品": case "NO_QUALIFIED": return "NO_QUALIFIED";
            case "已报工（旧流程）": case "WAIT_HANDOFF": return "WAIT_HANDOFF";
            default: throw bad("未知的上色批次进度筛选", 400);
        }
    }

    private Map<Long,Totals> pageTotals(List<Map<String,Object>> batches) {
        if (batches.isEmpty()) return Collections.emptyMap();
        Object[] ids = batches.stream().map(batch -> batch.get("batch_id")).toArray();
        String placeholders = String.join(",", Collections.nCopies(ids.length, "?"));
        List<Map<String,Object>> rows = jdbc.queryForList("SELECT a.batch_id, " + TOTAL_COLUMNS + ACTION_TIME_COLUMNS
            + TIMED_ACTIONS + " WHERE a.batch_id IN (" + placeholders + ") GROUP BY a.batch_id", ids);
        Map<Long,Totals> result = new HashMap<>();
        for (Map<String,Object> row : rows) result.put(longValue(row.get("batch_id")), new Totals(row));
        return result;
    }

    private java.sql.Date filterDate(String value) {
        String date = c(value);
        if (date.isEmpty()) return null;
        try {
            return java.sql.Date.valueOf(java.time.LocalDate.parse(date));
        } catch (java.time.format.DateTimeParseException ex) {
            throw new ServiceException("来料日期格式应为 YYYY-MM-DD", 400);
        }
    }

    public Map<String,Object> detail(long id) {
        access();
        Map<String,Object> batch = batch(id);
        Map<String,Object> result = summary(batch);
        result.put("canOperate", canOperate());
        result.put("processNote", batch.get("process_note"));
        result.put("color", batch.get("color_name"));
        result.put("colorCode", batch.get("color_code"));
        result.put("position", batch.get("color_position"));
        result.put("remark", batch.get("remark"));
        result.put("dueDate", batch.get("due_date"));
        List<Map<String,Object>> actions = jdbc.queryForList(
            "SELECT a.*,u.nick_name AS nick FROM mes_coloring_action a LEFT JOIN sys_user u ON u.user_id=a.actor_user_id "
            + "WHERE a.batch_id=? ORDER BY a.action_id", id);
        Map<Long,List<Map<String,Object>>> defects = defectHistory(id);
        Map<Long,Map<String,Object>> inspections = new LinkedHashMap<>();
        Set<Long> reported = new HashSet<>();
        List<Map<String,Object>> receipts = new ArrayList<>(), reports = new ArrayList<>(), inspectionList = new ArrayList<>();
        for (Map<String,Object> action : actions) {
            String type = val(action, "action_type");
            if ("RECEIVE".equals(type)) receipts.add(actionView(action));
            if ("INSPECT".equals(type) || "REINSPECT".equals(type)) inspections.put(longValue(action.get("action_id")), action);
            if ("REPORT".equals(type)) reported.add(longValue(action.get("related_action_id")));
        }
        for (Map.Entry<Long,Map<String,Object>> entry : inspections.entrySet()) {
            Map<String,Object> view = actionView(entry.getValue());
            view.put("reinspection", "REINSPECT".equals(val(entry.getValue(), "action_type")));
            view.put("defectDetails", defects.getOrDefault(entry.getKey(), Collections.emptyList()));
            view.put("reported", reported.contains(entry.getKey()));
            List<Long> inspectionPhotos = jdbc.queryForList("SELECT photo_id FROM mes_coloring_photo WHERE inspection_action_id=? "
                + "AND removed_at IS NULL ORDER BY photo_id", Long.class, entry.getKey());
            List<String> inspectionPhotoUrls = new ArrayList<>();
            for (Long photo : inspectionPhotos) inspectionPhotoUrls.add("/mes/coloring/photos/" + photo + "/content");
            view.put("photos", inspectionPhotoUrls);
            inspectionList.add(view);
        }
        for (Map<String,Object> action : actions) {
            if (!"REPORT".equals(action.get("action_type"))) continue;
            Map<String,Object> entry = actionView(action);
            Map<String,Object> inspection = inspections.get(longValue(action.get("related_action_id")));
            if (inspection != null) {
                entry.put("rejectedQty", inspection.get("rejected_qty"));
                entry.put("reworkQty", inspection.get("rework_qty"));
                entry.put("reason", inspection.get("reason"));
                entry.put("reinspection", "REINSPECT".equals(inspection.get("action_type")));
                entry.put("defectDetails", defects.getOrDefault(longValue(inspection.get("action_id")), Collections.emptyList()));
            }
            List<Long> photos = jdbc.queryForList("SELECT photo_id FROM mes_coloring_photo WHERE report_action_id=? "
                + "AND removed_at IS NULL ORDER BY photo_id", Long.class, action.get("action_id"));
            List<String> urls = new ArrayList<>();
            for (Long photo : photos) urls.add("/mes/coloring/photos/" + photo + "/content");
            entry.put("photos", urls);
            reports.add(entry);
        }
        List<Map<String,Object>> pending = new ArrayList<>();
        for (Map<String,Object> inspection : inspectionList) {
            if (!Boolean.TRUE.equals(inspection.get("reported"))) pending.add(inspection);
        }
        result.put("receipts", receipts);
        result.put("inspections", inspectionList);
        result.put("reports", reports);
        result.put("pendingInspections", pending);
        result.put("reworkSources", reworkSources(id));
        List<Long> references = jdbc.queryForList("SELECT artwork_id FROM pro_workorder_artwork WHERE workorder_id=? "
            + "AND status='READY' ORDER BY sort_order,artwork_id", Long.class, batch.get("workorder_id"));
        List<String> referenceImages = new ArrayList<>();
        for (Long reference : references) referenceImages.add("/mes/orders/" + batch.get("workorder_id")
            + "/artworks/" + reference + "/content?thumbnail=true");
        result.put("referenceImages", referenceImages);
        return result;
    }

    public Map<String,Object> receive(long id, Map<String,Object> body) {
        requireOperator();
        String operation = normalize(val(body, "operationId"));
        int received = quantity(body.get("receivedQty"), "实收数量");
        String reason = reason(body.get("exceptionReason"));
        Map<String,Object> batch = batch(id);
        int difference = Math.abs(received - n(batch.get("handoff_qty")));
        if (received == 0) throw bad("实收数量必须大于零", 400);
        if (difference > 0 && reason.isEmpty()) throw bad("实收数量与来料数量不一致，请填写原因", 400);
        String fingerprint = OrderFields.hash(Arrays.asList("RECEIVE", id, received, reason));
        return flows.batchTransaction(longValue(batch.get("workorder_id")), ctx -> {
            lockBatch(id);
            Map<String,Object> replay = prior(operation, id, "RECEIVE", fingerprint);
            if (replay != null) return replay;
            if (!"WAIT_RECEIVE".equals(batch(id).get("status"))) throw bad("该批次已经确认收料", 409);
            ctx.receiveColoring(longValue(batch.get("stage_id")), operation);
            long action = insert(id, operation, fingerprint, "RECEIVE", null, received, received,
                received, null, null, null, difference, reason);
            setStatus(id, "WAIT_INSPECT");
            return Collections.singletonMap("id", action);
        });
    }

    public Map<String,Object> inspect(long id, Map<String,Object> body) {
        return inspect(id, body, Collections.emptyList(), false);
    }

    public Map<String,Object> inspect(long id, Map<String,Object> body, List<MultipartFile> uploads) {
        return inspect(id, body, uploads, true);
    }

    private Map<String,Object> inspect(long id, Map<String,Object> body, List<MultipartFile> uploads, boolean requirePhotos) {
        requireOperator();
        String operation = normalize(val(body, "operationId"));
        Long reworkSource = optionalId(body.get("reworkSourceId"));
        Long reworkDefect = optionalId(body.get("reworkDefectId"));
        boolean reinspection = reworkSource != null || reworkDefect != null;
        if (reworkSource != null && reworkDefect != null) throw bad("一次质检只能选择一个返工来源", 400);
        boolean structured = body.containsKey("defectDetails");
        List<Defect> defects = structured ? parseDefects(val(body, "defectDetails")) : Collections.emptyList();
        int passed = quantity(body.get("passedQty"), "合格数量");
        int rejected = structured ? sumDefects(defects, false) : quantity(body.get("rejectedQty"), "不合格数量");
        int rework = structured ? sumDefects(defects, true) : quantity(body.get("reworkQty"), "待返工数量");
        String reason = structured ? "" : reason(body.get("reason"));
        if ((long) passed + rejected == 0) throw bad("本次质检数量必须为有效的正整数", 400);
        if (rework > rejected) throw bad("待返工数量不能超过不合格数量", 400);
        if (!structured && rejected > 0 && reason.isEmpty()) throw bad("请填写不合格原因", 400);
        if (requirePhotos && (uploads == null || uploads.isEmpty())) throw bad("质检至少需要一张照片", 400);
        if (uploads != null && uploads.size() > 10) throw bad("每次最多上传 10 张照片", 400);
        List<StagePhotoService.PreparedPhoto> photos = new ArrayList<>();
        List<List<String>> photoFingerprints = new ArrayList<>();
        if (uploads != null) for (MultipartFile file : uploads) {
            StagePhotoService.PreparedPhoto photo = StagePhotoService.prepare(file);
            photos.add(photo);
            photoFingerprints.add(Arrays.asList(photo.name, photo.sha));
        }
        List<Object> request = new ArrayList<>(Arrays.asList("INSPECT", id, reworkSource, passed, rejected, rework, reason, photoFingerprints));
        if (structured || reworkDefect != null) {
            List<List<Object>> detail = new ArrayList<>();
            for (Defect line : defects) detail.add(Arrays.asList(line.reason, line.rejected, line.rework, line.remark));
            request.add(reworkDefect);
            request.add(detail);
        }
        String fingerprint = OrderFields.hash(request);
        Map<String,Object> batch = batch(id);
        long workorder = longValue(batch.get("workorder_id")), stage = longValue(batch.get("stage_id"));
        return flows.batchTransaction(workorder, ctx -> {
            lockBatch(id);
            Map<String,Object> replay = prior(operation, id, reinspection ? "REINSPECT" : "INSPECT", fingerprint);
            if (replay != null) return replay;
            ctx.requireActiveColoring(stage);
            Totals before = totals(id);
            if (before.confirmed == 0) throw bad("请先确认收料", 409);
            int inspected = passed + rejected;
            long inspection;
            if (!reinspection) {
                if (inspected > before.confirmed - before.inspected)
                    throw bad("本次质检数量超过尚未质检的实收数量", 409);
                inspection = insert(id, operation, fingerprint, "INSPECT", null, inspected,
                    null, null, passed, rejected, rework, null, reason);
                saveDefects(inspection, defects);
            } else {
                Map<String,Object> source = reworkSources(id).stream().filter(row ->
                    reworkDefect == null
                        ? row.get("defectId") == null && longValue(row.get("inspectionId")) == reworkSource
                        : longValue(row.get("defectId")) == reworkDefect
                ).findFirst().orElse(Collections.emptyMap());
                if (inspected > n(source.get("remainingQty"))) throw bad("复检数量超过该原因的待返工数量", 409);
                if (reworkDefect != null && !structured && rework > 0)
                    throw bad("请逐行填写再次返工的原因和数量", 400);
                Long related = longValue(source.get("inspectionId"));
                inspection = insert(id, operation, fingerprint, "REINSPECT", related, inspected,
                    null, null, passed, rejected, rework, null, reason);
                saveDefects(inspection, defects);
                if (reworkDefect != null) jdbc.update("INSERT INTO mes_coloring_rework_source "
                    + "(reinspection_action_id,source_defect_id) VALUES (?,?)", inspection, reworkDefect);
            }
            savePhotos(inspection, photos, false);
            setStatus(id, "WAIT_REPORT");
            return Collections.singletonMap("id", inspection);
        });
    }

    public Map<String,Object> report(long id, String operationId, Map<String,Object> fields, List<MultipartFile> uploads) {
        requireOperator();
        String operation = normalize(operationId);
        if (uploads != null && uploads.size() > 10) throw bad("每次最多上传 10 张照片", 400);
        List<StagePhotoService.PreparedPhoto> photos = new ArrayList<>();
        List<List<String>> photoFingerprints = new ArrayList<>();
        if (uploads != null) for (MultipartFile file : uploads) {
            StagePhotoService.PreparedPhoto photo = StagePhotoService.prepare(file);
            photos.add(photo);
            photoFingerprints.add(Arrays.asList(photo.name, photo.sha));
        }
        Long inspectionId = optionalId(fields.get("inspectionId"));
        if (inspectionId == null) throw bad("请选择要报工的质检记录", 400);
        String fingerprint = OrderFields.hash(Arrays.asList("REPORT", id, inspectionId, photoFingerprints));
        Map<String,Object> batch = batch(id);
        long workorder = longValue(batch.get("workorder_id")), stage = longValue(batch.get("stage_id"));
        return flows.batchTransaction(workorder, ctx -> {
            lockBatch(id);
            Map<String,Object> replay = prior(operation, id, "REPORT", fingerprint);
            if (replay != null) return reportResult(longValue(replay.get("id")), operation, workorder);
            ctx.requireActiveColoring(stage);
            Totals before = totals(id);
            if (before.confirmed == 0) throw bad("请先确认收料", 409);
            List<Integer> inspection = jdbc.queryForList("SELECT passed_qty FROM mes_coloring_action "
                + "WHERE batch_id=? AND action_id=? AND action_type IN ('INSPECT','REINSPECT')", Integer.class, id, inspectionId);
            if (inspection.isEmpty()) throw bad("质检记录不存在", 404);
            if (scalar("SELECT COUNT(*) FROM mes_coloring_action WHERE batch_id=? AND action_type='REPORT' "
                + "AND related_action_id=?", id, inspectionId) > 0) throw bad("该质检已经报工", 409);
            int good = inspection.get(0);
            long report = insert(id, operation, fingerprint, "REPORT", inspectionId, good,
                null, null, good, null, null, null, null);
            if (!photos.isEmpty()) savePhotos(report, photos, true);
            syncInspectionPhotosToStage(id, stage, inspectionId, workorder, operation);
            Totals after = totals(id);
            boolean tallied = after.inspected == after.confirmed && after.rework == 0 && after.pendingReports == 0;
            boolean advanced = tallied && after.qualified > 0;
            if (advanced) ctx.completeColoring(stage, operation, after.qualified);
            setStatus(id, advanced ? "DONE" : tallied ? "NO_QUALIFIED" : after.rework > 0 ? "REWORK" : "WAIT_INSPECT");
            return reportResult(report, operation, workorder);
        });
    }

    private void savePhotos(long action, List<StagePhotoService.PreparedPhoto> photos, boolean reportOwner) {
        List<String> saved = new ArrayList<>();
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int status) {
                if (status == STATUS_ROLLED_BACK) {
                    for (String key : saved) {
                        try { Files.deleteIfExists(files.path(key)); }
                        catch (Exception ex) { org.slf4j.LoggerFactory.getLogger(ColoringWorkService.class).warn("Could not clean up rolled-back coloring photo {}", key, ex); }
                    }
                }
            }
        });
        for (StagePhotoService.PreparedPhoto photo : photos) {
            String key = files.save(UUID.randomUUID().toString(), photo.bytes, photo.mime);
            saved.add(key);
            jdbc.update("INSERT INTO mes_coloring_photo(" + (reportOwner ? "report_action_id" : "inspection_action_id")
                + ",original_name,storage_key,mime_type,sha256,size_bytes,created_by) VALUES (?,?,?,?,?,?,?)",
                action, photo.name, key, photo.mime, photo.sha, photo.bytes.length, SecurityUtils.getUserId());
        }
    }

    private void syncInspectionPhotosToStage(long batchId, long stageId, long inspectionId, long workorderId, String operation) {
        if (stagePhotos == null) return;
        List<Map<String,Object>> rows = jdbc.queryForList("SELECT p.* FROM mes_coloring_photo p "
            + "WHERE p.inspection_action_id=? AND p.removed_at IS NULL ORDER BY p.photo_id", inspectionId);
        if (rows.isEmpty()) return;
        Integer attempt = jdbc.queryForObject("SELECT attempt_no FROM badge_order_stage WHERE stage_id=? AND workorder_id=?",
            Integer.class, stageId, workorderId);
        if (attempt == null) return;
        for (Map<String,Object> row : rows) {
            try {
                byte[] bytes = files.read(val(row, "storage_key"));
                StagePhotoService.PreparedPhoto photo = new StagePhotoService.PreparedPhoto(
                    val(row, "original_name"), bytes, val(row, "mime_type"),
                    com.forgeflow.mes.order.ImageCanonicalizer.canonicalize(bytes));
                String photoOperation = UUID.nameUUIDFromBytes((operation + ":coloring-photo:" + row.get("photo_id"))
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
                String hash = OrderFields.hash(Arrays.asList("COLORING_STAGE_PHOTO", batchId, inspectionId, row.get("photo_id")));
                stagePhotos.saveColoringEvidence(workorderId, stageId, attempt, photoOperation, hash, photo);
            } catch (Exception ex) {
                throw bad("质检照片同步到进度看板失败，请重试报工", 503);
            }
        }
    }

    private Map<String,Object> reportResult(long report, String operation, long order) {
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("id", report);
        result.put("flowAdvanced", scalar("SELECT COUNT(*) FROM badge_order_flow_operation "
            + "WHERE workorder_id=? AND operation_id=? AND action_name='COLORING_REPORT_DONE'", order, operation) > 0);
        return result;
    }

    public Map<String,Object> photo(long photoId) {
        access();
        List<Map<String,Object>> records = jdbc.queryForList("SELECT * FROM mes_coloring_photo WHERE photo_id=? AND removed_at IS NULL", photoId);
        if (records.isEmpty()) throw bad("照片不存在", 404);
        Map<String,Object> row = records.get(0);
        byte[] bytes = files.read(val(row, "storage_key"));
        if (bytes.length != n(row.get("size_bytes")) || !OrderFields.sha(bytes).equals(row.get("sha256")))
            throw bad("上色照片校验失败", 503);
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("bytes", bytes);
        result.put("mimeType", row.get("mime_type"));
        result.put("originalFilename", row.get("original_name"));
        return result;
    }

    private List<Map<String,Object>> reworkSources(long id) {
        List<Map<String,Object>> sources = jdbc.queryForList("SELECT d.defect_id AS defectId,d.inspection_action_id AS inspectionId,d.reason,"
            + "d.rework_qty-COALESCE((SELECT SUM(x.quantity) FROM mes_coloring_rework_source s "
            + "JOIN mes_coloring_action x ON x.action_id=s.reinspection_action_id WHERE s.source_defect_id=d.defect_id),0) AS remainingQty "
            + "FROM mes_coloring_defect d JOIN mes_coloring_action a ON a.action_id=d.inspection_action_id "
            + "WHERE a.batch_id=? AND d.rework_qty>0 HAVING remainingQty>0 ORDER BY a.action_id,d.line_no", id);
        sources.addAll(jdbc.queryForList("SELECT a.action_id AS id,a.action_id AS inspectionId,a.reason,"
            + "a.rework_qty+COALESCE((SELECT SUM(CASE WHEN EXISTS (SELECT 1 FROM mes_coloring_defect d "
            + "WHERE d.inspection_action_id=x.action_id) THEN 0 ELSE x.rework_qty END-x.quantity) "
            + "FROM mes_coloring_action x WHERE x.related_action_id=a.action_id AND x.action_type='REINSPECT'),0) AS remainingQty "
            + "FROM mes_coloring_action a WHERE a.batch_id=? AND a.action_type='INSPECT' AND a.rework_qty>0 "
            + "AND NOT EXISTS (SELECT 1 FROM mes_coloring_defect d WHERE d.inspection_action_id=a.action_id) "
            + "HAVING remainingQty>0 ORDER BY a.action_id", id));
        return sources;
    }

    private Map<Long,List<Map<String,Object>>> defectHistory(long batch) {
        List<Map<String,Object>> rows = jdbc.queryForList("SELECT d.inspection_action_id,d.reason,"
            + "d.rejected_qty AS rejectedQty,d.rework_qty AS reworkQty,d.remark FROM mes_coloring_defect d "
            + "JOIN mes_coloring_action a ON a.action_id=d.inspection_action_id WHERE a.batch_id=? "
            + "ORDER BY d.inspection_action_id,d.line_no", batch);
        Map<Long,List<Map<String,Object>>> result = new LinkedHashMap<>();
        for (Map<String,Object> row : rows) {
            long inspection = longValue(row.remove("inspection_action_id"));
            result.computeIfAbsent(inspection, ignored -> new ArrayList<>()).add(row);
        }
        return result;
    }

    private void saveDefects(long inspection, List<Defect> defects) {
        int lineNo = 0;
        for (Defect line : defects) {
            jdbc.update("INSERT INTO mes_coloring_defect(inspection_action_id,line_no,reason,rejected_qty,rework_qty,remark) "
                + "VALUES (?,?,?,?,?,?)", inspection, ++lineNo, line.reason, line.rejected, line.rework, line.remark);
        }
    }

    private List<Defect> parseDefects(String input) {
        if (input.length() > 130000) throw bad("不合格明细过长", 400);
        try {
            JsonNode rows = JSON.readTree(input);
            if (rows == null || !rows.isArray() || rows.size() > MAX_DEFECT_ROWS)
                throw bad("不合格明细必须为列表且最多 30 行", 400);
            List<Defect> result = new ArrayList<>();
            for (JsonNode row : rows) {
                if (!row.isObject()) throw bad("不合格明细的格式无效", 400);
                String defectReason = defectText(row.path("reason"));
                String remark = defectText(row.path("remark"));
                int rejected = defectQuantity(row.path("rejectedQty"));
                int rework = defectQuantity(row.path("reworkQty"));
                if (defectReason.isEmpty() || rejected == 0 || rework > rejected)
                    throw bad("每行须填写原因和大于零的不合格数量，待返工数量不能超过本行不合格数量", 400);
                result.add(new Defect(defectReason, rejected, rework, remark));
            }
            return result;
        } catch (JsonProcessingException ex) {
            throw bad("不合格明细的格式无效", 400);
        }
    }

    private int defectQuantity(JsonNode value) {
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() < 0)
            throw bad("不合格和待返工数量必须是非负整数", 400);
        return value.intValue();
    }

    private String defectText(JsonNode value) {
        if (value.isMissingNode() || value.isNull()) return "";
        if (!value.isTextual()) throw bad("不合格原因或备注的格式无效", 400);
        return reason(value.textValue());
    }

    private int sumDefects(List<Defect> defects, boolean rework) {
        long total = 0;
        for (Defect line : defects) total += rework ? line.rework : line.rejected;
        if (total > Integer.MAX_VALUE) throw bad("不合格明细的合计数量过大", 400);
        return (int) total;
    }

    private static final class Defect {
        final String reason, remark;
        final int rejected, rework;
        Defect(String reason, int rejected, int rework, String remark) {
            this.reason = reason;
            this.rejected = rejected;
            this.rework = rework;
            this.remark = remark;
        }
    }

    private Totals totals(long id) {
        Map<String,Object> row = jdbc.queryForMap("SELECT " + TOTAL_COLUMNS
            + " FROM mes_coloring_action a WHERE a.batch_id=?", id);
        return new Totals(row);
    }

    private Map<String,Object> summary(Map<String,Object> batch) {
        long id = longValue(batch.get("batch_id"));
        return summary(batch, pageTotals(Collections.singletonList(batch)).getOrDefault(id, EMPTY_TOTALS));
    }

    private Map<String,Object> summary(Map<String,Object> batch, Totals total) {
        long id = longValue(batch.get("batch_id"));
        String savedStatus = val(batch, "status");
        int pending = Math.max(0, total.confirmed - total.inspected);
        String status;
        String todo;
        if ("WAIT_RECEIVE".equals(savedStatus)) { status = "WAIT_RECEIVE"; todo = "待收料"; }
        else if ("DONE".equals(savedStatus)) { status = "DONE"; todo = "已完成"; }
        else if ("NO_QUALIFIED".equals(savedStatus)) { status = "NO_QUALIFIED"; todo = "无合格品"; }
        else if (total.pendingReports > 0) { status = "WAIT_REPORT"; todo = "待报工"; }
        else if (total.rework > 0) { status = "REWORK"; todo = "待返工 " + total.rework + " 件"; }
        else if (pending > 0) { status = "WAIT_INSPECT"; todo = "待质检"; }
        else if ("WAIT_HANDOFF".equals(savedStatus)) { status = "WAIT_HANDOFF"; todo = "已报工（旧流程）"; }
        else { status = "WAIT_INSPECT"; todo = "待质检"; }
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("id", id);
        result.put("workOrderNo", batch.get("order_no"));
        result.put("designNo", first(batch.get("design_no"), batch.get("order_design")));
        result.put("styleName", first(batch.get("style_name"), batch.get("product_name")));
        result.put("batchNo", batch.get("batch_no"));
        result.put("sourceName", batch.get("source_name"));
        result.put("sourceOrderNo", batch.get("source_order_no"));
        result.put("handoffQty", batch.get("handoff_qty"));
        result.put("handoffDate", batch.get("handoff_date"));
        result.put("receivedAt", total.receivedAt);
        result.put("completedAt", "DONE".equals(status) ? total.completedAt : null);
        result.put("receivedQty", total.received);
        result.put("pendingQty", pending);
        result.put("qualifiedQty", total.qualified);
        result.put("rejectedQty", total.rejected);
        result.put("reworkQty", total.rework);
        result.put("todo", todo);
        result.put("status", status);
        result.put("destinationName", batch.get("destination_name"));
        return result;
    }

    private static final class Totals {
        final int received, confirmed, inspected, rework, qualified, pendingReports, rejected;
        final String receivedAt, completedAt;
        Totals(Map<String,Object> row) {
            received = n(row.get("received"));
            confirmed = n(row.get("confirmed"));
            inspected = n(row.get("inspected"));
            rework = n(row.get("rework"));
            qualified = n(row.get("qualified"));
            pendingReports = n(row.get("pending_reports"));
            rejected = n(row.get("rejected"));
            receivedAt = (String) row.get("received_at");
            completedAt = (String) row.get("completed_at");
        }
    }

    private Map<String,Object> actionView(Map<String,Object> row) {
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("id", row.get("action_id"));
        result.put("type", row.get("action_type"));
        result.put("quantity", row.get("quantity"));
        result.put("receivedQty", row.get("received_qty"));
        result.put("passedQty", row.get("passed_qty"));
        result.put("rejectedQty", row.get("rejected_qty"));
        result.put("reworkQty", row.get("rework_qty"));
        result.put("exceptionQty", row.get("exception_qty"));
        result.put("reason", row.get("reason"));
        result.put("operator", first(row.get("nick"), row.get("actor_name")));
        result.put("time", row.get("created_at"));
        return result;
    }

    private long insert(long id, String operation, String fingerprint, String type, Long related, int quantity,
            Integer received, Integer available, Integer passed, Integer rejected, Integer rework, Integer exception, String reason) {
        jdbc.update("INSERT INTO mes_coloring_action(batch_id,operation_id,request_hash,action_type,related_action_id,"
            + "quantity,received_qty,available_qty,passed_qty,rejected_qty,rework_qty,exception_qty,reason,actor_user_id,actor_name) "
            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)", id, operation, fingerprint, type, related, quantity, received,
            available, passed, rejected, rework, exception, reason, SecurityUtils.getUserId(), SecurityUtils.getUsername());
        return jdbc.queryForObject("SELECT action_id FROM mes_coloring_action WHERE operation_id=?", Long.class, operation);
    }

    private Map<String,Object> prior(String operation, long batch, String type, String fingerprint) {
        List<Map<String,Object>> found = jdbc.queryForList("SELECT action_id AS id,batch_id,action_type,request_hash,actor_user_id "
            + "FROM mes_coloring_action WHERE operation_id=?", operation);
        if (found.isEmpty()) return null;
        Map<String,Object> row = found.get(0);
        if (longValue(row.get("actor_user_id")) != SecurityUtils.getUserId()) throw bad("该操作编号属于其他账号", 403);
        if (longValue(row.get("batch_id")) != batch || !type.equals(row.get("action_type")) || !fingerprint.equals(row.get("request_hash")))
            throw bad("操作编号已用于其他请求", 409);
        return Collections.singletonMap("id", row.get("id"));
    }

    private void setStatus(long id, String status) {
        jdbc.update("UPDATE mes_coloring_batch SET status=?,version=version+1 WHERE batch_id=?", status, id);
    }

    private void lockBatch(long id) {
        if (jdbc.queryForList("SELECT batch_id FROM mes_coloring_batch WHERE batch_id=? FOR UPDATE", Long.class, id).isEmpty())
            throw bad("上色批次不存在", 404);
    }

    private Map<String,Object> batch(long id) {
        List<Map<String,Object>> found = jdbc.queryForList("SELECT b.*,w.design_no AS order_design,w.product_name "
            + "FROM mes_coloring_batch b JOIN pro_workorder w ON w.workorder_id=b.workorder_id WHERE b.batch_id=?", id);
        if (found.isEmpty()) throw bad("上色批次不存在", 404);
        return found.get(0);
    }

    private boolean canOperate() {
        return BadgeFlowActionService.canOperateColoring(SecurityUtils.getLoginUser());
    }

    private void requireOperator() {
        if (!canOperate()) throw bad("仅上色作业账号可操作", 403);
    }

    private void access() {
        if (!BadgeFlowActionService.canQueryColoring(SecurityUtils.getLoginUser()))
            throw bad("没有上色进度查看权限", 403);
    }

    private int scalar(String sql, Object... parameters) {
        return jdbc.queryForObject(sql, Integer.class, parameters);
    }

    private static int n(Object value) { return value == null ? 0 : ((Number) value).intValue(); }
    private static long longValue(Object value) { return value == null ? 0 : ((Number) value).longValue(); }

    private int quantity(Object value, String label) {
        if (value == null || c(value.toString()).isEmpty()) return 0;
        try {
            int number = new java.math.BigDecimal(value.toString()).intValueExact();
            if (number < 0) throw bad(label + "必须为非负整数", 400);
            return number;
        } catch (NumberFormatException | ArithmeticException ex) {
            throw bad(label + "必须为非负整数", 400);
        }
    }

    private Long optionalId(Object value) {
        if (value == null || c(value.toString()).isEmpty()) return null;
        try {
            long id = Long.parseLong(value.toString());
            if (id > 0) return id;
        } catch (NumberFormatException ignored) { }
        throw bad("检验编号无效", 400);
    }

    private String reason(Object value) {
        String reason = c(Objects.toString(value, ""));
        if (reason.length() > 1000) throw bad("原因最多填写 1000 字", 400);
        return reason;
    }

    private String normalize(String value) {
        if (!value.matches("[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")) throw bad("操作编号必须是 UUID", 400);
        return value.toLowerCase(Locale.ROOT);
    }

    private String val(Map<String,Object> row, String key) { return Objects.toString(row.get(key), ""); }
    private String c(String value) { return value == null ? "" : value.trim(); }
    private String first(Object preferred, Object fallback) {
        return preferred == null || c(preferred.toString()).isEmpty() ? Objects.toString(fallback, "") : preferred.toString();
    }
    private ServiceException bad(String message, int code) { return new ServiceException(message, code); }
}
