package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.AjaxResult;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder.Stage;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.order.execution.MouldReports;
import java.util.LinkedHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import javax.validation.Valid;
import javax.validation.constraints.Min;
import javax.validation.constraints.NotNull;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/mes/mould-intake")
@PreAuthorize("@ss.hasPermi('mes:mould:intake')")
public class MouldIntakeController {
    private static final String ORDERS = "SELECT workorder_id AS workorderId, workorder_code AS internalOrderNo, "
        + "CAST(serial_no AS CHAR) AS serialNo, design_no AS designNo, DATE_FORMAT(order_date,'%Y-%m-%d') AS orderDate, "
        + "process_requirements AS processRequirements,production_instructions AS productionInstructions "
        + "FROM pro_workorder WHERE COALESCE(parent_id,0)=0 AND ";
    private static final String HAS_ARTWORK = "EXISTS(SELECT 1 FROM pro_workorder_artwork a WHERE a.workorder_id=w.workorder_id "
        + "AND a.status='READY' AND (a.caption IS NULL OR a.caption<>'进度识别照片'))";
    private static final String OUTGOING_EXCEPTION = "EXISTS(SELECT 1 FROM mes_stage_exception_case x"
        + " WHERE x.workorder_id=w.workorder_id AND x.kind='EXCEPTION' AND x.status='PENDING'"
        + " AND x.source_stage_id=m.stage_id AND x.source_attempt_no=m.attempt_no"
        + " AND x.target_stage_id=c.stage_id AND x.target_attempt_no=c.attempt_no"
        + " AND m.stage_status='IN_PROGRESS' AND c.stage_status='IN_PROGRESS'"
        + " AND c.workshop_code_snapshot='FORGEFLOW-N005')";
    private static final List<String> HISTORICAL_SLOTS = Arrays.asList("top-front","top-back","bottom-front","bottom-back");

    private final JdbcTemplate jdbc;
    private final StagePhotoService photos;
    private final OrderArtworkService artwork;
    private final BadgeFlowActionService actions;
    private final MouldReports reports;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private StageExceptionService exceptions;

    public MouldIntakeController(JdbcTemplate jdbc, StagePhotoService photos, OrderArtworkService artwork,
                                 BadgeFlowActionService actions) {
        this.jdbc = jdbc;
        this.photos = photos;
        this.artwork = artwork;
        this.actions = actions;
        this.reports = new MouldReports(jdbc);
    }

    @GetMapping("/lookup")
    public AjaxResult lookup(@RequestParam(required=false) String orderNo, @RequestParam(required=false) String serialNo,
                             @RequestParam(required=false) String identifier) {
        Map<String, Object> order;
        if (identifier != null) {
            if (orderNo != null || serialNo != null) throw fail("请输入一个订单号或流水号", 400);
            order = findByIdentifier(orderNumber(identifier));
        } else if (orderNo == null && serialNo != null) {
            String serial = serialNumber(serialNo, true);
            order = singleOrder(jdbc.queryForList(ORDERS + "serial_no=?", Long.valueOf(serial)), "流水号不存在，请核对生产单");
        } else {
            order = findOrder(orderNumber(orderNo), serialNumber(serialNo, false));
        }
        long id = ((Number) order.get("workorderId")).longValue();
        Map<String, Object> verified = actions.batchTransaction(id, context -> {
            return describe(order, id, context, context.mouldStage());
        });
        return AjaxResult.success(verified);
    }

