package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.order.StagePhotoService.PreparedPhoto;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import com.forgeflow.mes.printing.PrintingArchiveService;
import com.forgeflow.mes.printing.PrintingReferenceService;
import java.io.IOException;
import java.nio.file.Files;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.multipart.MultipartFile;

@Service
public class PrintingOrderPhotoService {
    private static final String TOP_ORDER = "SELECT UPPER(TRIM(design_no)) FROM pro_workorder w WHERE workorder_id=? AND "
        + com.forgeflow.mes.printing.PartialPrintingMerge.PRINT_ORDER;
    private static final String ORDER_FIELDS = "SELECT workorder_id AS workorderId,UPPER(TRIM(design_no)) AS designNo,"
        + "CAST(serial_no AS CHAR) AS serialNo,workorder_code AS orderNo FROM pro_workorder w WHERE "
        + com.forgeflow.mes.printing.PartialPrintingMerge.PRINT_ORDER + " AND ";
    private static final String PHOTO_FIELDS = "p.photo_id,p.original_name,p.remark,p.created_at,p.operator_name,"
        + "d.production_type,d.design_mode,d.design_count,d.capture_batch_id,d.recognized_designs,d.recognition_status"
        + " FROM mes_print_order_photo p LEFT JOIN mes_print_order_photo_detail d ON d.photo_id=p.photo_id";
    private static final String METADATA = "SELECT " + PHOTO_FIELDS;
    private static final String LINKED = "(p.workorder_id=? OR EXISTS(SELECT 1 FROM mes_print_order_photo_target t"
        + " WHERE t.photo_id=p.photo_id AND t.workorder_id=?))";

    private final JdbcTemplate jdbc;
    private final PrintingArchiveService archive;
    private final PrintingReferenceService reference;
    private final BatchEvidenceStore files;
    private final PrintingPhotoRecognition recognition;
    private final PrintingPhotoBackup backup;
    private final TransactionTemplate transaction;

    public PrintingOrderPhotoService(JdbcTemplate jdbc, PrintingArchiveService archive, BatchEvidenceStore files,
            PlatformTransactionManager manager, PrintingReferenceService reference, PrintingPhotoRecognition recognition,
            PrintingPhotoBackup backup) {
        this.jdbc = jdbc;
        this.archive = archive;
        this.files = files;
        this.reference = reference;
        this.recognition = recognition;
        this.backup = backup;
        this.transaction = new TransactionTemplate(manager);
    }

    public List<Map<String,Object>> list(long workorderId) {
        String design = currentDesign(workorderId, false);
        List<Map<String,Object>> rows = jdbc.queryForList(METADATA + " WHERE " + LINKED + " ORDER BY p.photo_id DESC", workorderId, workorderId);
        if (rows.isEmpty()) requirePrintableOrder(workorderId, design);
        Map<Long, List<Map<String,Object>>> targets = targetOrders(rows);
        List<Map<String,Object>> result = new ArrayList<>(rows.size());
        for (Map<String,Object> row : rows) result.add(present(row, targets.get(number(row.get("photo_id")))));
        return result;
    }

    public void requireWorkflowOrder(long workorderId, boolean lock) {
        requirePrintableOrder(workorderId, currentDesign(workorderId, lock));
    }

    public Map<String,Object> upload(long workorderId, String rawOperation, String requestedDesign, String rawRemark,
                                     MultipartFile file) {
        return upload(workorderId, rawOperation, requestedDesign, rawRemark, file, null);
    }

