package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.slf4j.LoggerFactory;
import org.springframework.web.multipart.MultipartFile;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.nio.file.Files;
import java.util.*;

/** Private current-attempt photographs. Recording evidence never reports or advances production. */
@Service
public class StagePhotoService {
    private static final List<String> MOULD_GALLERY_SLOTS = Arrays.asList("upper", "lower", "front", "back");
    private static final String PHOTO_NOT_REMOVED = " AND NOT EXISTS (SELECT 1 FROM badge_order_stage_photo_removal d WHERE d.photo_id=p.photo_id)";
    // These predicates apply to stage photo rows aliased as p.
    private static final String STAGE_PHOTO_NOT_REPLACED = " AND NOT EXISTS (SELECT 1 FROM badge_order_stage_photo r "
        + "WHERE r.workorder_id=p.workorder_id AND r.stage_id=p.stage_id AND r.attempt_no=p.attempt_no "
        + "AND r.photo_id>p.photo_id AND ((r.mould_slot=p.mould_slot AND p.mould_slot NOT IN ('"
        + String.join("','", MOULD_GALLERY_SLOTS) + "')) OR "
        + "(r.mould_slot IS NULL AND p.mould_slot IS NULL AND r.replacement=1)))";
    static final String VISIBLE_STAGE_PHOTO = PHOTO_NOT_REMOVED + STAGE_PHOTO_NOT_REPLACED;
    private static final String VISIBLE_LEGACY_PHOTO = " AND NOT EXISTS (SELECT 1 FROM badge_order_stage_photo r "
        + "WHERE r.workorder_id=p.workorder_id AND r.stage_id=p.stage_id AND r.attempt_no=p.attempt_no "
        + "AND r.mould_slot IS NULL AND r.replacement=1)";
    private static final String STAMPING_PHOTO = "SELECT p.*, b.batch_no FROM badge_order_stage_photo p"
        + " JOIN mes_stamping_inspection_photo b ON b.photo_id=p.photo_id"
        + " WHERE p.workorder_id=? AND p.stage_id=? AND p.attempt_no=?";
    private static final String COATING_PROOF_PHOTO = "SELECT p.* FROM badge_order_stage_photo p"
        + " JOIN mes_coat_proof_photo b ON b.photo_id=p.photo_id JOIN mes_coat_event e ON e.event_id=b.event_id"
        + " JOIN mes_plating_return_line r ON r.return_line_id=e.return_line_id"
        + " JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=r.dispatch_line_id"
        + " WHERE e.return_line_id=? AND e.event_type IN ('COAT_PROOF','PLATING_PHOTO') AND p.workorder_id=l.workorder_id"
        + " AND p.stage_id=l.stage_id AND p.attempt_no=l.stage_attempt_no";
    private static final String COATING_GALLERY_LINK = " LEFT JOIN mes_coat_proof_photo proof_photo ON proof_photo.photo_id=p.photo_id"
        + " LEFT JOIN mes_coat_event proof_event ON proof_event.event_id=proof_photo.event_id AND proof_event.event_type IN ('COAT_PROOF','PLATING_PHOTO')"
        + " LEFT JOIN mes_plating_return_line proof_lot ON proof_lot.return_line_id=proof_event.return_line_id"
        + " LEFT JOIN mes_plating_dispatch_line proof_line ON proof_line.dispatch_line_id=proof_lot.dispatch_line_id"
        + " AND proof_line.workorder_id=p.workorder_id AND proof_line.stage_id=p.stage_id AND proof_line.stage_attempt_no=p.attempt_no";
    private static final String COATING_GALLERY_BOUND = "proof_line.dispatch_line_id IS NOT NULL";
    private final JdbcTemplate jdbc;
    private final OrderAccess access;
    private final BatchEvidenceStore files;
    private final TransactionTemplate transaction;
    public StagePhotoService(JdbcTemplate jdbc,OrderAccess access,BatchEvidenceStore files,PlatformTransactionManager manager){
        this.jdbc=jdbc;this.access=access;this.files=files;this.transaction=new TransactionTemplate(manager);
    }
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Map<String,Object>> list(Long orderId){
        read(orderId);
        List<Map<String,Object>> result=new ArrayList<>();
        List<Map<String,Object>> stagePhotos = jdbc.queryForList(
            "SELECT p.*,IF("+COATING_GALLERY_BOUND+",1,0) AS coating_proof FROM badge_order_stage_photo p JOIN badge_order_stage s"
            + " ON s.stage_id=p.stage_id AND s.workorder_id=p.workorder_id" + COATING_GALLERY_LINK
            + " WHERE p.workorder_id=?" + PHOTO_NOT_REMOVED + " AND (" + COATING_GALLERY_BOUND
            + " OR (s.attempt_no=p.attempt_no" + STAGE_PHOTO_NOT_REPLACED + ")) ORDER BY p.created_at,p.photo_id", orderId);
        for (Map<String,Object> row : stagePhotos) result.add(present(row,false));
        List<Map<String,Object>> legacyPhotos = jdbc.queryForList(
            "SELECT p.* FROM badge_stage_evidence p JOIN badge_order_stage s "
            + "ON s.stage_id=p.stage_id AND s.workorder_id=p.workorder_id AND s.attempt_no=p.attempt_no "
            + "WHERE p.workorder_id=?" + VISIBLE_LEGACY_PHOTO + " ORDER BY p.created_at,p.evidence_id", orderId);
        for (Map<String,Object> row : legacyPhotos) result.add(present(row,true));
        return result;
    }

