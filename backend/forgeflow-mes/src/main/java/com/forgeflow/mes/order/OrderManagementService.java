package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.domain.BadgeFlowOrder;
import com.forgeflow.mes.badge.service.BadgeOrderFlowService;
import com.forgeflow.mes.order.routing.PartialRework;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.*;

@Service
public class OrderManagementService {
    // A handoff or rework can put a started order back into WAIT_RECEIVE.
    private static final Set<String> COMPLETED_STATUSES=new HashSet<>(Arrays.asList("CLOSED","FINISHED","HISTORICAL_UNACTIVATED"));
    private final JdbcTemplate jdbc;
    private final BadgeOrderFlowService flow;
    private final OrderAccess access;
    private final TransactionTemplate transaction;
    private final ExecutionRegistry execution;
    public OrderManagementService(JdbcTemplate jdbc,BadgeOrderFlowService flow,OrderAccess access,PlatformTransactionManager manager) {
        this.jdbc=jdbc; this.flow=flow; this.access=access; this.transaction=new TransactionTemplate(manager);
        this.execution=new ExecutionRegistry(jdbc,access);
        this.transaction.setTimeout(30);
    }
    public Map<String,Object> intake(Map<String,Object> request) {
        access.permission("mes:pro:workorder:add");
        OrderFields.keys(request,"createOperationId","productionSheet","orderInfo","finance","routeSpec","reorderSourceId","serialNo","source","execution","batchId","rowNo");
        if(!request.containsKey("execution")) throw OrderFields.bad("请在开单页核对工序，信息不全可标记待核");
        if (request.containsKey("execution") && request.containsKey("routeSpec")) throw OrderFields.bad("请只使用一套开单工序设置");
        ExecutionPlan plan=execution.prepare(request);
        if (plan.serial==null) throw OrderFields.bad("请填写生产流水号；旧版开单请切换到新版核对工序");
        OrderIntakeReceipt intake=new OrderIntakeReceipt(jdbc,access,request,plan);
        try {return create(request,plan,intake);}
        catch(ServiceException error) {
            // The numbering transaction has rolled back. Preserve its comparison without updating the order.
            if(plan.conflictingOrder!=null && Integer.valueOf(409).equals(error.getCode())) {
                access.readBusiness(plan.conflictingOrder);
                transaction.execute(status -> intake.record(plan.conflictingOrder,"REVIEW",plan.conflictReason,plan.proposalHash));
            }
            throw error;
        }
    }
    public Map<String,Object> intakeReceipts(Map<String,String> query) {
        return OrderIntakeReceipt.page(jdbc,access,query);
    }
    public Map<String,Object> intakeError(Map<String,Object> input) {
        return OrderIntakeReceipt.parseError(jdbc,access,input);
    }
    public Map<String,Object> create(Map<String,Object> request) {
        if(request.containsKey("execution") || request.containsKey("serialNo")) return intake(request);
        return create(request,null,null);
    }
    private Map<String,Object> create(Map<String,Object> request,ExecutionPlan plan,OrderIntakeReceipt intake) {
        access.permission("mes:pro:workorder:add");
        if(plan==null) OrderFields.keys(request,"createOperationId","productionSheet","orderInfo","finance","routeSpec","reorderSourceId");
        String operation=BadgeOrderFlowService.normalizeOperation((String)request.get("createOperationId"));
        Long reorderSourceId=optionalId(request.get("reorderSourceId"));
        if(reorderSourceId!=null) { access.read(reorderSourceId); requireCompleted(reorderSourceId); }
        Map<String,Object> sheet=OrderFields.validate(request.get("productionSheet"),OrderFields.SHEET);
        Map<String,Object> info=OrderFields.validate(request.get("orderInfo"),OrderFields.INFO);
        Map<String,Object> finance=OrderFields.validate(request.get("finance"),OrderFields.FINANCE);
        if(request.containsKey("finance")) access.permission("mes:order:finance:edit");
        Map<String,Object> canonical=new TreeMap<>(); canonical.put("productionSheet",sheet); canonical.put("orderInfo",info); canonical.put("finance",finance);
        if(request.containsKey("routeSpec")) canonical.put("routeSpec",request.get("routeSpec"));
        if(reorderSourceId!=null) canonical.put("reorderSourceId",reorderSourceId);
        if(plan!=null) {
            canonical.put("serialNo",plan.serial);
            canonical.put("execution",plan.spec);
            canonical.put("source",plan.source);
        }
        BadgeFlowOrder created=flow.create(operation,SecurityUtils.getUserId(),SecurityUtils.getUsername(),OrderFields.hash(canonical),id -> {
            initializeOrderFields(id,sheet,info,reorderSourceId);
            jdbc.update("INSERT INTO pro_workorder_finance(workorder_id) VALUES (?)",id);
            updateFields("pro_workorder_finance",id,finance,OrderFields.FINANCE);
            if(plan!=null) {
                execution.initial(id,plan);
                intake.record(id,"CREATED",null,null);
            }
            receipt(id,operation,"CREATE",OrderFields.hash(canonical),0,Collections.emptyMap(),canonical,null);
        },plan==null?request.get("routeSpec"):plan);
        if(plan!=null && !SecurityUtils.getUserId().equals(created.getCreatedBy())) access.readBusiness(created.getWorkorderId());
        Map<String,Object> result=readData(created.getWorkorderId(),false);
        if(intake!=null) result.put("intakeReceipt",intake.record(created.getWorkorderId(),"MATCHED",null,null));
        return result;
    }
    public Map<String,Object> detail(Long id) { access.readBusiness(id); return readData(id,false); }
    public Map<String,Object> productionSheet(Long id) {
        access.readBusiness(id); access.permission("mes:order:print");
        if(jdbc.queryForObject("SELECT COUNT(*) FROM pro_workorder_artwork WHERE workorder_id=? AND status='READY'",Integer.class,PartialRework.rootId(jdbc,id))>0) access.permission("mes:order:artwork:read");
        return readData(id,true);
    }
    private Map<String,Object> readData(Long id,boolean print) {
        Map<String,Object> row=row(id,false), result=new LinkedHashMap<>();
        result.put("workorderId",id); result.put("serialNo",serial(row.get("serial_no")));
        Map<String,Object> batch=PartialRework.batch(jdbc,id);
        boolean partialChild=batch.get("parentOrderId")!=null;
        result.put("partialChild",partialChild);
        if(partialChild) {
            result.put("rootOrderId",batch.get("rootOrderId"));
            result.put("rootSerialNo",batch.get("rootSerialNo"));
            result.put("batchCode",batch.get("batchCode"));
        }
        result.put("orderNo",row.get("workorder_code")); result.put("dataVersion",row.get("data_version"));
        result.put("productionSheetVersion",row.get("production_sheet_version"));
        result.put("productionSheet",project(row,OrderFields.SHEET));
        if(!print) result.put("orderInfo",project(row,OrderFields.INFO));
        result.put("quantitySpecified",Boolean.TRUE.equals(row.get("quantity_specified")) || "1".equals(String.valueOf(row.get("quantity_specified"))));
        List<Map<String,Object>> flows=jdbc.queryForList("SELECT flow_id,qr_payload,flow_status,template_version FROM badge_order_flow WHERE workorder_id=?",id);
        if(!flows.isEmpty()) result.put("templateVersion",flows.get(0).get("template_version"));
        List<Map<String,Object>> historical=jdbc.queryForList("SELECT progress_version,artwork_missing FROM history_order_source WHERE workorder_id=?",id);
        if((!flows.isEmpty()||!historical.isEmpty())&&!Boolean.TRUE.equals(result.get("quantitySpecified"))) ((Map<?,?>)result.get("productionSheet")).remove("quantity");
        result.put("legacy",flows.isEmpty());
        try {
            result.put("qrPayload",flows.isEmpty()?null:flow.printPayload((String)row.get("workorder_code"),(String)flows.get(0).get("qr_payload")));
        } catch (com.forgeflow.common.exception.ServiceException ex) {
            result.put("qrPayload",null);
            result.put("qrWarning",ex.getMessage());
        }
        if(!print) {
            result.put("status",row.get("status")); result.put("flowStatus",flows.isEmpty()?null:flows.get(0).get("flow_status"));
            result.put("createdAt",row.get("create_time")); result.put("updatedAt",row.get("update_time"));
            List<String> permissions=access.allowed();
            if(partialProductionLocked(id)) permissions.removeAll(Arrays.asList("mes:pro:workorder:edit","mes:order:edit:production","mes:order:artwork:upload","mes:order:artwork:remove"));
            if(partialChild) permissions.remove("mes:order:finance:edit");
            result.put("permissions",permissions);
            if(!historical.isEmpty()) {
                Map<String,Object> h=historical.get(0),progress=new LinkedHashMap<>();
                progress.put("version",h.get("progress_version"));progress.put("artworkMissing",Boolean.TRUE.equals(h.get("artwork_missing"))||"1".equals(String.valueOf(h.get("artwork_missing")))); result.put("historicalProgress",progress);
            }
            Object sourceId=row.get("reorder_source_id");
            if(sourceId!=null) {
                List<Map<String,Object>> src=jdbc.queryForList("SELECT workorder_id,serial_no,workorder_code FROM pro_workorder WHERE workorder_id=?",sourceId);
                if(!src.isEmpty() && access.canReadExisting(((Number)sourceId).longValue())) {
                    result.put("reorderSourceId",((Number)sourceId).longValue());
                    result.put("reorderSource",orderLink(src.get(0)));
                }
            }
            List<Map<String,Object>> reorders=jdbc.queryForList("SELECT workorder_id,serial_no,workorder_code FROM pro_workorder WHERE reorder_source_id=? ORDER BY workorder_id DESC",id);
            if(!reorders.isEmpty()) {
                List<Map<String,Object>> items=new ArrayList<>();
                for(Map<String,Object> r:reorders) {
                    if(access.canReadExisting(((Number)r.get("workorder_id")).longValue())) items.add(orderLink(r));
                }
                if(!items.isEmpty()) result.put("reorders",items);
            }
        }
        if(!print) execution.detail(id,result);
        if(print && access.has("mes:order:artwork:read")) {
            long root=PartialRework.rootId(jdbc,id);
            boolean managed=jdbc.queryForObject("SELECT COUNT(*) FROM mes_order_execution WHERE workorder_id=?",Integer.class,root)>0;
            result.put("artworks",managed?reorderArtworkRows(root):artworkRows(root));
        } else result.put("artworks",access.has("mes:order:artwork:read")?artworkRows(id):Collections.emptyList());
        return result;
    }
    private static Map<String,Object> orderLink(Map<String,Object> row) {
        Map<String,Object> link=new LinkedHashMap<>();
        link.put("workorderId",row.get("workorder_id"));
        link.put("serialNo",serial(row.get("serial_no")));
        link.put("orderNo",row.get("workorder_code"));
        return link;
    }
    public List<Map<String,Object>> artworkRows(Long id) {
        return jdbc.queryForList("SELECT artwork_id AS artworkId,original_name AS originalName,mime_type AS mimeType,size_bytes AS sizeBytes,"+
            "width_px AS widthPx,height_px AS heightPx,sort_order AS sortOrder,caption,created_at AS createdAt FROM pro_workorder_artwork "+
            "WHERE workorder_id=? AND status='READY' ORDER BY sort_order,artwork_id",PartialRework.rootId(jdbc,id));
    }
    public Map<String,Object> resolve(String value) {
        Long number=parseSerial(value);
        List<Long> ids=jdbc.queryForList("SELECT workorder_id FROM pro_workorder WHERE serial_no=?",Long.class,number);
        if(ids.isEmpty()) throw new ServiceException("流水号不存在",404);
        return detail(ids.get(0));
    }
    public Map<String,Long> resolveLegacy(String orderNo) {
        if(orderNo==null || orderNo.trim().isEmpty() || orderNo.length()>64)
            throw OrderFields.bad("请提供完整的工单编号");
        List<Map<String,Object>> matches=jdbc.queryForList(
            "SELECT w.workorder_id,w.workorder_code,f.workorder_id AS flow_id FROM pro_workorder w "+
            "LEFT JOIN badge_order_flow f ON f.workorder_id=w.workorder_id WHERE w.workorder_code=? LIMIT 2",orderNo);
        // 数据库排序规则可能忽略大小写。原编号须逐字一致，且已有流程的订单只能走流程入口。
        if(matches.size()!=1 || !orderNo.equals(matches.get(0).get("workorder_code")) || matches.get(0).get("flow_id")!=null)
            throw new ServiceException("无法唯一定位旧订单，请核对编号或改用流水号",404);
        Long id=((Number)matches.get(0).get("workorder_id")).longValue();
        access.readBusiness(id);
        return Collections.singletonMap("workorderId",id);
    }
    public Map<String,Object> reorderDraft(Long id) {
        access.read(id); access.permission("mes:pro:workorder:add");
        requireCompleted(id);
        Map<String,Object> row=row(id,false),result=new LinkedHashMap<>();
        Map<String,Object> source=new LinkedHashMap<>();
        source.put("workorderId",id); source.put("serialNo",serial(row.get("serial_no"))); source.put("orderNo",row.get("workorder_code"));
        source.put("designNo",row.get("design_no")); source.put("productName",row.get("product_name"));
        result.put("source",source);
        Map<String,Object> sheet=project(row,OrderFields.SHEET);
        sheet.put("quantity",null); sheet.put("requestDate",null); sheet.put("orderDate",null); sheet.put("businessOrderType","续订");
        result.put("sheet",sheet);
        Map<String,Object> routeSpec=null;
        List<Map<String,Object>> routeRows=jdbc.queryForList("SELECT craft,material,needs_print,reuse_mould,mould_serial FROM mes_order_route WHERE workorder_id=?",id);
        if(!routeRows.isEmpty()) {
            Map<String,Object> r=routeRows.get(0);
            if(r.get("craft")!=null||r.get("material")!=null||r.get("needs_print")!=null) {
                routeSpec=new LinkedHashMap<>();
                routeSpec.put("craft",r.get("craft")==null?"":r.get("craft"));
                routeSpec.put("material",r.get("material")==null?"":r.get("material"));
                routeSpec.put("print",r.get("needs_print")==null?null:yes(r.get("needs_print")));
                boolean reuse=yes(r.get("reuse_mould"));
                routeSpec.put("reuse",reuse);
                if(reuse&&r.get("mould_serial")!=null) routeSpec.put("mouldSerial",r.get("mould_serial"));
                routeSpec.put("manual",true);
                routeSpec.put("extras",Collections.emptyList());
            }
        }
        result.put("routeSpec",routeSpec);
        boolean artworkRead=access.has("mes:order:artwork:read");
        result.put("artworks",artworkRead?reorderArtworkRows(id):Collections.emptyList());
        result.put("canCopyArtworks",artworkRead&&access.has("mes:order:artwork:upload"));
        return result;
    }
    private List<Map<String,Object>> reorderArtworkRows(Long id) {
        return jdbc.queryForList("SELECT artwork_id AS artworkId,original_name AS originalName,mime_type AS mimeType,size_bytes AS sizeBytes,"+
            "width_px AS widthPx,height_px AS heightPx,sort_order AS sortOrder,caption,created_at AS createdAt FROM pro_workorder_artwork "+
            "WHERE workorder_id=? AND status='READY' AND (caption IS NULL OR caption<>'进度识别照片')"+
            OrderArtworkService.CURRENT_ART+" ORDER BY sort_order,artwork_id",id);
    }
    private void requireCompleted(Long id) {
        if(PartialRework.child(jdbc,id)) throw new ServiceException("内部生产批次请通过原订单办理续订",409);
        List<String> statuses=jdbc.queryForList("SELECT "+OrderListStatus.CURRENT+" FROM pro_workorder w "+
            "LEFT JOIN badge_order_flow f ON f.workorder_id=w.workorder_id WHERE w.workorder_id=?",String.class,id);
        if(statuses.isEmpty()) throw new ServiceException("来源订单不存在",404);
        if(!COMPLETED_STATUSES.contains(statuses.get(0))) throw new ServiceException("只能对已完成订单办理续订",409);
    }
    private static Long optionalId(Object value) {
        if(value==null) return null;
        if(!(value instanceof Number)) throw OrderFields.bad("续订来源订单无效");
        Number number=(Number)value;
        long id=number.longValue();
        if(id<=0 || number.doubleValue()!=id) throw OrderFields.bad("续订来源订单无效");
        return id;
    }
    private static boolean yes(Object value) { return Boolean.TRUE.equals(value)||"1".equals(String.valueOf(value)); }
    private static String containsPattern(String value) {
        return "%" + value.replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%";
    }

