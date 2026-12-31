package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.order.batch.BatchEvidenceStore;
import org.springframework.http.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.util.*;

/** Proofs are private. A design, a finished product, a shipment and a complaint are not interchangeable. */
@Service
public class CommercePhotos {
    private final JdbcTemplate db;
    private final BatchEvidenceStore files;
    private final BadgeFlowActionService flow;

    public CommercePhotos(JdbcTemplate db, BatchEvidenceStore files, BadgeFlowActionService flow) {
        this.db=db;
        this.files=files;
        this.flow=flow;
    }

    static boolean permission(String key) {
        Set<String> grants=SecurityUtils.getLoginUser().getPermissions();
        return grants!=null && grants.contains(key);
    }

    static boolean sales(JdbcTemplate db, long order) {
        return permission("mes:sales:work") && Boolean.TRUE.equals(db.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM mes_order_sales WHERE workorder_id=? AND sales_user_id=?)",
            Boolean.class, order, SecurityUtils.getUserId()));
    }

    private void authorize(long order, String purpose, boolean read) {
        LoginUser actor=SecurityUtils.getLoginUser();
        if ("COMPLAINT".equals(purpose)) {
            if (sales(db,order) || (read && permission("mes:service:judge"))) return;
        } else {
            boolean pack="PACKAGING".equals(purpose);
            if (!pack && !"SHIPMENT".equals(purpose)) throw OrderFields.bad("请核对照片用途");
            if (actor.getUser().isAdmin() || (permission(pack?"mes:packaging-qc:work":"mes:shipping:work")
                    && Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM badge_user_department b "+
                        "JOIN md_workshop d USING(workshop_id) JOIN badge_order_stage s USING(workshop_id) "+
                        "WHERE b.user_id=? AND d.workshop_code=? AND d.enable_flag='Y' AND s.workorder_id=? "+
                        "AND s.workshop_code_snapshot=d.workshop_code AND s.seq_no>0 AND s.stage_status NOT IN ('SKIPPED','CANCELED'))",
                        Boolean.class,actor.getUserId(),pack?"FORGEFLOW-N020":"FORGEFLOW-N021",order)))) return;
        }
        throw new ServiceException("请由本单对应岗位核对照片",403);
    }

    public Map<String,Object> upload(long order, long version, String operationId, String purpose, MultipartFile file) {
        authorize(order,purpose,false);
        String op=BadgeOrderFlowService.normalizeOperation(operationId);
        StagePhotoService.PreparedPhoto photo=StagePhotoService.prepare(file);
        String hash=OrderFields.hash(Arrays.asList(order,version,purpose,SecurityUtils.getUserId(),photo.sha));
        try { return flow.shippingTransaction(order,ctx -> {
            authorize(order,purpose,false);
            String storageId=UUID.nameUUIDFromBytes((op+hash).getBytes(java.nio.charset.StandardCharsets.US_ASCII)).toString();
            List<Map<String,Object>> replay=db.queryForList("SELECT photo_id,request_hash FROM mes_commerce_photo WHERE operation_id=?",op);
            if (!replay.isEmpty()) {
                if (!hash.equals(replay.get(0).get("request_hash"))) throw new ServiceException("照片操作号内容不同，请重新核对",409);
                files.save(storageId,photo.bytes,photo.mime);
                return result(order,replay.get(0).get("photo_id"));
            }
            if (version!=ctx.order().getVersion()) throw new ServiceException("工单已更新，请刷新后重新核对照片",409);
            boolean pack="PACKAGING".equals(purpose), complaint="COMPLAINT".equals(purpose);
            List<Map<String,Object>> stages=db.queryForList("SELECT s.stage_id,s.attempt_no,s.stage_status,f.flow_status,k.workshop_code_snapshot AS currentCode "+
                "FROM badge_order_stage s JOIN badge_order_flow f USING(flow_id,workorder_id) "+
                "LEFT JOIN badge_order_stage k ON k.stage_id=f.current_stage_id "+
                "WHERE s.workorder_id=? AND s.seq_no>0 AND s.workshop_code_snapshot=?",order,pack?"FORGEFLOW-N020":"FORGEFLOW-N021");
            if(stages.size()!=1) throw new ServiceException("本单无唯一对应工序，请主管核对路线",409);
            Map<String,Object> stage=stages.get(0);
            String state=String.valueOf(stage.get("stage_status"));
            boolean shipped=Boolean.TRUE.equals(db.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_shipping_dispatch WHERE workorder_id=?)",Boolean.class,order));
            if(complaint ? !shipped : shipped || !"ACTIVE".equals(stage.get("flow_status"))
                || !(Arrays.asList("WAIT_RECEIVE","IN_PROGRESS").contains(state)
                    || (pack && "DONE".equals(state) && "FORGEFLOW-N021".equals(stage.get("currentCode"))))) {
                throw new ServiceException("当前环节不可上传此用途照片，请核对订单及交接状态",409);
            }
            String key=files.save(storageId,photo.bytes,photo.mime);
            db.update("INSERT INTO mes_commerce_photo(workorder_id,stage_id,attempt_no,version,purpose,created_by,mime_type,storage_key,sha256,operation_id,request_hash) "+
                "VALUES (?,?,?,?,?,?,?,?,?,?,?)",order,stage.get("stage_id"),stage.get("attempt_no"),version,purpose,SecurityUtils.getUserId(),photo.mime,key,photo.sha,op,hash);
            return result(order,db.queryForObject("SELECT LAST_INSERT_ID()",Long.class));
        }); } catch (DuplicateKeyException collision) {
            throw new ServiceException("照片操作号已被使用，请核对原订单与回执",409);
        }
    }

    private static Map<String,Object> result(long order,Object id) {
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("photoId",id);
        out.put("contentUrl","/mes/shipping/orders/"+order+"/photos/"+id);
        return out;
    }

    public void bind(long order,long stage,int attempt,String purpose,long photoId,String subject) {
        int changed=db.update("UPDATE mes_commerce_photo p JOIN badge_order_flow f ON f.workorder_id=p.workorder_id "+
            "SET p.subject=? WHERE p.photo_id=? AND p.workorder_id=? AND p.stage_id=? AND p.attempt_no=? "+
            "AND p.purpose=? AND p.created_by=? AND p.subject IS NULL AND p.version=f.version",
            subject,photoId,order,stage,attempt,purpose,SecurityUtils.getUserId());
        if (changed!=1) throw new ServiceException("照片与本单、当前轮次、用途或经办人不一致，请刷新后重新上传",409);
        verify(order,photoId,purpose);
    }

    void verify(long order,long photoId,String purpose) {
        List<Map<String,Object>> rows=db.queryForList("SELECT storage_key,sha256 FROM mes_commerce_photo "+
            "WHERE workorder_id=? AND photo_id=? AND purpose=? AND subject IS NOT NULL",order,photoId,purpose);
        if (rows.isEmpty()) throw new ServiceException("缺少本单有效照片，请对应岗位重新核对",409);
        checkedBytes(rows.get(0));
    }

    private byte[] checkedBytes(Map<String,Object> row) {
        byte[] content=files.read(row.get("storage_key").toString());
        if (!OrderFields.sha(content).equals(row.get("sha256"))) throw new ServiceException("照片校验失败，请联系主管",409);
        return content;
    }

    public ResponseEntity<byte[]> content(long order, long id) {
        List<Map<String,Object>> matches=db.queryForList("SELECT purpose,mime_type,sha256,storage_key,created_by,subject,stage_id "+
            "FROM mes_commerce_photo WHERE workorder_id=? AND photo_id=?",order,id);
        if(matches.isEmpty()) throw new ServiceException("照片不可用",404);
        Map<String,Object> row=matches.get(0);
        authorize(order,String.valueOf(row.get("purpose")),true);
        if(!"COMPLAINT".equals(row.get("purpose")) && !SecurityUtils.getLoginUser().getUser().isAdmin()
                && db.queryForObject("SELECT COUNT(*) FROM badge_user_department b JOIN badge_order_stage s USING(workshop_id) "+
                    "WHERE s.workorder_id=? AND s.stage_id=? AND b.user_id=?",Integer.class,order,row.get("stage_id"),SecurityUtils.getUserId())==0)
            throw new ServiceException("请由本工序对应部门查看",403);
        if(row.get("subject")==null && !SecurityUtils.getUserId().equals(row.get("created_by"))) throw new ServiceException("照片不可用",404);
        byte[] content=checkedBytes(row);
        return ResponseEntity.ok().header("X-Content-Type-Options","nosniff").header("Cache-Control","private, no-store")
            .contentType(MediaType.parseMediaType(row.get("mime_type").toString())).body(content);
    }
}