    Map<String,Object> upload(long workorderId, String rawOperation, String requestedDesign, String rawRemark,
            MultipartFile file, PrintingPhotoMark mark) {
        String operation = PrintingPhotoMark.operation(rawOperation);
        String design = requestedDesign == null ? "" : requestedDesign.trim().toUpperCase(Locale.ROOT);
        String remark = rawRemark == null ? "" : rawRemark.trim();
        if (design.isEmpty() || design.length() > 128 || remark.length() > 500) throw invalid("图号无效或照片备注超过 500 字", 400);
        long actor = SecurityUtils.getUserId();
        String operator = SecurityUtils.getUsername();
        PreparedPhoto photo = StagePhotoService.prepare(file);
        List<Object> request = new ArrayList<>(Arrays.asList(workorderId, design, remark, photo.name, photo.sha));
        if (mark != null) request.addAll(Arrays.asList(mark.productionType, mark.designMode, mark.captureBatchId, mark.targets));
        String hash = OrderFields.hash(request);
        Map<String,Object> existing = replay(actor, operation, hash);
        if (existing != null) return existing;
        PrintingPhotoRecognition.Result analysis = mark != null && "MULTI".equals(mark.designMode)
            ? recognition.analyze(photo.bytes, photo.sha, photo.mime) : null;
        try {
            return transaction.execute(status -> {
                List<Map<String,Object>> confirmed = mark == null ? Collections.emptyList() : lockTargets(workorderId, mark.targets);
                String selectedDesign = mark == null ? currentDesign(workorderId, true) : currentDesign(workorderId, false);
                Map<String,Object> prior = replay(actor,operation,hash);
                if (prior != null) return prior;
                if (!design.equals(selectedDesign)) throw invalid("订单图号已变化，请重新选择正确的流水号", 409);
                requirePrintableOrder(workorderId, selectedDesign);

                Map<String,Object> primary = confirmed.stream().filter(order -> number(order.get("workorderId")) == workorderId)
                    .findFirst().orElse(confirmed.isEmpty() ? Collections.emptyMap() : confirmed.get(0));
                long primaryOrder = mark == null ? workorderId : number(primary.get("workorderId"));
                String primaryDesign = mark == null ? selectedDesign : (String) primary.get("designNo");

                String storageKey = files.save(UUID.randomUUID().toString(),photo.bytes,photo.mime);
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override public void afterCompletion(int outcome) {
                        if (outcome != STATUS_ROLLED_BACK) return;
                        try { Files.deleteIfExists(files.path(storageKey)); }
                        catch (IOException | ServiceException error) {
                            LoggerFactory.getLogger(PrintingOrderPhotoService.class).warn("Could not remove rolled-back printing photo {}",storageKey);
                        }
                    }
                });
                jdbc.update("INSERT INTO mes_print_order_photo(workorder_id,design_no,operation_id,request_hash,original_name,"
                        + "storage_key,mime_type,sha256,size_bytes,created_by,operator_name,remark) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                    primaryOrder,primaryDesign,operation,hash,photo.name,storageKey,photo.mime,photo.sha,photo.bytes.length,actor,operator,remark);
                if (mark != null) {
                    long photoId = jdbc.queryForObject("SELECT photo_id FROM mes_print_order_photo WHERE created_by=? AND operation_id=?",Long.class,actor,operation);
                    saveMark(photoId, workorderId, operation, actor, operator, remark, storageKey, photo, mark, confirmed, analysis);
                }
                return replay(actor, operation, hash);
            });
        } catch (DuplicateKeyException concurrent) {
            Map<String,Object> prior = replay(actor,operation,hash);
            if (prior != null) return prior;
            throw invalid("照片保存结果待确认，请重试原照片", 409);
        }
    }

    public Content content(long workorderId,long photoId) {
        if (photoId < 1) throw invalid("照片不存在", 404);
        currentDesign(workorderId, false);
        List<Map<String,Object>> matched = jdbc.queryForList("SELECT p.storage_key,p.mime_type,p.sha256,p.size_bytes,d.backup_key,d.backup_sha256"
            + " FROM mes_print_order_photo p LEFT JOIN mes_print_order_photo_detail d ON d.photo_id=p.photo_id WHERE " + LINKED
            + " AND p.photo_id=?", workorderId,workorderId,photoId);
        if (matched.isEmpty()) throw invalid("照片不属于该印刷订单", 404);
        Map<String,Object> row = matched.get(0);
        String mime = (String) row.get("mime_type");
        if (!"image/png".equals(mime) && !"image/jpeg".equals(mime)) throw invalid("印刷照片格式无效", 503);
        byte[] bytes;
        try {
            bytes = files.read((String) row.get("storage_key"));
            if (!photoMatches(row, bytes)) throw invalid("印刷照片校验失败", 503);
        } catch (ServiceException ex) {
            if (row.get("backup_key") == null) throw ex;
            bytes = backup.read((String) row.get("backup_key"), (String) row.get("backup_sha256"), mime, (String) row.get("sha256"));
            if (!photoMatches(row, bytes)) throw invalid("印刷照片备份校验失败", 503);
        }
        return new Content(bytes,mime);
    }

    public Map<String,Object> recognize(long workorderId, MultipartFile file) {
        requirePrintableOrder(workorderId, currentDesign(workorderId, false));
        PreparedPhoto photo = StagePhotoService.prepare(file);
        PrintingPhotoRecognition.Result result = recognition.analyze(photo.bytes, photo.sha, photo.mime);
        List<Map<String,Object>> detections = new ArrayList<>();
        for (String design : result.designNos) {
            Map<String,Object> detection = new LinkedHashMap<>();
            detection.put("designNo", design); detection.put("candidates", findDesign(design));
            detections.add(detection);
        }
        Map<String,Object> response = new LinkedHashMap<>();
        response.put("status", result.status);
        response.put("recognizedCount", result.designNos.size());
        response.put("detections", detections);
        return response;
    }

    public List<Map<String,Object>> targets(long workorderId, String search) {
        requirePrintableOrder(workorderId, currentDesign(workorderId, false));
        String value = search == null ? "" : search.trim().toUpperCase(Locale.ROOT);
        if (value.startsWith("#")) value = value.substring(1).trim();
        if (value.isEmpty() || value.length() > 128) throw invalid("请输入准确的图号或流水号", 400);
        if (value.matches("[0-9]{1,19}")) {
            try { return eligibleOrders(jdbc.queryForList(ORDER_FIELDS + "serial_no=?", Long.parseLong(value))); }
            catch (NumberFormatException ex) { throw invalid("流水号无效", 400); }
        }
        return findDesign(value);
    }

    private List<Map<String,Object>> findDesign(String design) {
        return eligibleOrders(jdbc.queryForList(ORDER_FIELDS + "TRIM(design_no)=? ORDER BY serial_no DESC,workorder_id DESC LIMIT 50", design));
    }

    private List<Map<String,Object>> eligibleOrders(List<Map<String,Object>> orders) {
        List<Map<String,Object>> result = new ArrayList<>();
        for (Map<String,Object> order : orders) {
            if (printableOrder(number(order.get("workorderId")), (String) order.get("designNo"))) result.add(order);
        }
        return result;
    }

    private List<Map<String,Object>> lockTargets(long entry, List<Long> selected) {
        Set<Long> ids = new TreeSet<>(selected);
        ids.add(entry);
        Set<String> designs = new HashSet<>();
        List<Map<String,Object>> targets = new ArrayList<>();
        for (long id : ids) {
            List<Map<String,Object>> rows = jdbc.queryForList(ORDER_FIELDS + "workorder_id=? FOR UPDATE", id);
            if (rows.size() != 1) throw invalid("找不到选定的正式订单，请核对流水号", 404);
            if (!selected.contains(id)) continue;
            Map<String,Object> order = rows.get(0);
            String design = (String) order.get("designNo");
            requirePrintableOrder(id, design);
            if (!designs.add(design)) throw invalid("同一张照片内，一个图号请选择一个准确的订单流水号", 400);
            targets.add(order);
        }
        return targets;
    }

    private void saveMark(long photoId, long entry, String operation, long actor, String operator, String remark,
            String storageKey, PreparedPhoto photo, PrintingPhotoMark mark, List<Map<String,Object>> confirmed,
            PrintingPhotoRecognition.Result analysis) {
        String status = analysis == null ? "NOT_RUN" : analysis.status;
        List<String> recognized = analysis == null ? Collections.emptyList() : analysis.designNos;
        Map<String,Object> manifest = new LinkedHashMap<>();
        manifest.put("schemaVersion", 1);
        manifest.put("photoId", photoId); manifest.put("entryWorkorderId", entry); manifest.put("operationId", operation);
        manifest.put("productionType", mark.productionType); manifest.put("designMode", mark.designMode);
        manifest.put("captureBatchId", mark.captureBatchId); manifest.put("designCount", confirmed.size());
        manifest.put("targetOrders", confirmed); manifest.put("recognitionStatus", status); manifest.put("recognizedDesignNos", recognized);
        manifest.put("createdBy", actor); manifest.put("operatorName", operator); manifest.put("createdAt", Instant.now().toString());
        manifest.put("originalName", photo.name); manifest.put("mime", photo.mime); manifest.put("sizeBytes", photo.bytes.length);
        manifest.put("sha256", photo.sha); manifest.put("primaryStorageKey", storageKey); manifest.put("remark", remark);
        PrintingPhotoBackup.Receipt receipt = backup.save(photo.bytes, photo.mime, manifest);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override public void afterCompletion(int outcome) {
                if (outcome != STATUS_ROLLED_BACK) return;
                try { backup.delete(receipt.key); }
                catch (ServiceException error) { LoggerFactory.getLogger(PrintingOrderPhotoService.class).warn("Could not remove uncommitted printing backup {}", receipt.key); }
            }
        });
        jdbc.update("INSERT INTO mes_print_order_photo_detail(photo_id,entry_workorder_id,production_type,design_mode,capture_batch_id,"
                + "design_count,recognition_status,recognized_designs,backup_key,backup_sha256) VALUES (?,?,?,?,?,?,?,?,?,?)",
            photoId,entry,mark.productionType,mark.designMode,mark.captureBatchId,confirmed.size(),status,String.join("\n",recognized),receipt.key,receipt.sha256);
        List<Object[]> links = new ArrayList<>();
        for (Map<String,Object> order : confirmed) {
            links.add(new Object[] {photoId,order.get("workorderId"),order.get("designNo"),order.get("serialNo"),order.get("orderNo")});
        }
        jdbc.batchUpdate("INSERT INTO mes_print_order_photo_target(photo_id,workorder_id,design_no,serial_no,workorder_code) VALUES (?,?,?,?,?)", links);
    }

    private String currentDesign(long workorderId, boolean lock) {
        if (workorderId < 1) throw invalid("印刷订单不存在", 404);
        List<String> designs = jdbc.queryForList(TOP_ORDER + (lock ? " FOR UPDATE" : ""),String.class,workorderId);
        if (designs.isEmpty()) throw invalid("印刷订单不存在", 404);
        return designs.get(0);
    }

    private boolean printableOrder(long workorderId, String design) {
        return design != null && !design.isEmpty() && (archive.hasConfirmedAssignment(workorderId)
            || reference.containsDispatchDesign(design) || archive.containsDesign(design));
    }

    private void requirePrintableOrder(long workorderId, String design) {
        if (!printableOrder(workorderId, design)) throw invalid("该订单暂未匹配印刷派送或网版", 404);
    }

    private Map<String,Object> replay(long actor,String operation,String hash) {
        List<Map<String,Object>> rows = jdbc.queryForList("SELECT p.request_hash," + PHOTO_FIELDS
            + " WHERE p.created_by=? AND p.operation_id=?",actor,operation);
        if (rows.isEmpty()) return null;
        Map<String,Object> row = rows.get(0);
        if (!hash.equals(row.get("request_hash"))) throw invalid("操作编号已用于另一张照片或订单", 409);
        return saved(row);
    }

    private Map<String,Object> saved(Map<String,Object> row) {
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("photoSaved", true);
        result.put("progressApplied", false);
        result.put("photo", present(row, targetOrders(Collections.singletonList(row)).get(number(row.get("photo_id")))));
        return result;
    }

    private Map<Long, List<Map<String,Object>>> targetOrders(List<Map<String,Object>> photos) {
        List<Long> ids = new ArrayList<>();
        for (Map<String,Object> photo : photos) if (photo.get("production_type") != null) ids.add(number(photo.get("photo_id")));
        Map<Long, List<Map<String,Object>>> result = new HashMap<>();
        for (int start = 0; start < ids.size(); start += 300) {
            List<Long> batch = ids.subList(start, Math.min(start+300, ids.size()));
            String marks = String.join(",", Collections.nCopies(batch.size(), "?"));
            List<Map<String,Object>> linked = jdbc.queryForList("SELECT photo_id,workorder_id AS workorderId,design_no AS designNo,"
                + "serial_no AS serialNo,workorder_code AS orderNo FROM mes_print_order_photo_target WHERE photo_id IN (" + marks
                + ") ORDER BY photo_id,design_no", batch.toArray());
            for (Map<String,Object> row : linked) {
                long id = number(row.remove("photo_id"));
                result.computeIfAbsent(id, key -> new ArrayList<>()).add(row);
            }
        }
        return result;
    }

    private static Map<String,Object> present(Map<String,Object> row, List<Map<String,Object>> targets) {
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("id", row.get("photo_id"));
        result.put("originalName", row.get("original_name"));
        result.put("remark", row.get("remark"));
        result.put("createdAt", row.get("created_at"));
        result.put("operatorName", row.get("operator_name"));
        if (row.get("production_type") != null) {
            String stored = (String) row.get("recognized_designs");
            List<String> recognized = stored == null || stored.isEmpty() ? Collections.emptyList() : Arrays.asList(stored.split("\n"));
            result.put("productionType", row.get("production_type")); result.put("designMode", row.get("design_mode"));
            result.put("designCount", row.get("design_count")); result.put("captureBatchId", row.get("capture_batch_id"));
            result.put("recognitionStatus", row.get("recognition_status")); result.put("recognizedCount", recognized.size());
            result.put("recognizedDesignNos", recognized); result.put("targetOrders", targets == null ? Collections.emptyList() : targets);
            result.put("backupStatus", "VERIFIED");
        }
        return result;
    }

    private static boolean photoMatches(Map<String,Object> row, byte[] bytes) {
        return bytes.length == number(row.get("size_bytes")) && OrderFields.sha(bytes).equals(row.get("sha256"));
    }

    private static long number(Object value) { return ((Number) value).longValue(); }

    private static ServiceException invalid(String message,int code) {
        return new ServiceException(message,code);
    }

    static final class Content {
        final byte[] bytes;
        final String mime;
        Content(byte[] bytes,String mime) { this.bytes = bytes; this.mime = mime; }
    }
}