    public String mouldPhotoRevision(long orderId, long stageId, int attemptNo) {
        Map<String, Object> ids = jdbc.queryForMap(
            "SELECT (SELECT COALESCE(MAX(photo_id),0) FROM badge_order_stage_photo "
            + "WHERE workorder_id=? AND stage_id=? AND attempt_no=? AND mould_slot IS NULL) AS photoId, "
            + "(SELECT COALESCE(MAX(evidence_id),0) FROM badge_stage_evidence "
            + "WHERE workorder_id=? AND stage_id=? AND attempt_no=?) AS evidenceId",
            orderId, stageId, attemptNo, orderId, stageId, attemptNo);
        return number(ids.get("photoId")) + ":" + number(ids.get("evidenceId"));
    }

    List<Map<String,Object>> mouldPhotos(long orderId, long stageId, int attempt) {
        String scope = " WHERE p.workorder_id=? AND p.stage_id=? AND p.attempt_no=?";
        List<Map<String,Object>> result = new ArrayList<>();
        jdbc.queryForList("SELECT p.* FROM badge_order_stage_photo p" + scope + VISIBLE_STAGE_PHOTO
            + " ORDER BY p.photo_id", orderId, stageId, attempt)
            .forEach(row -> result.add(mouldPhoto(row, false)));
        jdbc.queryForList("SELECT p.* FROM badge_stage_evidence p" + scope + VISIBLE_LEGACY_PHOTO
            + " ORDER BY p.evidence_id", orderId, stageId, attempt)
            .forEach(row -> result.add(mouldPhoto(row, true)));
        return result;
    }

    static boolean mouldGallerySlot(String slot) {
        return MOULD_GALLERY_SLOTS.contains(slot);
    }

