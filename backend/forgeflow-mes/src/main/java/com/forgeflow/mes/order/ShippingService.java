package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.service.BadgeFlowActionService;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.order.boxing.PackingTotals;
import com.forgeflow.mes.order.quality.QualityGate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class ShippingService {
    private static final String WORK_PERMISSION = "mes:shipping:work";
    private static final String ARTWORK_CAPTION_EXCLUDED = "进度识别照片";
    private static final String PROVISIONAL_RECEIPT = "EXISTS(SELECT 1 FROM mes_stage_exception_case x WHERE x.workorder_id=w.workorder_id"
        + " AND x.kind='EXCEPTION' AND x.source_stage_id=p.stage_id AND x.source_attempt_no=p.attempt_no"
        + " AND x.target_stage_id=s.stage_id AND x.target_attempt_no=s.attempt_no AND x.status IN ('PENDING','APPROVED','REJECTED'))";
    private static final String PENDING = "(f.flow_status='ACTIVE' AND f.current_stage_id=s.stage_id"
        + " AND s.stage_status IN ('WAIT_RECEIVE','IN_PROGRESS') AND sh.workorder_id IS NULL"
        + " AND (p.stage_status='DONE' OR (p.stage_status='IN_PROGRESS' AND "+PROVISIONAL_RECEIPT+")))";
    private static final String CLOSED = "(f.flow_status IN ('SHIPPED','CLOSED') AND s.stage_status='DONE' AND p.stage_status='DONE' AND sh.workorder_id IS NOT NULL)";
    private static final String ADJACENT_SEARCH = "(w.serial_no=? AND f.flow_status='ACTIVE' AND f.current_stage_id=p.stage_id"
        + " AND p.stage_status='IN_PROGRESS' AND s.stage_status='BLOCKED' AND sh.workorder_id IS NULL"
        + " AND (EXISTS(SELECT 1 FROM sys_config cfg WHERE cfg.config_key='forgeflow.flow.stageHandoffs.enabled'"
        + " AND LOWER(TRIM(cfg.config_value))='true') OR EXISTS(SELECT 1 FROM mes_stage_exception_trial e"
        + " WHERE e.workorder_id=w.workorder_id)))";
    private static final String SCOPE = "SELECT w.workorder_id AS workorderId,w.serial_no AS serialNo,"
        + " w.design_no AS designNo,w.quantity,w.quantity_specified AS specified,f.version,s.stage_id AS stageId,s.attempt_no AS attemptNo,"
        + " s.stage_status AS stageStatus,p.stage_status AS packagingStatus,"
        + " COALESCE(fin.amount_with_sample_freight,fin.amount) AS totalAmount,fin.paid_amount AS paidAmount,"
        + " pr.reminder_id AS paymentReminderId,sh.carrier,sh.tracking_no AS trackingNo,"
        + " sh.quantity_result AS quantityResult,sh.quantity_difference AS quantityDifference,"
        + " DATE_FORMAT(sh.closed_at,'%Y-%m-%dT%H:%i:%sZ') AS closedAt,"
        + " proof.photo_id AS photoId,proof.shipped_quantity AS shippedQuantity,proof.request_hash AS shipHash,op.result_version AS shippedVersion,"
        + " CASE WHEN EXISTS(SELECT 1 FROM mes_after_sales_case c WHERE c.workorder_id=w.workorder_id AND c.resolved_at IS NULL)"
        + " THEN 'AFTER_SALES' WHEN cc.workorder_id IS NOT NULL THEN 'CLOSED' WHEN proof.workorder_id IS NOT NULL THEN 'PENDING'"
        + " WHEN sh.workorder_id IS NOT NULL THEN 'LEGACY' END AS customerStatus,"
        + " sh.closed_by AS closedBy,sh.operation_id AS operationId,"
        + " sh.artwork_id AS reviewedArtworkId,a.artwork_id AS artworkId,a.original_name AS originalName"
        + " FROM badge_order_stage s JOIN badge_order_flow f ON f.flow_id=s.flow_id"
        + " JOIN pro_workorder w ON w.workorder_id=f.workorder_id AND w.workorder_id=s.workorder_id"
        + " JOIN md_workshop d ON d.workshop_id=s.workshop_id AND d.workshop_code='FORGEFLOW-N021' AND d.enable_flag='Y'"
        + " JOIN badge_order_stage p ON p.flow_id=s.flow_id AND p.seq_no=s.seq_no-1"
        + " AND p.workshop_code_snapshot='FORGEFLOW-N020'"
        + " LEFT JOIN pro_workorder_finance fin ON fin.workorder_id=w.workorder_id"
        + " LEFT JOIN mes_shipping_dispatch sh ON sh.workorder_id=w.workorder_id"
        + " AND sh.stage_id=s.stage_id AND sh.attempt_no=s.attempt_no"
        + " LEFT JOIN mes_shipping_proof proof ON proof.workorder_id=sh.workorder_id"
        + " LEFT JOIN badge_order_flow_operation op ON op.workorder_id=sh.workorder_id AND op.operation_id=sh.operation_id AND op.action_name='SHIP'"
        + " LEFT JOIN mes_customer_confirmation cc ON cc.workorder_id=sh.workorder_id"
        + " LEFT JOIN mes_shipping_reminder pr ON pr.stage_id=s.stage_id AND pr.attempt_no=s.attempt_no"
        + " AND pr.reminder_type='PAYMENT'"
        + " LEFT JOIN mes_order_execution ex ON ex.workorder_id=w.workorder_id"
        + " LEFT JOIN pro_workorder_artwork a ON a.workorder_id=w.workorder_id AND a.status='READY' AND (ex.workorder_id IS NULL OR ex.artwork_id=a.artwork_id)"
        + " AND a.mime_type IN ('image/jpeg','image/png') AND (a.caption IS NULL OR a.caption<>?)"
        + " WHERE s.seq_no>1 AND s.workshop_code_snapshot='FORGEFLOW-N021' AND COALESCE(w.parent_id,0)=0"
        + " AND w.status<>'CANCELED' AND NOT EXISTS (SELECT 1 FROM badge_order_stage later"
        + " WHERE later.flow_id=s.flow_id AND later.seq_no>s.seq_no)";
    private static final String SORT = " ORDER BY w.serial_no DESC,w.workorder_id DESC,a.sort_order,a.artwork_id";

    private final JdbcTemplate jdbc;
    private final OrderArtworkService artwork;
    private final BadgeFlowActionService flow;
    private final CommercePhotos evidence;
    @Autowired(required=false)
    private StageExceptionService stageExceptions;

    public ShippingService(JdbcTemplate jdbc, OrderArtworkService artwork, BadgeFlowActionService flow, CommercePhotos evidence) {
        this.jdbc = jdbc;
        this.artwork = artwork;
        this.flow = flow;
        this.evidence = evidence;
    }

    public List<Map<String, Object>> orders(String search, String status) {
        return orders(search, status, BusinessDateRange.parse(null, null));
    }

    public List<Map<String, Object>> orders(String search, String status, BusinessDateRange range) {
        LoginUser actor=actor();
        String condition;
        if ("PENDING".equals(status)) condition = PENDING;
        else if ("CLOSED".equals(status)) condition = CLOSED;
        else throw error("请选择待发货或已发货", 400);

        String query = search == null ? "" : search.trim();
        if (query.length() > 80) throw error("查询内容最多 80 字", 400);
        List<Object> args = new ArrayList<>();
        args.add(ARTWORK_CAPTION_EXCLUDED);
        if ("PENDING".equals(status) && query.matches("[0-9]{1,18}")) {
            condition = "(" + condition + " OR " + ADJACENT_SEARCH + ")";
            args.add(Long.valueOf(query));
        }
        String sql = SCOPE + " AND " + condition + scope(actor,args);
        if (!query.isEmpty()) {
            String pattern = "%" + query.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
            sql += " AND (CAST(w.serial_no AS CHAR) LIKE ? ESCAPE '!' OR w.design_no LIKE ? ESCAPE '!'"
                + " OR w.workorder_code LIKE ? ESCAPE '!')";
            args.add(pattern);
            args.add(pattern);
            args.add(pattern);
        }
        return viewOrders(jdbc.queryForList(sql + range.stageArrivals("s", args) + SORT, args.toArray()));
    }

    public OrderArtworkService.Content image(long orderId, long artworkId, boolean thumbnail) {
        actor();
        find(orderId);
        return artwork.shippingArtwork(orderId, artworkId, !thumbnail);
    }

    /** A retired client cannot manufacture proof or confirm a customer's receipt. */
    public Map<String,Object> close(long orderId, CloseInput input) {
        actor();
        throw error("旧版出货入口已停用，请刷新后在发货工作台核对实发、物流和发货照",409);
    }

    public Map<String,Object> ship(long orderId, CloseInput input) {
        LoginUser actor = actor();
        if(input==null) throw error("请填写发货资料",400);
        long art = artworkId(input.artworkId);
        int attempt = attempt(input.attemptNo);
        if (!"FEDEX".equals(input.carrier) && !"UPS".equals(input.carrier)) throw error("请选择 FedEx 或 UPS",400);
        String tracking = required(input.trackingNo,128,"运单号");
        String recipient = required(input.recipient,100,"收件人");
        String address = required(input.address,500,"收件地址");
        int shipped = count(input.shippedQuantity);
        if (shipped<1) throw error("请填写实发正整数件数",400);
        if (input.photoId==null || input.photoId<1) throw error("请上传本次发货照片",400);
        if (input.expectedVersion==null) throw error("请刷新并核对当前订单版本",400);
        if (input.quantityResult!=null || input.quantityDifference!=null) throw error("请按新版表单填写实发数量",400);
        String op = BadgeOrderFlowService.normalizeOperation(input.operationId);
        String hash = OrderFields.hash(input);
        return flow.shippingTransaction(orderId, context -> {
            List<Map<String,Object>> rows=find(orderId);
            Map<String,Object> order=rows.get(0);
            checkAttempt(order,attempt);
            if (order.get("operationId")!=null) {
                if (op.equals(order.get("operationId")) && number(order,"closedBy")==actor.getUserId()
                    && hash.equals(order.get("shipHash"))) return receipt(order);
                throw error("订单已有出货记录，请刷新核对",409);
            }
            if (input.expectedVersion.longValue()!=number(order,"version")) throw error("版本已更新，请重新核对本批发货资料",409);
            if (!Boolean.TRUE.equals(order.get("specified")) && !"1".equals(String.valueOf(order.get("specified"))))
                throw error("订单数量未核实，请开单员先确认订购量",409);
            if(count(decimal(order.get("quantity")))!=shipped) throw error("实发必须等于客户有效订购量，少件请主管补足，余量留厂备用",409);
            if (!"DONE".equals(order.get("packagingStatus"))) throw error("请包装品检完成终检并装箱",409);
            long stage=number(order,"stageId");
            QualityGate.requireClear(jdbc,stage);
            if(stageExceptions!=null) {
                stageExceptions.assertSpecializedReleaseAllowed(orderId,stage,attempt);
                Long received=stageExceptions.exceptionReceiptQuantity(orderId,stage,attempt);
                if (received!=null && received<shipped) throw error("本轮实收不足，请发货岗与包装品检核实补收",409);
            }
            Map<String,Object> totals=PackingTotals.read(jdbc,orderId);
            String blocker=String.valueOf(totals.get("blockedReason"));
            if (!blocker.isEmpty()) throw error(blocker,409);
            if (number(totals,"qualifiedQuantity")<shipped || number(totals,"boxedQuantity")!=shipped)
                throw error("终检通过或装箱数量不符，请包装品检核对本轮箱源",409);
            requireReadableArtwork(orderId,art);
            evidence.verify(orderId,number(totals,"finalPhotoId"),"PACKAGING");
            evidence.bind(orderId,stage,attempt,"SHIPMENT",input.photoId,op);
            jdbc.update("INSERT INTO mes_shipping_dispatch(workorder_id,stage_id,attempt_no,artwork_id,carrier,"+
                " tracking_no,quantity_result,quantity_difference,operation_id,closed_by,closed_at)"+
                " VALUES (?,?,?,?,?,?,'ENOUGH',0,?,?,UTC_TIMESTAMP())",orderId,stage,attempt,art,input.carrier,tracking,op,actor.getUserId());
            jdbc.update("INSERT INTO mes_shipping_proof(workorder_id,photo_id,shipped_quantity,recipient,address,request_hash) "+
                "VALUES(?,?,?,?,?,?)",orderId,input.photoId,shipped,recipient,address,hash);
            context.finishShipping(stage,op,input.carrier+" 实发 "+shipped+" 件，待客户确认",hash);
            return receipt(find(orderId).get(0));
        });
    }

    // Replays still describe the shipment, even after a complaint or customer confirmation.
    private static Map<String,Object> receipt(Map<String,Object> row) {
        Map<String,Object> out=new LinkedHashMap<>();
        out.put("workorderId",row.get("workorderId"));
        out.put("version",row.get("shippedVersion"));
        out.put("shipment",shipment(row));
        out.put("customerStatus","PENDING");
        out.put("canClose",false);
        out.put("canShip",false);
        return out;
    }

    static String required(String input,int max,String label) {
        String value=input==null?"":input.trim();
        if (value.codePoints().allMatch(c->Character.isWhitespace(c)||Character.isSpaceChar(c)||Character.getType(c)==Character.FORMAT)
                || value.length()>max || value.chars().anyMatch(Character::isISOControl))
            throw error("请填写"+label+"，最多 "+max+" 字",400);
        return value;
    }

    public Map<String, Object> paymentReminder(long orderId, ReminderInput input) {
        LoginUser actor = actor();
        int attempt = attempt(input == null ? null : input.attemptNo);
        return flow.shippingTransaction(orderId, context -> {
            Map<String, Object> order = find(orderId).get(0);
            checkAttempt(order, attempt);
            String status = paymentStatus(order);
            if ("PAID".equals(status)) throw error("订单货款已付清", 409);
            if (order.get("paymentReminderId") == null) {
                String message = "UNPAID".equals(status) ? "货款尚未付清，请核对该出货订单"
                    : "货款状态待核对，请核对该出货订单";
                remind(orderId, number(order, "stageId"), attempt, "PAYMENT", message, actor.getUserId());
            }
            return viewOrders(find(orderId)).get(0);
        });
    }

    public List<Map<String, Object>> reminders() {
        return jdbc.queryForList("SELECT r.reminder_id AS reminderId,r.workorder_id AS workorderId,w.serial_no AS serialNo,"
            + " r.reminder_type AS type,r.message,DATE_FORMAT(r.created_at,'%Y-%m-%dT%H:%i:%sZ') AS createdAt"
            + " FROM mes_shipping_reminder r"
            + " JOIN pro_workorder w ON w.workorder_id=r.workorder_id"
            + " ORDER BY r.created_at DESC,r.reminder_id DESC");
    }

    public Long latestReminderId() {
        return jdbc.queryForObject("SELECT COALESCE(MAX(reminder_id),0) FROM mes_shipping_reminder", Long.class);
    }

    private LoginUser actor() {
        LoginUser actor = SecurityUtils.getLoginUser();
        if (actor.getUser().isAdmin()) return actor;
        if (actor.getPermissions() == null || !actor.getPermissions().contains(WORK_PERMISSION)
            || !Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS (SELECT 1 FROM badge_user_department u"
                + " JOIN md_workshop d ON d.workshop_id=u.workshop_id WHERE u.user_id=?"
                + " AND d.workshop_code='FORGEFLOW-N021' AND d.enable_flag='Y')", Boolean.class, actor.getUserId()))) {
            throw error("需要出货权限和出货部门分配", 403);
        }
        return actor;
    }

    private static String scope(LoginUser actor,List<Object> args) {
        if(actor.getUser().isAdmin()) return "";
        args.add(actor.getUserId());
        return " AND EXISTS(SELECT 1 FROM badge_user_department b WHERE b.workshop_id=s.workshop_id AND b.user_id=?)";
    }

    private List<Map<String, Object>> find(long orderId) {
        List<Object> args=new ArrayList<>();
        args.add(ARTWORK_CAPTION_EXCLUDED);
        args.add(orderId);
        String sql=SCOPE+" AND ("+PENDING+" OR "+CLOSED+") AND w.workorder_id=?"+scope(actor(),args);
        List<Map<String, Object>> rows = jdbc.queryForList(sql+SORT,args.toArray());
        if (rows.isEmpty()) throw error("订单尚未进入出货环节或已退出流程", 404);
        return rows;
    }

    private void requireReadableArtwork(long orderId, long artworkId) {
        OrderArtworkService.Content selected = artwork.shippingArtwork(orderId, artworkId, true);
        try (InputStream image = Files.newInputStream(selected.path)) {
            if (image.read() >= 0) return;
        } catch (IOException unavailable) {
            throw error("图稿读取失败，请重新核对订单图稿", 409);
        }
        throw error("图稿为空，请重新核对订单图稿", 409);
    }

    private void remind(long orderId, long stageId, int attempt, String type, String message, long userId) {
        jdbc.update("INSERT INTO mes_shipping_reminder(workorder_id,stage_id,attempt_no,reminder_type,message,"
            + " created_by,created_at) VALUES (?,?,?,?,?,?,UTC_TIMESTAMP())",
            orderId, stageId, attempt, type, message, userId);
    }

    private List<Map<String, Object>> viewOrders(List<Map<String, Object>> rows) {
        Map<Long, Map<String, Object>> orders = new LinkedHashMap<>();
        Map<Long, List<Map<String, Object>>> artworks = new LinkedHashMap<>();
        for (Map<String, Object> row : rows) {
            long id = number(row, "workorderId");
            List<Map<String, Object>> images = artworks.computeIfAbsent(id, key -> new ArrayList<>());
            orders.computeIfAbsent(id, key -> viewOrder(row, images));
            if (row.get("artworkId") != null && !"BLOCKED".equals(row.get("stageStatus"))) {
                Map<String, Object> image = new LinkedHashMap<>();
                image.put("artworkId", row.get("artworkId"));
                image.put("originalName", row.get("originalName"));
                image.put("contentUrl", "/mes/shipping/orders/" + id + "/artworks/" + row.get("artworkId"));
                images.add(image);
            }
        }
        return new ArrayList<>(orders.values());
    }

    private Map<String, Object> viewOrder(Map<String, Object> row, List<Map<String, Object>> images) {
        Map<String, Object> result = new LinkedHashMap<>();
        for (String key : new String[]{"workorderId", "serialNo", "designNo", "quantity", "stageId", "attemptNo", "stageStatus", "version", "customerStatus"}) {
            result.put(key, row.get(key));
        }
        result.put("canClose", false);
        String reason = "请包装品检先完成终检并装箱";
        if ("DONE".equals(row.get("packagingStatus"))) {
            Map<String,Object> totals=PackingTotals.read(jdbc,number(row,"workorderId"));
            for(String key:new String[]{"qualifiedQuantity","boxedQuantity","spareQuantity","boxes"}) result.put(key,totals.get(key));
            reason=row.get("operationId")!=null?"已发货，请在已发货列表查看回执":String.valueOf(totals.get("blockedReason"));
            if (reason.isEmpty()) {
                try {
                    long order=number(row,"workorderId"),stage=number(row,"stageId");
                    int attempt=(int)number(row,"attemptNo");
                    QualityGate.requireClear(jdbc,stage);
                    if(stageExceptions!=null) {
                        stageExceptions.assertSpecializedReleaseAllowed(order,stage,attempt);
                        Long received=stageExceptions.exceptionReceiptQuantity(order,stage,attempt);
                        if(received!=null && received<number(row,"quantity")) reason="本轮实收不足，请发货岗与包装品检核实补收";
                    }
                } catch (ServiceException ex) { reason=ex.getMessage(); }
            }
        }
        result.put("canShip",reason.isEmpty());
        result.put("blockedReason",reason);
        result.put("paymentStatus", paymentStatus(row));
        result.put("paymentReminded", row.get("paymentReminderId") != null);
        result.put("artworks", images);
        result.put("shipment",shipment(row));
        return result;
    }

    private static Map<String,Object> shipment(Map<String,Object> row) {
        Map<String, Object> shipment = null;
        if (row.get("operationId") != null) {
            shipment = new LinkedHashMap<>();
            shipment.put("artworkId", row.get("reviewedArtworkId"));
            shipment.put("shippedAt",row.get("closedAt"));
            shipment.put("photoId",row.get("photoId"));
            shipment.put("shippedQuantity",row.get("shippedQuantity"));
            shipment.put("operationId",row.get("operationId"));
            for (String key : new String[]{"carrier", "trackingNo", "quantityResult", "quantityDifference", "closedAt"}) {
                shipment.put(key, row.get(key));
            }
        }
        return shipment;
    }

    private static String paymentStatus(Map<String, Object> order) {
        BigDecimal total = decimal(order.get("totalAmount"));
        BigDecimal paid = decimal(order.get("paidAmount"));
        if (total == null || paid == null || total.signum() < 0 || paid.signum() < 0) return "UNKNOWN";
        return paid.compareTo(total) >= 0 ? "PAID" : "UNPAID";
    }

    private static int attempt(BigDecimal value) {
        int number = count(value);
        if (number < 1) throw error("请指定当前出货工序轮次", 400);
        return number;
    }

    private static long artworkId(BigDecimal value) {
        if (value != null) {
            try {
                long id = value.longValueExact();
                if (id > 0) return id;
            } catch (ArithmeticException invalid) {
                throw error("请选择有效的订单图稿", 400);
            }
        }
        throw error("请选中已核对的订单图稿", 400);
    }

    private static void checkAttempt(Map<String, Object> order, int attempt) {
        if (number(order, "attemptNo") != attempt) throw error("出货工序轮次已变化，请刷新核对", 409);
    }

    private static int count(BigDecimal value) {
        if (value == null) return -1;
        try {
            return value.intValueExact();
        } catch (ArithmeticException invalid) {
            return -1;
        }
    }

    private static BigDecimal decimal(Object value) {
        return value == null ? null : new BigDecimal(value.toString());
    }

    private static long number(Map<String, Object> row, String key) {
        return ((Number) row.get(key)).longValue();
    }

    private static ServiceException error(String message, int status) {
        return new ServiceException(message, status);
    }

    public static class CloseInput {
        public BigDecimal attemptNo;
        public BigDecimal artworkId;
        public Long expectedVersion;
        public BigDecimal shippedQuantity;
        public Long photoId;
        public String recipient;
        public String address;
        public String carrier;
        public String trackingNo;
        public String quantityResult;
        public BigDecimal quantityDifference;
        public String operationId;
    }

    public static class ReminderInput {
        public BigDecimal attemptNo;
    }
}