    @GetMapping("/pending")
    public AjaxResult pending(@RequestParam(defaultValue="1") int pageNum, @RequestParam(defaultValue="20") int pageSize,
                              @RequestParam(defaultValue="") String search, @RequestParam(defaultValue="pending") String status,
                              @RequestParam(required=false) String dateFrom, @RequestParam(required=false) String dateTo) {
        if (pageNum < 1 || pageNum > 10000 || pageSize < 1 || pageSize > 50 || search.length() > 128
            || !("pending".equals(status) || "completed".equals(status))) {
            throw fail("查询参数无效", 400);
        }
        List<Object> args = new ArrayList<>();
        boolean completed = "completed".equals(status);
        String query = search.trim();
        Long exactSerial = query.matches("[0-9]{1,18}") ? Long.valueOf(query) : null;
        String from = queueScope(args,completed,exactSerial);
        from += BusinessDateRange.parse(dateFrom,dateTo).stageArrivals("m",args);
        if (!query.isEmpty()) {
            String term = "%" + query.replace("!","!!").replace("%","!%").replace("_","!_") + "%";
            from += " AND (w.design_no LIKE ? ESCAPE '!' OR w.workorder_code LIKE ? ESCAPE '!' OR CAST(w.serial_no AS CHAR) LIKE ? ESCAPE '!')";
            args.add(term);
            args.add(term);
            args.add(term);
        }
        long total = jdbc.queryForObject("SELECT COUNT(*)" + from, Long.class, args.toArray());
        args.add(pageSize);
        args.add((pageNum-1) * pageSize);
        String outgoingReview = exactSerial != null && !completed ? OUTGOING_EXCEPTION : "FALSE";
        List<Map<String,Object>> rows = jdbc.queryForList("SELECT COALESCE(NULLIF(TRIM(w.design_no),''),w.workorder_code) AS orderNo, "
            + "CAST(w.serial_no AS CHAR) AS serialNo, DATE_FORMAT(w.order_date,'%Y-%m-%d') AS orderDate, "
            + "m.stage_status AS stageStatus, c.workshop_name_snapshot AS currentStageName, "
            + outgoingReview + " AS outgoingExceptionPending, "
            + mouldReturnReason("w.workorder_id", "m.stage_id", "m.attempt_no") + " AS mouldReturnReason, "
            + "(SELECT COUNT(*) FROM badge_order_stage_photo p WHERE p.workorder_id=w.workorder_id "
            + "AND p.stage_id=m.stage_id AND p.attempt_no=m.attempt_no AND p.mould_slot IS NOT NULL"
            + StagePhotoService.VISIBLE_STAGE_PHOTO + ") AS photoCount, " + HAS_ARTWORK + " AS artworkAvailable"
            + from + (completed ? " ORDER BY m.completed_at DESC,w.serial_no DESC" : " ORDER BY (m.stage_id=c.stage_id) DESC,w.serial_no DESC")
            + " LIMIT ? OFFSET ?", args.toArray());
        for (Map<String,Object> row : rows) {
            Object available = row.remove("artworkAvailable");
            row.put("hasArtwork", Boolean.TRUE.equals(available) || "1".equals(String.valueOf(available)));
            Object pendingReview = row.get("outgoingExceptionPending");
            row.put("outgoingExceptionPending", Boolean.TRUE.equals(pendingReview) || "1".equals(String.valueOf(pendingReview)));
        }
        Map<String,Object> result = new LinkedHashMap<>();
        result.put("rows", rows);
        result.put("total", total);
        result.put("pageNum", pageNum);
        result.put("pageSize", pageSize);
        return AjaxResult.success(result);
    }

    private static String mouldReturnReason(String orderId, String stageId, String attempt) {
        return "(SELECT r.reason FROM badge_order_flow_event e JOIN mes_stamping_mould_receipt r"
            + " ON r.workorder_id=e.workorder_id AND e.operation_id=CONCAT(r.operation_id,':mould-return')"
            + " WHERE e.workorder_id=" + orderId + " AND e.stage_id=" + stageId + " AND e.attempt_no=" + attempt
            + " AND e.event_type='REWORK_RESET' AND r.appearance_passed=0 ORDER BY e.event_id DESC LIMIT 1)";
    }

    @GetMapping("/pending/{serialNo}/artworks")
    public AjaxResult pendingArtworks(@PathVariable String serialNo) {
        long order = pendingArtworkOrder(serialNo);
        Long current = currentArtwork(order);
        List<Map<String,Object>> rows = artwork.queueArtworkList(order);
        if (current != null) rows.removeIf(item -> !current.equals(item.get("artworkId")));
        return AjaxResult.success(rows);
    }

    private Long currentArtwork(long order) {
        List<Long> rows=jdbc.queryForList("SELECT e.artwork_id FROM mes_order_execution e WHERE e.workorder_id=?",Long.class,order);
        if(rows.isEmpty()) return null;
        if(rows.get(0)==null) throw fail("请开单员先核实当前图稿",409);
        return rows.get(0);
    }