    private static Long positiveId(String value) {
        if (value == null || !value.matches("[0-9]{1,19}")) return null;
        try {
            long number = Long.parseLong(value);
            return number > 0 ? number : null;
        } catch (NumberFormatException tooLarge) {
            // A numeric PO may exceed the range of a serial number.
            return null;
        }
    }

    private static Long filterKeyword(String keyword, StringBuilder where, List<Object> values) {
        String term = keyword == null ? "" : keyword.trim();
        if (term.isEmpty()) return null;
        if (term.codePointCount(0, term.length()) > 128) throw OrderFields.bad("流水号或 PO 最多 128 个字");
        Long serial = positiveId(term);
        where.append(" AND (");
        if (serial != null) {
            where.append("w.serial_no=? OR ");
            values.add(serial);
        }
        where.append("w.purchase_order_no LIKE ? ESCAPE '!')");
        values.add(containsPattern(term));
        return serial;
    }

    private void filterCustomer(String customerId, StringBuilder where, List<Object> values) {
        if (!nonblank(customerId)) return;
        Long id = positiveId(customerId);
        if (id == null) throw OrderFields.bad("客户词条编号无效");
        Set<String> names = OrderDictService.customerKeys(jdbc, id);
        where.append(" AND TRIM(w.client_code) IN (")
            .append(String.join(",", Collections.nCopies(names.size(), "?"))).append(")");
        values.addAll(names);
    }