    boolean hasMouldSlotPhoto(long orderId, long stageId, int attempt) {
        return jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM badge_order_stage_photo p "
            + "WHERE p.workorder_id=? AND p.stage_id=? AND p.attempt_no=? AND p.mould_slot IS NOT NULL"
            + VISIBLE_STAGE_PHOTO + ")",
            Boolean.class, orderId, stageId, attempt);
    }

    long currentMouldSlotPhotoId(long orderId, long stageId, int attempt, String slot) {
        long rawId = jdbc.queryForObject("SELECT COALESCE(MAX(photo_id),0) FROM badge_order_stage_photo "
            + "WHERE workorder_id=? AND stage_id=? AND attempt_no=? AND mould_slot=?",
            Long.class, orderId, stageId, attempt, slot);
        return rawId == 0 ? 0 : publicPhotoId(rawId, false);
    }

    Map<String,Object> replayMouldSlotPhoto(String operation, String hash) {
        return replay(operation, hash);
    }

    /** Records a removal after the current mould stage has been verified and locked. */
    boolean removeMouldGalleryPhoto(long orderId, long stageId, int attempt, long publicPhotoId, String operation, String hash) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("A flow transaction is required");
        if (publicPhotoId < 2 || publicPhotoId % 2 != 0) throw bad("只能删除陈列区内的照片", 404);
        long id = publicPhotoId / 2;
        List<Map<String,Object>> bound = jdbc.queryForList("SELECT mould_slot FROM badge_order_stage_photo "
            + "WHERE photo_id=? AND workorder_id=? AND stage_id=? AND attempt_no=? FOR UPDATE", id, orderId, stageId, attempt);
        if (bound.size() != 1 || !mouldGallerySlot((String)bound.get(0).get("mould_slot"))) {
            throw bad("照片不属于该订单当前轮次的陈列区", 404);
        }

        Long actor = SecurityUtils.getUserId();
        List<Map<String,Object>> previous = jdbc.queryForList("SELECT photo_id,request_hash,removed_by "
            + "FROM badge_order_stage_photo_removal WHERE operation_id=?", operation);
        if (!previous.isEmpty()) {
            Map<String,Object> row = previous.get(0);
            if (number(row.get("removed_by")) != actor) throw bad("该删除请求不属于当前账号", 403);
            if (number(row.get("photo_id")) != id || !hash.equals(row.get("request_hash"))) {
                throw bad("请求编号已绑定另一张照片", 409);
            }
            return true;
        }
        if (Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM badge_order_stage_photo_removal WHERE photo_id=?)", Boolean.class, id))) {
            throw bad("照片已删除，请刷新后查看", 409);
        }
        jdbc.update("INSERT INTO badge_order_stage_photo_removal(photo_id,operation_id,request_hash,removed_by) VALUES (?,?,?,?)",
            id, operation, hash, actor);
        return false;
    }
    public Map<String,Object> upload(Long orderId,Long stageId,Integer attemptNo,String operationId,Long expectedVersion,MultipartFile file){
        read(orderId);access.permission("mes:order:artwork:upload");
        if(stageId==null||stageId<1||attemptNo==null||attemptNo<1||expectedVersion!=null&&expectedVersion<0)throw bad("工序、轮次或预期版本无效",400);
        String operation=BadgeOrderFlowService.normalizeOperation(operationId);
        PreparedPhoto photo = prepare(file);
        String name=photo.name,sha=photo.sha;
        Map<String,Object> binding=new TreeMap<>();binding.put("workorderId",orderId);binding.put("stageId",stageId);binding.put("attemptNo",attemptNo);binding.put("expectedVersion",expectedVersion);binding.put("originalFilename",name);binding.put("sha256",sha);
        String hash=OrderFields.hash(binding);
        Map<String,Object> replay=replay(operation,hash);if(replay!=null)return replay;
        try{return transaction.execute(status->{
            List<Map<String,Object>> flows=jdbc.queryForList("SELECT flow_id,version,current_stage_id,template_version,flow_status FROM badge_order_flow WHERE workorder_id=? FOR UPDATE",orderId);
            if(flows.size()!=1)throw bad("订单尚无生产流转，请先核对；上传照片不会自动启用流转",409);
            if("explicit-v1".equals(flows.get(0).get("template_version")) &&
                (expectedVersion==null || !"ACTIVE".equals(flows.get(0).get("flow_status")) ||
                 !stageId.equals(flows.get(0).get("current_stage_id"))))
                throw bad("请在当前有效工序及版本上传，撤销、暂停或旧轮次不能添加工序照片",409);
            Map<String,Object> prior=replay(operation,hash);if(prior!=null)return prior;
            if(expectedVersion!=null&&number(flows.get(0).get("version"))!=expectedVersion)throw bad("订单版本已变化，请重新核对工序；不会自动更新绑定版本",409);
            List<Map<String,Object>> stages=jdbc.queryForList("SELECT stage_id,attempt_no,workshop_id FROM badge_order_stage"
                + " WHERE stage_id=? AND workorder_id=? AND flow_id=? AND seq_no>0 AND workshop_code_snapshot<>'FORGEFLOW-N018' FOR UPDATE",
                stageId,orderId,flows.get(0).get("flow_id"));
            if(stages.size()!=1||number(stages.get(0).get("attempt_no"))!=attemptNo)throw bad("工序或返工轮次已变化，请核对原照片归属",409);
            if(!access.has("badge:progress:report:any")&&jdbc.queryForObject("SELECT COUNT(*) FROM badge_user_department WHERE user_id=? AND workshop_id=?",Integer.class,SecurityUtils.getUserId(),stages.get(0).get("workshop_id"))==0)throw bad("仅所属生产部门或具有跨部门报工权限的员工可上传本工序照片",403);
            String storageId=UUID.nameUUIDFromBytes(("stage-photo:"+SecurityUtils.getUserId()+":"+operation+":"+hash).getBytes(StandardCharsets.UTF_8)).toString();
            insert(orderId, stageId, attemptNo, operation, hash, photo, files.save(storageId, photo.bytes, photo.mime), false, null);
            return present(jdbc.queryForMap("SELECT * FROM badge_order_stage_photo WHERE operation_id=?",operation),false);
        });}catch(DuplicateKeyException concurrent){Map<String,Object> known=replay(operation,hash);if(known!=null)return known;throw bad("照片请求结果尚未确认，请使用原请求编号重试",409);}
    }
    public static PreparedPhoto prepare(MultipartFile file) {
        if(file==null||file.isEmpty()||file.getSize()>10L*1024*1024)throw bad("请选择10MB以内的PNG/JPEG图片",400);
        String name=file.getOriginalFilename();
        if(name==null||name.isEmpty()||name.length()>255||name.contains("/")||name.contains("\\")||name.chars().anyMatch(c->c<32))throw bad("图片原文件名无效",400);
        byte[] bytes;
        try { bytes=file.getBytes(); } catch(IOException ex) { throw bad("图片读取失败，请保留原文件重试",400); }
        ImageCanonicalizer.ImageData image=ImageCanonicalizer.canonicalize(bytes);
        return new PreparedPhoto(name, bytes, (bytes[0]&255)==0x89?"image/png":"image/jpeg", image);
    }

    void saveMouldReport(long orderId, long stageId, int attempt, String operation, String hash, PreparedPhoto photo) {
        saveMouldAttachment(orderId, stageId, attempt, operation, hash, photo, false);
    }

    /** Stores a coloring inspection photo in the current stage gallery when report confirmation completes the stage. */
    public void saveColoringEvidence(long orderId, long stageId, int attempt, String operation, String hash, PreparedPhoto photo) {
        saveMouldAttachment(orderId, stageId, attempt, operation, hash, photo, false, null, "上色质检照片");
    }

    void saveCoatingProofPhoto(long eventId, long lotId, long orderId, long stageId, int attempt, String operation,
                               PreparedPhoto photo) {
        String hash = OrderFields.hash(java.util.Arrays.asList(eventId, lotId, orderId, stageId, attempt, photo.name, photo.sha));
        saveMouldAttachment(orderId, stageId, attempt, operation, hash, photo, false, null, "镀层放行凭证 · 实回批次 R-" + lotId);
        Long id = jdbc.queryForObject("SELECT photo_id FROM badge_order_stage_photo WHERE operation_id=?", Long.class, operation);
        jdbc.update("INSERT INTO mes_coat_proof_photo(event_id,photo_id) VALUES (?,?)", eventId, id);
    }

    List<Map<String,Object>> coatingProofPhotos(long lotId) {
        List<Map<String,Object>> result = new ArrayList<>();
        for (Map<String,Object> row : jdbc.queryForList(COATING_PROOF_PHOTO + PHOTO_NOT_REMOVED + " ORDER BY p.photo_id", lotId)) {
            String photoId = String.valueOf(publicPhotoId(number(row.get("photo_id")), false));
            Map<String,Object> item = new LinkedHashMap<>();
            item.put("photoId", photoId);
            item.put("contentUrl", "/mes/coating/lots/" + lotId + "/proof-photos/" + photoId + "/content");
            item.put("originalName", row.get("original_name"));
            item.put("mimeType", row.get("mime_type"));
            item.put("stageId", row.get("stage_id"));
            item.put("attemptNo", row.get("attempt_no"));
            result.add(item);
        }
        return result;
    }

    Map<String,Object> coatingProofPhotoContent(long lotId, long photoId) {
        if (photoId < 2 || photoId % 2 != 0) throw bad("镀层凭证照片不存在", 404);
        List<Map<String,Object>> rows = jdbc.queryForList(COATING_PROOF_PHOTO + " AND p.photo_id=?" + PHOTO_NOT_REMOVED,
            lotId, photoId / 2);
        if (rows.size() != 1) throw bad("镀层凭证照片不存在或不属于本回厂批次", 404);
        return readContent(rows.get(0));
    }

    Map<String,Object> saveStampingInspectionPhoto(long orderId, long stageId, int attempt, String batchNo,
                                                   String operation, String hash, PreparedPhoto photo) {
        saveMouldAttachment(orderId, stageId, attempt, operation, hash, photo, false, null,
            "冲压品检现场照片 · 批次 " + batchNo);
        Map<String,Object> row = jdbc.queryForMap("SELECT * FROM badge_order_stage_photo WHERE operation_id=?", operation);
        jdbc.update("INSERT INTO mes_stamping_inspection_photo(photo_id,batch_no) VALUES (?,?)", row.get("photo_id"), batchNo);
        row.put("batch_no", batchNo);
        return stampingPhoto(row);
    }

    Map<String,Object> replayStampingInspectionPhoto(String operation, String hash) {
        Map<String,Object> row = replayRow(operation, hash);
        if (row == null) return null;
        row.put("batch_no", jdbc.queryForObject("SELECT batch_no FROM mes_stamping_inspection_photo WHERE photo_id=?",
            String.class, row.get("photo_id")));
        Map<String,Object> result = stampingPhoto(row);
        result.put("replayed", true);
        return result;
    }

    List<Map<String,Object>> stampingInspectionPhotos(long orderId, long stageId, int attempt, String batchNo) {
        List<Map<String,Object>> result = new ArrayList<>();
        for (Map<String,Object> row : stampingPhotoRows(orderId, stageId, attempt, batchNo)) {
            result.add(stampingPhoto(row));
        }
        return result;
    }

    boolean hasReadableStampingInspectionPhoto(long orderId, long stageId, int attempt, String batchNo) {
        for (Map<String,Object> row : stampingPhotoRows(orderId, stageId, attempt, batchNo)) {
            try {
                readContent(row);
                return true;
            } catch (ServiceException unavailable) {
                // A missing or damaged file cannot satisfy review; try other photos for this batch.
            }
        }
        return false;
    }

    Map<String,Object> stampingInspectionPhotoContent(long orderId, long stageId, int attempt, long photoId) {
        if (photoId < 2 || photoId % 2 != 0) throw bad("冲压品检照片不存在", 404);
        List<Map<String,Object>> rows = jdbc.queryForList(STAMPING_PHOTO + " AND p.photo_id=?" + VISIBLE_STAGE_PHOTO,
            orderId, stageId, attempt, photoId / 2);
        if (rows.size() != 1) throw bad("冲压品检照片不存在或已不属于当前轮次", 404);
        return readContent(rows.get(0));
    }

    private List<Map<String,Object>> stampingPhotoRows(long orderId, long stageId, int attempt, String batchNo) {
        String order = " ORDER BY p.photo_id";
        if (batchNo == null) {
            return jdbc.queryForList(STAMPING_PHOTO + VISIBLE_STAGE_PHOTO + order, orderId, stageId, attempt);
        }
        return jdbc.queryForList(STAMPING_PHOTO + " AND b.batch_no=?" + VISIBLE_STAGE_PHOTO + order,
            orderId, stageId, attempt, batchNo);
    }

    private Map<String,Object> stampingPhoto(Map<String,Object> row) {
        String id = String.valueOf(publicPhotoId(number(row.get("photo_id")), false));
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("photoId", id);
        result.put("batchNo", row.get("batch_no"));
        result.put("attemptNo", row.get("attempt_no"));
        result.put("mimeType", row.get("mime_type"));
        result.put("createdBy", row.get("created_by"));
        result.put("contentUrl", "/mes/stamping/orders/" + row.get("workorder_id") + "/inspection-photos/" + id);
        return result;
    }

    /** Called from the locked flow transaction after intake has been authorized. */
    void saveMouldAttachment(long orderId, long stageId, int attempt, String operation, String hash,
                            PreparedPhoto photo, boolean replacement) {
        saveMouldAttachment(orderId, stageId, attempt, operation, hash, photo, replacement, null);
    }

    void saveMouldAttachment(long orderId, long stageId, int attempt, String operation, String hash,
                            PreparedPhoto photo, boolean replacement, String slot) {
        saveMouldAttachment(orderId, stageId, attempt, operation, hash, photo, replacement, slot, "");
    }

    private String storeAttachment(long orderId, long stageId, int attempt, String operation, String hash,
                                   PreparedPhoto photo, boolean replacement, String slot, String remark) {
        if (!TransactionSynchronizationManager.isActualTransactionActive()) throw new IllegalStateException("A flow transaction is required");
        String key = files.save(UUID.randomUUID().toString(), photo.bytes, photo.mime);
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
                if (status != STATUS_ROLLED_BACK) return;
                try { Files.deleteIfExists(files.path(key)); }
                catch (IOException | ServiceException exception) {
                    LoggerFactory.getLogger(StagePhotoService.class).warn("Could not clean up uncommitted stage evidence {}", key);
                }
            }
        });
        insert(orderId, stageId, attempt, operation, hash, photo, key, replacement, slot, remark);
        return key;
    }

    void saveMouldAttachment(long orderId, long stageId, int attempt, String operation, String hash,
                             PreparedPhoto photo, boolean replacement, String slot, String remark) {
        storeAttachment(orderId,stageId,attempt,operation,hash,photo,replacement,slot,remark);
    }

    String savePlatingInspectionPhoto(long eventId, long lotId, long orderId, long stageId, int attempt,
                                       String operation, PreparedPhoto photo) {
        String hash = OrderFields.hash(java.util.Arrays.asList(eventId, lotId, orderId, stageId, attempt, photo.name, photo.sha));
        String key = storeAttachment(orderId,stageId,attempt,operation,hash,photo,false,null,"电镀质检凭证 · 实回批次 R-" + lotId);
        Long id = jdbc.queryForObject("SELECT photo_id FROM badge_order_stage_photo WHERE operation_id=?",Long.class,operation);
        jdbc.update("INSERT INTO mes_coat_proof_photo(event_id,photo_id) VALUES (?,?)", eventId, id);
        return key;
    }

    void requirePlatingInspectionPhoto(long lotId) {
        List<String> keys = jdbc.queryForList("SELECT storage_key FROM (" + COATING_PROOF_PHOTO + PHOTO_NOT_REMOVED
            + ") proof ORDER BY photo_id DESC LIMIT 1",String.class,lotId);
        if (keys.isEmpty()) throw bad("请先拍照上传本批镀层凭证",409);
        if (!Files.isRegularFile(files.path(keys.get(0)))) throw bad("本批镀层凭证文件缺失，请重新上传",409);
    }

    private void insert(long orderId, long stageId, int attempt, String operation, String hash,
                        PreparedPhoto photo, String key, boolean replacement, String slot) {
        insert(orderId, stageId, attempt, operation, hash, photo, key, replacement, slot, "");
    }

    private void insert(long orderId, long stageId, int attempt, String operation, String hash,
                        PreparedPhoto photo, String key, boolean replacement, String slot, String remark) {
        jdbc.update("INSERT INTO badge_order_stage_photo(workorder_id,stage_id,attempt_no,operation_id,request_hash,"
            + "original_name,storage_key,mime_type,sha256,size_bytes,width_px,height_px,created_by,replacement,mould_slot,remark) "
            + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
            orderId,stageId,attempt,operation,hash,photo.name,key,photo.mime,photo.sha,photo.bytes.length,
            photo.image.width,photo.image.height,SecurityUtils.getUserId(),replacement ? 1 : 0,slot,remark);
    }

    public static final class PreparedPhoto {
        public final String name, mime, sha;
        public final byte[] bytes;
        public final ImageCanonicalizer.ImageData image;
        public PreparedPhoto(String name, byte[] bytes, String mime, ImageCanonicalizer.ImageData image) {
            this.name=name;
            this.bytes=bytes;
            this.mime=mime;
            this.sha=OrderFields.sha(bytes);
            this.image=image;
        }
    }
    private Map<String,Object> replay(String operation,String hash){
        Map<String,Object> row=replayRow(operation,hash);if(row==null)return null;
        Map<String,Object> result=present(row,false);result.put("replayed",true);return result;
    }
    private Map<String,Object> replayRow(String operation,String hash){
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT * FROM badge_order_stage_photo WHERE operation_id=?",operation);if(rows.isEmpty())return null;
        Map<String,Object> row=rows.get(0);
        if(number(row.get("created_by"))!=SecurityUtils.getUserId())throw bad("该照片上传请求不属于当前账号",403);
        if(!hash.equals(row.get("request_hash")))throw bad("请求编号已绑定另一图片、订单、工序、轮次或版本",409);
        return row;
    }
    public Map<String,Object> content(Long orderId,Long publicPhotoId){
        read(orderId);if(publicPhotoId==null||publicPhotoId<1)throw bad("照片编号无效",400);
        boolean legacy=publicPhotoId%2==1;long id=legacy?publicPhotoId/2+1:publicPhotoId/2;
        String table=legacy?"badge_stage_evidence":"badge_order_stage_photo",column=legacy?"evidence_id":"photo_id";
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT p.* FROM "+table+" p JOIN badge_order_stage s ON s.stage_id=p.stage_id AND s.workorder_id=p.workorder_id"
            + (legacy ? "" : COATING_GALLERY_LINK) + " WHERE p."+column+"=? AND p.workorder_id=? AND (s.attempt_no=p.attempt_no"
            + (legacy ? "" : " OR " + COATING_GALLERY_BOUND) + ")"
            + (legacy ? "" : PHOTO_NOT_REMOVED),id,orderId);
        if(rows.size()!=1)throw bad("照片不存在或已不属于工序当前轮次",404);
        return readContent(rows.get(0));
    }

    Map<String,Object> mouldPhotoContent(long orderId, long stageId, int attempt, long publicPhotoId) {
        if (publicPhotoId < 1) throw bad("照片编号无效", 400);
        boolean legacy = publicPhotoId % 2 == 1;
        long id = legacy ? publicPhotoId / 2 + 1 : publicPhotoId / 2;
        String table = legacy ? "badge_stage_evidence" : "badge_order_stage_photo";
        String column = legacy ? "evidence_id" : "photo_id";
        List<Map<String,Object>> rows = jdbc.queryForList("SELECT p.* FROM " + table + " p WHERE p." + column
            + "=? AND p.workorder_id=? AND p.stage_id=? AND p.attempt_no=?"
            + (legacy ? VISIBLE_LEGACY_PHOTO : VISIBLE_STAGE_PHOTO), id, orderId, stageId, attempt);
        if (rows.size() != 1) throw bad("照片已变化，请刷新后查看", 404);
        return readContent(rows.get(0));
    }

    private Map<String,Object> readContent(Map<String,Object> row) {
        byte[] bytes=files.read(String.valueOf(row.get("storage_key")));
        if(bytes.length!=number(row.get("size_bytes"))||!OrderFields.sha(bytes).equals(row.get("sha256")))throw bad("工序照片校验失败，请核对原始证据",503);
        String mime=String.valueOf(row.get("mime_type"));if(!"image/png".equals(mime)&&!"image/jpeg".equals(mime))throw bad("工序照片格式无效",503);
        Map<String,Object> result=new LinkedHashMap<>();result.put("bytes",bytes);result.put("mimeType",mime);result.put("originalFilename",row.get("original_name"));return result;
    }

    private Map<String,Object> mouldPhoto(Map<String,Object> row, boolean legacy) {
        long rawId = number(row.get(legacy ? "evidence_id" : "photo_id"));
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("photoId", String.valueOf(publicPhotoId(rawId, legacy)));
        result.put("slot", legacy ? null : row.get("mould_slot"));
        result.put("originalName", row.get("original_name"));
        result.put("createdAt", row.get("created_at"));
        result.put("mimeType", row.get("mime_type"));
        result.put("remark", legacy ? null : row.get("remark"));
        return result;
    }

    private static long publicPhotoId(long rawId, boolean legacy) {
        if (rawId < 1 || rawId > (Long.MAX_VALUE - 1) / 2) throw bad("照片编号超出可显示范围", 503);
        return legacy ? 2 * rawId - 1 : 2 * rawId;
    }

    private Map<String,Object> present(Map<String,Object> row,boolean legacy){
        long rawId=number(row.get(legacy?"evidence_id":"photo_id"));
        long id=publicPhotoId(rawId,legacy);Map<String,Object> result=new LinkedHashMap<>();
        result.put("slot",legacy?null:row.get("mould_slot"));
        String kind="1".equals(String.valueOf(row.get("coating_proof")))?"COATING_PROOF":"STAGE_PHOTO";
        result.put("photoId",id);if(legacy)result.put("evidenceId",rawId);result.put("workorderId",row.get("workorder_id"));result.put("stageId",row.get("stage_id"));result.put("attemptNo",row.get("attempt_no"));result.put("originalFilename",row.get("original_name"));result.put("kind",legacy?row.get("kind"):kind);result.put("createdAt",row.get("created_at"));result.put("createdBy",row.get("created_by"));result.put("operationId",row.get("operation_id"));result.put("remark",legacy?null:row.get("remark"));result.put("contentUrl","/mes/orders/"+row.get("workorder_id")+"/stage-photos/"+id+"/content");result.put("progressApplied",false);return result;
    }
    private void read(Long orderId){access.read(orderId);access.permission("mes:order:artwork:read");}
    private static long number(Object value){return value instanceof Number?((Number)value).longValue():Long.parseLong(String.valueOf(value));}
    private static ServiceException bad(String message,int code){return new ServiceException(message,code);}
}