    @GetMapping("/pending/{serialNo}/artwork")
    public ResponseEntity<FileSystemResource> pendingArtwork(@PathVariable String serialNo,
                                                               @RequestParam(defaultValue="false") boolean full,
                                                               @RequestParam(required=false) Long artworkId) {
        long orderId = pendingArtworkOrder(serialNo);
        Long current = currentArtwork(orderId);
        if (current!=null) {
            if(artworkId!=null && !current.equals(artworkId)) throw fail("请重新核对本版刻模图稿",409);
            artworkId=current;
        }
        OrderArtworkService.Content image = artworkId == null ? artwork.mouldQueueArtwork(orderId, full) : artwork.queueArtwork(orderId, artworkId, full);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType(image.mime)).cacheControl(CacheControl.noStore())
            .header("X-Content-Type-Options","nosniff").body(new FileSystemResource(image.path.toFile()));
    }

    private long pendingArtworkOrder(String serialNo) {
        long serial = Long.parseLong(serialNumber(serialNo, true));
        List<Long> ids = queueArtworkOrder(serial, false);
        if (ids.isEmpty()) ids = queueArtworkOrder(serial, true);
        if (ids.isEmpty()) throw fail("该订单不在可查看的刻模列表中",404);
        return ids.get(0);
    }

    private List<Long> queueArtworkOrder(long serial, boolean completed) {
        List<Object> args = new ArrayList<>();
        String from = queueScope(args,completed,serial);
        args.add(serial);
        return jdbc.queryForList("SELECT w.workorder_id" + from + " AND w.serial_no=? LIMIT 1", Long.class, args.toArray());
    }

    private String queueScope(List<Object> args, boolean completed, Long exactSerial) {
        String from = " FROM pro_workorder w JOIN badge_order_flow f ON f.workorder_id=w.workorder_id "
            + "LEFT JOIN badge_order_stage c ON c.stage_id=f.current_stage_id AND c.flow_id=f.flow_id "
            + "JOIN badge_order_stage m ON m.flow_id=f.flow_id AND m.seq_no>0 AND m.workshop_code_snapshot='FORGEFLOW-N002' "
            + "JOIN md_workshop d ON d.workshop_id=m.workshop_id AND d.enable_flag='Y' "
            + "WHERE COALESCE(w.parent_id,0)=0 AND w.serial_no IS NOT NULL AND w.status<>'CANCELED' ";
        String singleMould = "(SELECT COUNT(*) FROM badge_order_stage t WHERE t.flow_id=f.flow_id "
            + "AND t.seq_no>0 AND t.workshop_code_snapshot='FORGEFLOW-N002')=1";
        if (completed) {
            from += "AND f.flow_status<>'CANCELED' AND m.stage_status='DONE' AND " + singleMould;
        } else {
            from += "AND w.status<>'FINISHED' AND f.flow_status='ACTIVE' AND c.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS') "
                + "AND (m.stage_id=c.stage_id OR m.seq_no>c.seq_no AND m.stage_status='BLOCKED' AND " + singleMould;
            if (exactSerial != null) {
                from += " OR (w.serial_no=? AND " + singleMould + " AND " + OUTGOING_EXCEPTION + ")";
                args.add(exactSerial);
            }
            from += ") AND (COALESCE(f.template_version,'')<>'multi-v1' OR m.stage_id=c.stage_id)";
        }
        from += MouldReports.queueScope();
        args.add(SecurityUtils.getUserId());
        if (!SecurityUtils.getLoginUser().getUser().isAdmin()
            && !SecurityUtils.getLoginUser().getPermissions().contains("badge:progress:report:any")
            && !SecurityUtils.getLoginUser().getPermissions().contains("*:*:*")) {
            from += " AND EXISTS(SELECT 1 FROM badge_user_department a WHERE a.user_id=? AND a.workshop_id=m.workshop_id)";
            args.add(SecurityUtils.getUserId());
        }
        return from;
    }

    @PostMapping("/jump")
    public AjaxResult jump(@Valid @RequestBody JumpRequest input) {
        String code = orderNumber(input.orderNo);
        String serial = serialNumber(input.serialNo, true);
        String operation = BadgeOrderFlowService.normalizeOperation(input.operationId);
        Map<String,Object> order = findOrder(code, serial);
        long id = ((Number)order.get("workorderId")).longValue();
        Map<String,Object> result = actions.batchTransaction(id, context -> {
            MouldReports.legacyOnly(context);
            verifyLockedOrder(id, code, serial);
            Stage stage = matchingStage(context, input.stageId, input.attemptNo);
            context.jumpToMould(stage, input.flowVersion, operation);
            return describe(order, id, context, stage);
        });
        return AjaxResult.success(result);
    }

    @PostMapping("/sets")
    public AjaxResult sets(@RequestBody Map<String,Object> body) {
        OrderFields.keys(body,"orderNo","serialNo","stageId","attemptNo","flowVersion","operationId","artworkId","reviewVersion","checked","sets");
        return compareMould(body,false);
    }

    @PostMapping("/reuse")
    public AjaxResult reuse(@RequestBody Map<String,Object> body) {
        OrderFields.keys(body,"orderNo","serialNo","stageId","attemptNo","flowVersion","operationId","artworkId","reviewVersion","checked","usable","reason");
        return compareMould(body,true);
    }

    private AjaxResult compareMould(Map<String,Object> body,boolean reuse) {
        String code=orderNumber(Objects.toString(body.get("orderNo"),""));
        String serial=serialNumber(Objects.toString(body.get("serialNo"),""),true);
        String operation=BadgeOrderFlowService.normalizeOperation(Objects.toString(body.get("operationId"),""));
        long stageId=OrderFields.version(body.get("stageId")),attempt=OrderFields.version(body.get("attemptNo"));
        if(attempt<1 || attempt>Integer.MAX_VALUE || stageId<1) throw fail("请重新核对刻模工序和轮次",400);
        long id=((Number)findOrder(code,serial).get("workorderId")).longValue();
        Map<String,Object> result=actions.batchTransaction(id,ctx->{
            verifyLockedOrder(id,code,serial);
            Stage stage=matchingStage(ctx,stageId,(int)attempt);
            return reports.submit(ctx,stage,operation,body,reuse,
                photo->photos.mouldPhotoContent(id,stageId,(int)attempt,photo),
                ()->{ if(exceptions!=null) exceptions.assertSpecializedReleaseAllowed(id,stageId,(int)attempt); });
        });
        return AjaxResult.success(result);
    }

    public static class JumpRequest {
        public String orderNo, serialNo, operationId;
        @NotNull @Min(1) public Long stageId;
        @NotNull @Min(1) public Integer attemptNo;
        @NotNull @Min(0) public Long flowVersion;
    }

    public static class FinishRequest extends JumpRequest {
        public boolean allowSkip;
        public String reviewVersion;
    }

    public static class RemoveSlotPhotoRequest {
        public String orderNo, serialNo, operationId;
        @NotNull @Min(1) public Long stageId, photoId;
        @NotNull @Min(1) public Integer attemptNo;
    }

    public AjaxResult slotPhoto(String orderNo, String serialNo, long stageId, int attemptNo,
                                String slot, long expectedPhotoId, String operationId, MultipartFile file) {
        return slotPhoto(orderNo, serialNo, stageId, attemptNo, slot, expectedPhotoId, operationId, "", file);
    }

    @PostMapping(value="/slot-photo", consumes="multipart/form-data")
    public AjaxResult slotPhoto(@RequestParam String orderNo, @RequestParam String serialNo,
                                @RequestParam long stageId, @RequestParam int attemptNo,
                                @RequestParam String slot, @RequestParam long expectedPhotoId,
                                @RequestParam String operationId, @RequestParam(defaultValue="") String remark,
                                @RequestParam MultipartFile file) {
        boolean gallery = StagePhotoService.mouldGallerySlot(slot);
        if (stageId < 1 || attemptNo < 1 || expectedPhotoId < 0 || (!gallery && !HISTORICAL_SLOTS.contains(slot)))
            throw fail("刻模工序、返工轮次或图片位置无效",400);
        if (gallery && expectedPhotoId != 0) throw fail("陈列区只支持添加新的照片",400);
        String note = normalizeRemark(remark);
        String code = orderNumber(orderNo);
        String serial = serialNumber(serialNo,true);
        String operation = BadgeOrderFlowService.normalizeOperation(operationId);
        Map<String,Object> order = findOrder(code,serial);
        long id = ((Number)order.get("workorderId")).longValue();
        StagePhotoService.PreparedPhoto photo = StagePhotoService.prepare(file);
        Map<String,Object> request = new LinkedHashMap<>();
        request.put("kind","MOULD_SLOT_PHOTO");
        request.put("workorderId",id);
        request.put("orderNo",code);
        request.put("serialNo",serial);
        request.put("stageId",stageId);
        request.put("attemptNo",attemptNo);
        request.put("slot",slot);
        request.put("expectedPhotoId",expectedPhotoId);
        request.put("file",photo.sha);
        request.put("originalName",photo.name);
        request.put("remark",note);
        String hash = OrderFields.hash(request);
        try {
            Map<String,Object> receipt = actions.batchTransaction(id,context -> {
                Map<String,Object> current = verifyLockedOrder(id,code,serial);
                Stage stage = matchingStage(context,stageId,attemptNo);
                authorizeSlotAccess(context,stage);
                boolean replayed = photos.replayMouldSlotPhoto(operation,hash) != null;
                if (!replayed) {
                    reports.checkPhotoChange(context,stage,slot,0);
                    if (!gallery && expectedPhotoId != photos.currentMouldSlotPhotoId(id,stageId,attemptNo,slot))
                        throw fail("该位置的照片已变化，请刷新后确认是否覆盖",409);
                    photos.saveMouldAttachment(id,stageId,attemptNo,operation,hash,photo,expectedPhotoId > 0,slot,note);
                }
                Map<String,Object> result = attachmentReceipt(describe(current,id,context,stage),expectedPhotoId > 0);
                if (replayed) result.put("replayed",true);
                return result;
            });
            return AjaxResult.success(receipt);
        } catch (DuplicateKeyException concurrent) {
            throw fail("上传结果尚未确认，请使用原照片重试",409);
        }
    }

    @PostMapping("/slot-photo/remove")
    public AjaxResult removeSlotPhoto(@Valid @RequestBody RemoveSlotPhotoRequest input) {
        String code = orderNumber(input.orderNo);
        String serial = serialNumber(input.serialNo,true);
        String operation = BadgeOrderFlowService.normalizeOperation(input.operationId);
        Map<String,Object> order = findOrder(code,serial);
        long id = ((Number)order.get("workorderId")).longValue();
        Map<String,Object> request = new LinkedHashMap<>();
        request.put("workorderId",id);
        request.put("orderNo",code);
        request.put("serialNo",serial);
        request.put("stageId",input.stageId);
        request.put("attemptNo",input.attemptNo);
        request.put("photoId",input.photoId);
        String hash = OrderFields.hash(request);
        try {
            Map<String,Object> receipt = actions.batchTransaction(id,context -> {
                Map<String,Object> current = verifyLockedOrder(id,code,serial);
                Stage stage = matchingStage(context,input.stageId,input.attemptNo);
                authorizeSlotAccess(context,stage);
                reports.checkPhotoChange(context,stage,null,input.photoId);
                boolean replayed = photos.removeMouldGalleryPhoto(id,input.stageId,input.attemptNo,input.photoId,operation,hash);
                Map<String,Object> result = describe(current,id,context,stage);
                result.put("photoRemoved",true);
                result.put("removedPhotoId",String.valueOf(input.photoId));
                result.put("progressApplied",false);
                if (replayed) result.put("replayed",true);
                return result;
            });
            return AjaxResult.success(receipt);
        } catch (DuplicateKeyException concurrent) {
            throw fail("删除结果尚未确认，请使用原请求重试",409);
        }
    }

    @GetMapping("/slot-photo/{photoId}")
    public ResponseEntity<byte[]> slotPhotoContent(@PathVariable long photoId, @RequestParam String serialNo,
                                                   @RequestParam long stageId, @RequestParam int attemptNo,
                                                   @RequestParam(defaultValue="false") boolean thumbnail) {
        String serial = serialNumber(serialNo,true);
        Map<String,Object> order = singleOrder(jdbc.queryForList(ORDERS + "serial_no=?",Long.valueOf(serial)),
            "流水号不存在，请核对生产单");
        long id = ((Number)order.get("workorderId")).longValue();
        Map<String,Object> content = actions.batchTransaction(id,context -> {
            Stage stage = matchingStage(context,stageId,attemptNo);
            reports.details(context,stage);
            if (!outgoingExceptionPending(context,stage)) authorizeSlotAccess(context,stage);
            return photos.mouldPhotoContent(id,stageId,attemptNo,photoId);
        });
        byte[] bytes = (byte[])content.get("bytes");
        if (thumbnail) return PhotoPreviewThumbnail.response(bytes);
        return ResponseEntity.ok().contentType(MediaType.parseMediaType((String)content.get("mimeType")))
            .cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff")
            .body(bytes);
    }

    @PostMapping("/finish")
    public AjaxResult finish(@Valid @RequestBody FinishRequest input) {
        String code = orderNumber(input.orderNo);
        String serial = serialNumber(input.serialNo,true);
        String operation = BadgeOrderFlowService.normalizeOperation(input.operationId);
        Map<String,Object> order = findOrder(code,serial);
        long id = ((Number)order.get("workorderId")).longValue();
        Map<String,Object> result = actions.batchTransaction(id,context -> {
            MouldReports.legacyOnly(context);
            Map<String,Object> current = verifyLockedOrder(id,code,serial);
            Map<String,Object> receipt = context.replayMouldSlotReport(input.stageId,input.attemptNo,input.flowVersion,
                input.allowSkip,operation);
            if (receipt == null) {
                Stage stage = matchingStage(context,input.stageId,input.attemptNo);
                if ("DONE".equals(stage.getStageStatus())) throw fail("刻模已完工，可以补传照片",409);
                if (input.reviewVersion != null && !input.reviewVersion.equals(legacyReview(id,current,
                        photos.mouldPhotos(id,input.stageId,input.attemptNo))))
                    throw fail("刻模图稿、制作要求或照片已变化，请刷新重新核对",409);
                if (!photos.hasMouldSlotPhoto(id,input.stageId,input.attemptNo))
                    throw fail("至少上传一张刻模照片后才能报工",409);
                receipt = context.completeMouldSlots(stage,input.flowVersion,input.allowSkip,operation);
            }
            receipt.putAll(current);
            return receipt;
        });
        return AjaxResult.success(result);
    }

    @PostMapping(value="/report", consumes="multipart/form-data")
    public AjaxResult report(@RequestParam String orderNo, @RequestParam String serialNo,
                             @RequestParam long stageId, @RequestParam int attemptNo,
                             @RequestParam String operationId, @RequestParam MultipartFile file,
                             @RequestParam(defaultValue="REPORT") String mode,
                             @RequestParam(defaultValue="") String photoRevision) {
        if (stageId < 1 || attemptNo < 1) throw fail("请先重新核对订单与刻模轮次", 400);
        String code = orderNumber(orderNo);
        String serial = serialNumber(serialNo, true);
        String operation = BadgeOrderFlowService.normalizeOperation(operationId);
        boolean report = "REPORT".equals(mode);
        boolean replace = "REPLACE_PHOTO".equals(mode);
        if (!report && !replace && !"ADD_PHOTO".equals(mode)) throw fail("请先核对订单并确认上传方式", 400);
        if (!report && !photoRevision.matches("[0-9]{1,20}:[0-9]{1,20}")) throw fail("请重新核对已有照片", 400);
        StagePhotoService.PreparedPhoto photo = StagePhotoService.prepare(file);
        Map<String, Object> order = findOrder(code, serial);
        long id = ((Number) order.get("workorderId")).longValue();
        Map<String, Object> request = new LinkedHashMap<>();
        request.put("kind", report ? "MOULD_PHOTO_REPORT" : mode);
        if (!report) request.put("photoRevision", photoRevision);
        request.put("orderNo", order.get("orderNo"));
        request.put("serialNo", serial);
        request.put("stageId", stageId);
        request.put("attemptNo", attemptNo);
        request.put("file", photo.sha);
        request.put("originalName", photo.name);
        String hash = OrderFields.hash(request);
        try {
            Map<String, Object> receipt = actions.batchTransaction(id, context -> {
                MouldReports.legacyOnly(context);
                Map<String, Object> prior = replay(order, operation, hash, id, report, replace);
                if (prior != null) return prior;
                // Check again after taking the flow lock, before any progress or photo mutation.
                Map<String, Object> current = verifyLockedOrder(id, code, serial);
                if (!report) {
                    Stage stage = matchingStage(context, stageId, attemptNo);
                    Map<String,Object> snapshot = describe(current, id, context, stage);
                    if (!mode.equals(snapshot.get("mode")) || !photoRevision.equals(snapshot.get("photoRevision")))
                        throw fail("刻模状态或已有照片已变化，请重新核对后再上传", 409);
                    photos.saveMouldAttachment(id, stageId, attemptNo, operation, hash, photo, replace);
                    return attachmentReceipt(current, replace);
                }
                Map<String, Object> result = context.completeMouldPhoto(stageId, attemptNo, operation, "刻模照片报工");
                photos.saveMouldReport(id, stageId, attemptNo, operation, hash, photo);
                result.putAll(current);
                return result;
            });
            return AjaxResult.success(receipt);
        } catch (DuplicateKeyException concurrent) {
            Map<String, Object> prior = replay(order, operation, hash, id, report, replace);
            if (prior != null) return AjaxResult.success(prior);
            throw fail("报工结果尚未确认，请使用原照片重试", 409);
        }
    }

    private Map<String, Object> replay(Map<String, Object> order, String operation, String hash, long workorderId,
                                       boolean report, boolean replace) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT p.created_by, p.request_hash, p.workorder_id, o.result_flow_status AS flowStatus, "
            + "n.workshop_name_snapshot AS nextStageName FROM badge_order_stage_photo p "
            + "LEFT JOIN badge_order_flow_operation o ON o.workorder_id=p.workorder_id AND o.operation_id=p.operation_id "
            + "AND o.action_name='MOULD_PHOTO_REPORT' LEFT JOIN badge_order_stage n ON n.stage_id=o.result_current_stage_id "
            + "WHERE p.operation_id=?", operation);
        if (rows.isEmpty()) return null;
        Map<String, Object> existing = rows.get(0);
        if (((Number) existing.get("created_by")).longValue() != SecurityUtils.getUserId()) {
            throw fail("这次上传属于其他账号", 403);
        }
        if (!hash.equals(existing.get("request_hash")) || ((Number) existing.get("workorder_id")).longValue() != workorderId
            || report != (existing.get("flowStatus") != null)) {
            throw fail("请求编号已绑定另一笔报工或照片，请重新核对", 409);
        }
        Map<String, Object> result = new LinkedHashMap<>(order);
        if (report) {
            result.put("flowStatus", existing.get("flowStatus"));
            result.put("nextStageName", existing.get("nextStageName"));
            result.put("progressApplied", true);
        } else {
            attachmentReceipt(result, replace);
        }
        result.put("replayed", true);
        return result;
    }

    private void authorizeSlotAccess(BadgeFlowActionService.BatchContext context, Stage stage) {
        if ("CANCELED".equals(context.order().getFlowStatus())) throw fail("订单已取消，不能上传刻模照片", 409);
        if ("DONE".equals(stage.getStageStatus())) return;
        if (Objects.equals(context.order().getCurrentStageId(),stage.getStageId())) context.authorizeMouldPhoto();
        else context.stagesBeforeMould(stage);
    }

    private Map<String,Object> describe(Map<String,Object> order, long id, BadgeFlowActionService.BatchContext context, Stage stage) {
        order.putAll(reports.details(context,stage));
        if ("CANCELED".equals(context.order().getFlowStatus())) throw fail("订单已取消，不能上传刻模照片", 409);
        if ("DONE".equals(stage.getStageStatus())) {
            String revision = photos.mouldPhotoRevision(id, stage.getStageId(), stage.getAttemptNo());
            order.put("photoRevision", revision);
            order.put("mode", "0:0".equals(revision) ? "ADD_PHOTO" : "REPLACE_PHOTO");
        } else if (Objects.equals(context.order().getCurrentStageId(), stage.getStageId())) {
            context.authorizeMouldPhoto();
            order.put("mode", "REPORT");
        } else if (outgoingExceptionPending(context,stage)) {
            order.put("mode", "OUTGOING_REVIEW");
            order.put("outgoingExceptionPending", true);
            order.put("currentStageName",context.order().getCurrentStage().getWorkshopNameSnapshot());
        } else {
            order.put("skippedStageNames", context.stagesBeforeMould(stage));
            order.put("mode", "WAIT_STAGE");
            order.put("currentStageName", context.order().getCurrentStage().getWorkshopNameSnapshot());
        }
        order.put("stageId", String.valueOf(stage.getStageId()));
        order.put("stageStatus", stage.getStageStatus());
        order.put("attemptNo", stage.getAttemptNo());
        order.put("mouldReturnReason", jdbc.queryForObject("SELECT " + mouldReturnReason("?", "?", "?"),
            String.class, id, stage.getStageId(), stage.getAttemptNo()));
        order.put("flowVersion", context.order().getVersion());
        order.put("hasArtwork",jdbc.queryForObject("SELECT " + HAS_ARTWORK + " FROM pro_workorder w WHERE w.workorder_id=?",
            Boolean.class,id));
        List<Map<String,Object>> slots = new ArrayList<>();
        List<Map<String,Object>> legacyPhotos = new ArrayList<>();
        List<Map<String,Object>> currentPhotos=photos.mouldPhotos(id,stage.getStageId(),stage.getAttemptNo());
        if (!MouldReports.explicit(context)) order.put("reviewVersion",legacyReview(id,order,currentPhotos));
        for (Map<String,Object> photo : currentPhotos) {
            (photo.get("slot") == null ? legacyPhotos : slots).add(photo);
        }
        order.put("slots",slots);
        order.put("legacyPhotos",legacyPhotos);
        return order;
    }

    private String legacyReview(long id, Map<String,Object> order, List<Map<String,Object>> currentPhotos) {
        List<Object> ids=new ArrayList<>();
        for (Map<String,Object> photo : currentPhotos) ids.add(photo.get("photoId"));
        List<Map<String,Object>> originals=ReviewArtwork.originals(jdbc,id);
        order.put("reviewArtworkCount", originals.stream().filter(row->row.get("artworkId")!=null).count());
        return OrderFields.hash(Arrays.asList(originals,order.get("designNo"),
            order.get("processRequirements"),order.get("productionInstructions"),ids));
    }

    private boolean outgoingExceptionPending(BadgeFlowActionService.BatchContext context, Stage mould) {
        Stage target=context.order().getCurrentStage();
        if (target==null || !"ACTIVE".equals(context.order().getFlowStatus()) || !"IN_PROGRESS".equals(mould.getStageStatus())
                || !"FORGEFLOW-N005".equals(target.getWorkshopCodeSnapshot()) || !"IN_PROGRESS".equals(target.getStageStatus())) return false;
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_stage_exception_case x"
                +" WHERE x.workorder_id=? AND x.kind='EXCEPTION' AND x.status='PENDING'"
                +" AND x.source_stage_id=? AND x.source_attempt_no=? AND x.target_stage_id=? AND x.target_attempt_no=?)",
                Boolean.class,context.order().getWorkorderId(),mould.getStageId(),mould.getAttemptNo(),
                target.getStageId(),target.getAttemptNo()));
    }

    private Stage matchingStage(BadgeFlowActionService.BatchContext context, long stageId, int attempt) {
        Stage stage = context.mouldStage();
        if (stage.getStageId() != stageId || stage.getAttemptNo() != attempt)
            throw fail("刻模工序或返工轮次已变化，请重新核对", 409);
        return stage;
    }

    private Map<String,Object> verifyLockedOrder(long id, String code, String serial) {
        Map<String,Object> current = findOrder(code, serial, true);
        if (((Number)current.get("workorderId")).longValue() != id) throw fail("订单对应关系已变化，请重新核对", 409);
        return current;
    }

    private static Map<String,Object> attachmentReceipt(Map<String,Object> order, boolean replace) {
        order.put("photoSaved", true);
        order.put("photoReplaced", replace);
        order.put("progressApplied", false);
        return order;
    }

    private static String normalizeRemark(String value) {
        String note = value == null ? "" : value.trim();
        if (note.length() > 500) throw fail("备注不能超过500个字符", 400);
        return note;
    }

    private Map<String, Object> findOrder(String code, String serial) {
        return findOrder(code, serial, false);
    }

    private Map<String, Object> findOrder(String code, String serial, boolean lock) {
        String suffix = lock ? " FOR UPDATE" : "";
        List<Map<String, Object>> matches = serial == null
            ? jdbc.queryForList(ORDERS + "workorder_code=?" + suffix, code)
            : jdbc.queryForList(ORDERS + "serial_no=?" + suffix, Long.valueOf(serial));
        if (matches.size() != 1) throw fail(serial == null ? "订单号不存在，请核对生产单" : "流水号不存在，请核对生产单", 404);
        Map<String, Object> order = matches.get(0);
        String internal = (String) order.remove("internalOrderNo");
        String design = (String) order.get("designNo");
        String printed = design == null || design.trim().isEmpty() ? internal : design.trim();
        // Fixed QR codes carry workorder_code. Manual entry uses the printed 单号 together with serial_no.
        if (!code.equalsIgnoreCase(internal) && (serial == null || !code.equalsIgnoreCase(printed))) {
            throw fail("流水号对应的生产单单号与输入不一致，请核对生产单上的单号和流水号", 409);
        }
        if (order.get("serialNo") == null) throw fail("该订单尚未生成流水号", 409);
        order.put("orderNo", printed);
        return order;
    }

    private Map<String,Object> findByIdentifier(String identifier) {
        List<Map<String,Object>> matches = identifier.matches("[0-9]{1,18}")
            ? jdbc.queryForList(ORDERS + "serial_no IS NOT NULL AND (serial_no=? OR design_no=? OR workorder_code=?) LIMIT 2",
                Long.valueOf(identifier), identifier, identifier)
            : jdbc.queryForList(ORDERS + "serial_no IS NOT NULL AND (design_no=? OR workorder_code=?) LIMIT 2", identifier, identifier);
        return singleOrder(matches, "没找到这个订单号或流水号，请核对后重试");
    }

    private Map<String,Object> singleOrder(List<Map<String,Object>> matches, String missing) {
        if (matches.isEmpty()) throw fail(missing, 404);
        if (matches.size() > 1) throw fail("这个编号对应多张订单，请改用流水号、从未刻模列表选择或扫码", 409);
        Map<String,Object> order = matches.get(0);
        String internal = (String)order.remove("internalOrderNo");
        String design = (String)order.get("designNo");
        order.put("orderNo", design == null || design.trim().isEmpty() ? internal : design.trim());
        return order;
    }

    private static String orderNumber(String value) {
        String code = value == null ? "" : value.trim();
        if (code.isEmpty() || code.length() > 128 || !code.matches("[\\p{L}\\p{Nd}][\\p{L}\\p{Nd}._/-]*")) {
            throw fail("请填写有效的订单号", 400);
        }
        return code;
    }

    private static String serialNumber(String value, boolean required) {
        String serial = value == null ? "" : value.trim();
        if (serial.isEmpty() && !required) return null;
        if (!serial.matches("[0-9]{1,18}") || Long.parseLong(serial) == 0) {
            throw fail("请填写有效的流水号（1至18位数字）", 400);
        }
        return String.valueOf(Long.parseLong(serial));
    }

    private static ServiceException fail(String message, int code) {
        return new ServiceException(message, code);
    }

}