    public Map<String,Object> page(Map<String,String> query) {
        access.permission("mes:pro:workorder:list");
        Set<String> permitted=new HashSet<>(Arrays.asList("pageNum","pageSize","keyword","customerId","serialNo","designNo","clientCode","purchaseOrderNo","productName","businessOrderType","status","displayStatus","departmentId","orderFrom","orderTo","dueFrom","dueTo","sort","direction"));
        for(String key:query.keySet()) if(!permitted.contains(key)) throw OrderFields.bad("不支持的查询条件："+key);
        int page=positive(query.get("pageNum"),1,1000000), size=positive(query.get("pageSize"),30,100);
        StringBuilder where=new StringBuilder(" WHERE COALESCE(w.parent_id,0)=0"); List<Object> values=new ArrayList<>();
        Long exactSerial = filterKeyword(query.get("keyword"), where, values);
        filterCustomer(query.get("customerId"), where, values);
        if(nonblank(query.get("serialNo"))) { where.append(" AND w.serial_no=?"); values.add(parseSerial(query.get("serialNo"))); }
        for(String key:Arrays.asList("designNo","clientCode","purchaseOrderNo","productName")) if(nonblank(query.get(key))) {
            String v=query.get(key); if(v.length()>255) throw OrderFields.bad("查询条件过长");
            String col=OrderFields.SHEET.containsKey(key)?OrderFields.SHEET.get(key):OrderFields.INFO.get(key);
            where.append(" AND w.").append(col).append(" LIKE ? ESCAPE '!'"); values.add(containsPattern(v));
        }
        if(nonblank(query.get("businessOrderType"))) { where.append(" AND w.business_order_type=?"); values.add(query.get("businessOrderType")); }
        if(nonblank(query.get("status"))) { where.append(" AND ").append(OrderListStatus.CURRENT).append("=?"); values.add(query.get("status")); }
        where.append(OrderListStatus.filter(query.get("displayStatus"),values));
        if(nonblank(query.get("departmentId"))) { where.append(" AND EXISTS(SELECT 1 FROM badge_order_stage s WHERE s.workorder_id=w.workorder_id AND s.workshop_id=? AND s.stage_id=f.current_stage_id)"); values.add(parseSerial(query.get("departmentId"))); }
        for(String key:Arrays.asList("orderFrom","orderTo","dueFrom","dueTo")) if(nonblank(query.get(key))) {
            String field=key.startsWith("order")?"orderDate":"requestDate";
            OrderFields.validate(Collections.singletonMap(field,query.get(key)),OrderFields.SHEET);
            where.append(" AND w.").append(key.startsWith("order")?"order_date":"request_date").append(key.endsWith("From")?">=?":"<DATE_ADD(?,INTERVAL 1 DAY)"); values.add(query.get(key));
        }
        Map<String,String> sorts=new HashMap<>(); sorts.put("serialNo","w.serial_no"); sorts.put("designNo","w.design_no"); sorts.put("orderDate","w.order_date"); sorts.put("requestDate","w.request_date"); sorts.put("productName","w.product_name"); sorts.put("clientCode","w.client_code"); sorts.put("quantity","w.quantity");
        String sort=query.getOrDefault("sort","serialNo"),direction=query.getOrDefault("direction","desc");
        if(!sorts.containsKey(sort) || !("asc".equals(direction)||"desc".equals(direction))) throw OrderFields.bad("排序字段无效");
        String from=" FROM pro_workorder w LEFT JOIN badge_order_flow f ON f.workorder_id=w.workorder_id LEFT JOIN history_order_source hs ON hs.workorder_id=w.workorder_id";
        long total=jdbc.queryForObject("SELECT COUNT(*)"+from+where,values.toArray(),Long.class);
        String select="SELECT w.*,f.qr_payload,f.flow_status,"+OrderListStatus.CURRENT+" AS display_status,hs.workorder_id AS history_id,"+
            OrderListStatus.DUE_IN_DAYS+" AS due_in_days,"+
            "(SELECT COUNT(*) FROM pro_workorder_artwork a WHERE a.workorder_id=w.workorder_id AND a.status='READY') AS artwork_count";
        String priority = "";
        if (exactSerial != null) {
            priority = "(w.serial_no=?) DESC,";
            values.add(exactSerial);
        }
        values.add(size); values.add((page-1)*size);
        List<Map<String,Object>> records=jdbc.queryForList(select+from+where+" ORDER BY "+priority+"w.serial_no IS NULL,"+sorts.get(sort)+" "+direction+",w.workorder_id DESC LIMIT ? OFFSET ?",values.toArray());
        List<Map<String,Object>> rows=new ArrayList<>();
        for(Map<String,Object> row:records) {
            Map<String,Object> item=project(row,OrderFields.SHEET); item.putAll(project(row,OrderFields.INFO));
            item.put("workorderId",row.get("workorder_id")); item.put("serialNo",serial(row.get("serial_no"))); item.put("orderNo",row.get("workorder_code"));
            item.put("status",row.get("status")); item.put("flowStatus",row.get("flow_status")); item.put("displayStatus",row.get("display_status"));
            item.put("dueInDays",row.get("due_in_days"));
            boolean historical=row.get("history_id")!=null;
            item.put("historicalImport",historical);
            if(historical&&!Boolean.TRUE.equals(row.get("quantity_specified"))&&!"1".equals(String.valueOf(row.get("quantity_specified"))))item.put("quantity",null);
            if(access.has("mes:order:artwork:read")) item.put("artworkCount",row.get("artwork_count"));
            if(access.has("mes:order:finance:read")) item.put("finance",financeData(((Number)row.get("workorder_id")).longValue()));
            rows.add(item);
        }
        Map<String,Object> result=new LinkedHashMap<>();result.put("rows",rows);result.put("total",total);result.put("pageNum",page);result.put("pageSize",size);return result;
    }
    public Map<String,Object> update(Long id,Map<String,Object> request) {
        access.read(id); access.permission("mes:pro:workorder:edit");
        OrderFields.keys(request,"operationId","expectedDataVersion","productionSheet","orderInfo","reason");
        String op=BadgeOrderFlowService.normalizeOperation((String)request.get("operationId"));
        long expected=OrderFields.version(request.get("expectedDataVersion"));
        Map<String,Object> sheet=OrderFields.validate(request.get("productionSheet"),OrderFields.SHEET),info=OrderFields.validate(request.get("orderInfo"),OrderFields.INFO);
        String reason=reason(request.get("reason"));
        Map<String,Object> body=new TreeMap<>();body.put("productionSheet",sheet);body.put("orderInfo",info);body.put("expectedDataVersion",expected);body.put("reason",reason);
        String hash=OrderFields.hash(body);
        return transaction.execute(status -> {
            List<Map<String,Object>> f=jdbc.queryForList("SELECT flow_id,flow_status,template_version FROM badge_order_flow WHERE workorder_id=? FOR UPDATE",id);
            Map<String,Object> before=row(id,true);
            Long replay=replay(id,op,"DATA",hash); if(replay!=null) return saved(id,replay,"dataVersion");
            boolean planned=!f.isEmpty() && "explicit-v1".equals(f.get(0).get("template_version"));
            if(planned && !sheet.isEmpty()) {
                Map<String,Object> previous=project(before,OrderFields.SHEET);
                for (String key:sheet.keySet()) {
                    String old=Objects.toString(previous.get(key),"");
                    String next=Objects.toString(sheet.get(key),"");
                    if ("quantity".equals(key) && !next.isEmpty() && !old.isEmpty() && new BigDecimal(next).compareTo(new BigDecimal(old))==0) continue;
                    if (!next.equals(old)) throw new ServiceException("请通过生产单变更申请核对图稿、数量及工序，普通备注可单独保存",409);
                }
                sheet.clear();
            }
            if(!sheet.isEmpty() && !f.isEmpty() && Arrays.asList("SHIPPED","CLOSED","CANCELED").contains(f.get(0).get("flow_status")))
                throw new ServiceException("已发货、关闭或撤销的生产单不能改写，请保留原记录",409);
            if(partialProductionLocked(id)) throw new ServiceException("部分返工批次正在流转，请待全部批次汇总后再修改生产资料",409);
            if(f.isEmpty()&&!historicalOrder(id)) throw new ServiceException("旧订单仅允许读取；请保留原业务处理流程",409);
            if(((Number)before.get("data_version")).longValue()!=expected) throw new ServiceException("订单资料版本已改变，请刷新并比较后重新确认",409);
            if(!sheet.isEmpty() && jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow_event WHERE workorder_id=? AND event_type='RECEIVED_STARTED'",Integer.class,id)>0) {
                access.permission("mes:order:edit:production"); if(reason==null||reason.trim().isEmpty()) throw OrderFields.bad("生产已开始，修改生产单必须填写原因");
            }
            updateFields("pro_workorder",id,sheet,OrderFields.SHEET);updateFields("pro_workorder",id,info,OrderFields.INFO);
            if(planned && !info.isEmpty()) refreshContentHash(id);
            if(sheet.containsKey("quantity")) jdbc.update("UPDATE pro_workorder SET quantity_specified=? WHERE workorder_id=?",sheet.get("quantity")!=null?1:0,id);
            if(!f.isEmpty() && "multi-v1".equals(f.get(0).get("template_version"))) {
                if(sheet.containsKey("quantity") && (sheet.get("quantity")==null ||
                    new java.math.BigDecimal(before.get("quantity").toString()).compareTo(new java.math.BigDecimal(sheet.get("quantity").toString()))!=0))
                    throw new ServiceException("已生成生产路线，修改数量会影响现有批次，请联系主管核对",409);
                if(Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_order_route r JOIN mes_route_source_v v USING(workorder_id) "+
                    "WHERE workorder_id=? AND ((v.material IS NOT NULL AND r.material<>v.material) OR (v.craft IN ('烤漆','仿珐琅') AND v.craft<>r.craft)))",
                    Boolean.class,id))) throw new ServiceException("工艺或材料与现有路线不一致，请核对后再保存",409);
            }
            if(jdbc.update("UPDATE pro_workorder SET data_version=data_version+1,update_by=?,update_time=NOW() WHERE workorder_id=? AND data_version=?",SecurityUtils.getUsername(),id,expected)!=1) throw new ServiceException("资料版本冲突",409);
            Map<String,Object> old=new LinkedHashMap<>();old.put("productionSheet",project(before,OrderFields.SHEET));old.put("orderInfo",project(before,OrderFields.INFO));
            receipt(id,op,"DATA",hash,expected+1,old,body,reason);
            return saved(id,expected+1,"dataVersion");
        });
    }
    private boolean partialProductionLocked(long id) {
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_partial_rework_batch WHERE workorder_id=? AND (parent_order_id IS NOT NULL OR state='SPLIT'))",Boolean.class,id));
    }
    public Map<String,Object> finance(Long id) { access.read(id);access.permission("mes:order:finance:read");return financeData(id); }
    private Map<String,Object> financeData(Long id) {
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT * FROM pro_workorder_finance WHERE workorder_id=?",id);
        Map<String,Object> result=project(rows.isEmpty()?Collections.emptyMap():rows.get(0),OrderFields.FINANCE);
        result.put("financeVersion",rows.isEmpty()?0:rows.get(0).get("finance_version")); return result;
    }
    public Map<String,Object> updateFinance(Long id,Map<String,Object> request) {
        access.read(id);access.permission("mes:order:finance:edit");
        OrderFields.keys(request,"operationId","expectedFinanceVersion","fields");
        String op=BadgeOrderFlowService.normalizeOperation((String)request.get("operationId"));long expected=OrderFields.version(request.get("expectedFinanceVersion"));
        Map<String,Object> fields=OrderFields.validate(request.get("fields"),OrderFields.FINANCE),body=new TreeMap<>();body.put("fields",fields);body.put("expectedFinanceVersion",expected);String hash=OrderFields.hash(body);
        return transaction.execute(status -> {
            if(PartialRework.child(jdbc,id)) throw new ServiceException("内部生产批次请通过原订单办理财务操作",409);
            row(id,true);
            Long replay=replay(id,op,"FINANCE",hash);if(replay!=null)return saved(id,replay,"financeVersion");
            if(jdbc.queryForObject("SELECT COUNT(*) FROM badge_order_flow WHERE workorder_id=?",Integer.class,id)==0&&!historicalOrder(id)) throw new ServiceException("旧订单仅允许读取",409);
            jdbc.update("INSERT IGNORE INTO pro_workorder_finance(workorder_id) VALUES (?)",id);
            Map<String,Object> before=financeData(id);
            if(((Number)before.get("financeVersion")).longValue()!=expected)throw new ServiceException("财务资料版本已改变，请刷新后重新确认",409);
            updateFields("pro_workorder_finance",id,fields,OrderFields.FINANCE);
            jdbc.update("UPDATE pro_workorder_finance SET finance_version=finance_version+1,updated_by=?,updated_at=NOW() WHERE workorder_id=?",SecurityUtils.getUserId(),id);
            receipt(id,op,"FINANCE",hash,expected+1,before,fields,null);return saved(id,expected+1,"financeVersion");
        });
    }
    private boolean historicalOrder(Long id) { return jdbc.queryForObject("SELECT COUNT(*) FROM history_order_source WHERE workorder_id=?",Integer.class,id)>0; }
    private Map<String,Object> row(Long id,boolean lock) {
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT * FROM pro_workorder WHERE workorder_id=?"+(lock?" FOR UPDATE":""),id);
        if(rows.isEmpty())throw new ServiceException("订单不存在",404);return rows.get(0);
    }
    private void initializeOrderFields(Long id,Map<String,Object> sheet,Map<String,Object> info,Long sourceId) {
        List<String> sets=new ArrayList<>();List<Object> values=new ArrayList<>();
        appendFields(sets,values,sheet,OrderFields.SHEET);
        appendFields(sets,values,info,OrderFields.INFO);
        sets.add("quantity_specified=?");values.add(sheet.get("quantity")!=null?1:0);
        sets.add("production_sheet_version='A4-P-v1'");
        if(sourceId!=null) {sets.add("reorder_source_id=?");values.add(sourceId);}
        if(writeFields("pro_workorder",id,sets,values)!=1) throw new IllegalStateException("新工单资料未写入");
    }
    void updateFields(String table,Long id,Map<String,Object> fields,Map<String,String> columns) {
        if(fields.isEmpty())return;
        List<String> sets=new ArrayList<>();List<Object> values=new ArrayList<>();
        appendFields(sets,values,fields,columns);
        writeFields(table,id,sets,values);
    }
    private static void appendFields(List<String> sets,List<Object> values,Map<String,Object> fields,Map<String,String> columns) {
        fields.forEach((key,value)->{sets.add(columns.get(key)+"=?"); values.add("quantity".equals(key)&&value==null?0:value);});
    }
    private int writeFields(String table,Long id,List<String> sets,List<Object> values) {
        values.add(id);
        return jdbc.update("UPDATE "+table+" SET "+String.join(",",sets)+" WHERE workorder_id=?",values.toArray());
    }
    private Long replay(Long id,String op,String type,String hash) {
        List<Map<String,Object>> rows=jdbc.queryForList("SELECT * FROM pro_workorder_change_operation WHERE workorder_id=? AND operation_id=?",id,op);
        if(rows.isEmpty())return null;Map<String,Object> r=rows.get(0);
        if(!Objects.equals(r.get("request_hash"),hash)||!Objects.equals(r.get("action_name"),type)||((Number)r.get("actor_user_id")).longValue()!=SecurityUtils.getUserId())throw new ServiceException("相同 operationId 的操作内容不一致",409);
        return ((Number)r.get("result_version")).longValue();
    }
    private void receipt(Long id,String op,String type,String hash,long version,Object before,Object after,String reason) {
        jdbc.update("INSERT INTO pro_workorder_change_operation(workorder_id,operation_id,actor_user_id,action_name,request_hash,result_version,before_json,after_json,reason,created_at) VALUES (?,?,?,?,?,?,?,?,?,NOW())",id,op,SecurityUtils.getUserId(),type,hash,version,OrderFields.json(before),OrderFields.json(after),reason);
    }
    private static Map<String,Object> saved(Long id,long version,String name) { Map<String,Object> result=new LinkedHashMap<>();result.put("workorderId",id);result.put(name,version);return result; }
    void refreshContentHash(long id) {
        Map<String,Object> current=row(id,false);
        String spec=jdbc.queryForObject("SELECT spec_json FROM mes_order_execution WHERE workorder_id=?",String.class,id);
        ExecutionPlan p=new ExecutionPlan(ExecutionRegistry.map("execution",ExecutionRegistry.parse(spec,Map.class),
            "productionSheet",project(current,OrderFields.SHEET),"orderInfo",project(current,OrderFields.INFO),"reorderSourceId",current.get("reorder_source_id")));
        jdbc.update("UPDATE mes_order_execution SET content_hash=? WHERE workorder_id=?",p.contentHash(),id);
    }
    static Map<String,Object> project(Map<String,Object> row,Map<String,String> columns) {
        Map<String,Object> result=new LinkedHashMap<>(); columns.forEach((key,col)->{
            Object value=row.get(col);
            if(value instanceof BigDecimal)value=((BigDecimal)value).toPlainString();
            if(("requestDate".equals(key)||"orderDate".equals(key)) && value!=null)value=value.toString().substring(0,10);
            result.put(key,value);
        }); return result;
    }
    private static String serial(Object value) { return value==null?null:String.format(Locale.ROOT,"%06d",((Number)value).longValue()); }
    private static Long parseSerial(String value) {
        Long serial = positiveId(value);
        if (serial == null) throw OrderFields.bad("流水号格式无效");
        return serial;
    }
    private static int positive(String v,int fallback,int max) { if(v==null)return fallback;try{int n=Integer.parseInt(v);if(n<1||n>max)throw new IllegalArgumentException();return n;}catch(Exception e){throw OrderFields.bad("分页参数无效");} }
    private static boolean nonblank(String value) { return value!=null&&!value.isEmpty(); }
    private static String reason(Object value) { if(value==null)return null;if(!(value instanceof String)||((String)value).length()>1000)throw OrderFields.bad("修改原因无效");return (String)value; }
}
