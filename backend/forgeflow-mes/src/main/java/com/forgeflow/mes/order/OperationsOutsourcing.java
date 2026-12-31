package com.forgeflow.mes.order;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.*;

import static com.forgeflow.mes.order.ExecutionRegistry.map;
import static com.forgeflow.mes.order.WorkshopTime.local;

/** Each outbound balance appears once. Receipts and checks are aggregated independently. */
final class OperationsOutsourcing {
    private static final ObjectMapper JSON=new ObjectMapper();
    private final JdbcTemplate db;
    private final Long order;
    private final String first,end;
    private final List<Object> args=new ArrayList<>();

    OperationsOutsourcing(JdbcTemplate db,Long order,String first,String end) {
        this.db=db;this.order=order;this.first=first;this.end=end;
    }

    private String filter(String id,String time,boolean factory) {
        if(order!=null) {
            args.add(order);
            return id+"=?";
        }
        args.add(first);args.add(end);
        String mark=factory?"?":WorkshopTime.MIDNIGHT;
        return time+">="+mark+" AND "+time+"<"+mark;
    }

    private List<Map<String,Object>> route() {
        args.clear();
        // Only descend through in-house repairs. A return to a supplier starts a new outbound batch.
        String sql="WITH RECURSIVE sent AS (SELECT l.lot_id,l.stage_id,l.workorder_id,l.attempt_no,l.phase,l.revision,l.sample_round,"+
            "l.round_no,l.initial_qty,l.quantity,l.created_at,l.supplier,s.workshop_code_snapshot code FROM mes_route_lot l "+
            "JOIN badge_order_stage s ON s.stage_id=l.stage_id AND s.workorder_id=l.workorder_id "+
            "WHERE l.state='OUTSIDE' AND s.workshop_code_snapshot IN ('FORGEFLOW-N025','FORGEFLOW-N009','FORGEFLOW-N017') AND "+
            filter("l.workorder_id","l.created_at",false)+"), "+
            "trail AS (SELECT b.lot_id root,b.workorder_id,b.stage_id,b.attempt_no,b.phase,b.lot_id FROM sent b "+
            "UNION ALL SELECT t.root,t.workorder_id,t.stage_id,t.attempt_no,t.phase,l.lot_id FROM trail t "+
            "JOIN mes_route_lot l ON l.parent_id=t.lot_id AND l.workorder_id=t.workorder_id AND l.stage_id=t.stage_id "+
            "AND l.attempt_no=t.attempt_no AND l.phase=t.phase AND l.state IN ('WAIT_CHECK','DEFECT','REPAIRING')), "+
            "receipts AS (SELECT b.lot_id,SUM(r.initial_qty) got,MIN(r.created_at) firstAt,MAX(r.created_at) lastAt,"+
            "COUNT(*) signs,GROUP_CONCAT(r.lot_id ORDER BY r.lot_id) receiptIds FROM sent b JOIN mes_route_lot r "+
            "ON r.parent_id=b.lot_id AND r.workorder_id=b.workorder_id AND r.stage_id=b.stage_id AND r.attempt_no=b.attempt_no "+
            "AND r.phase=b.phase AND r.state='WAIT_CHECK' GROUP BY b.lot_id), "+
            "checks AS (SELECT t.root,q.id,q.round_no,q.quantity,q.rejected,q.disposition,q.status,"+
            "CASE WHEN duty.stage_id=t.stage_id THEN 'SUPPLIER' WHEN duty.workshop_code_snapshot NOT IN "+
            "('FORGEFLOW-N025','FORGEFLOW-N009','FORGEFLOW-N017') THEN 'INTERNAL' END fault "+
            "FROM trail t JOIN mes_route_lot r ON r.lot_id=t.lot_id AND r.state='WAIT_CHECK' "+
            "JOIN mes_quality_check q ON q.stage_id=t.stage_id AND q.attempt_no=t.attempt_no AND q.origin='LOT' "+
            "AND q.batch_key=CONCAT('B',r.lot_id) LEFT JOIN mes_route_lot d ON d.parent_id=r.lot_id AND d.check_id=q.id "+
            "AND d.state='DEFECT' AND d.workorder_id=t.workorder_id LEFT JOIN mes_route_lot h ON h.parent_id=d.lot_id "+
            "AND h.workorder_id=t.workorder_id AND h.state IN ('OUTSIDE','LOSS','REPAIRING') "+
            "LEFT JOIN mes_route_movement m ON m.lot_id=h.lot_id AND m.workorder_id=t.workorder_id AND m.action IN ('DISPOSE','JUDGE') "+
            "LEFT JOIN badge_order_stage duty ON duty.workorder_id=t.workorder_id AND duty.stage_id="+
            "CAST(JSON_UNQUOTE(JSON_EXTRACT(m.request_json,'$.responsibleStageId')) AS UNSIGNED)), "+
            "qc AS (SELECT root,"+qualityFields("q")+" FROM checks q GROUP BY root) "+
            "SELECT 'LOT' source,b.lot_id sourceId,b.workorder_id orderId,b.stage_id stageId,b.attempt_no attempt,b.revision,b.phase,"+
            "b.sample_round sampleRound,b.round_no AS `round`,b.supplier,"+
            "CASE b.code WHEN 'FORGEFLOW-N025' THEN 'ALLOY' WHEN 'FORGEFLOW-N009' THEN 'PLATING' ELSE 'PRINT' END kind,"+
            "b.initial_qty sent,b.quantity pending,COALESCE(r.got,0) received,COALESCE(r.signs,0) signs,r.receiptIds,"+
            time(local("b.created_at"),"sentAt")+","+time(local("r.firstAt"),"firstAt")+","+time(local("r.lastAt"),"receivedAt")+
            ",qc.* FROM sent b LEFT JOIN receipts r ON r.lot_id=b.lot_id LEFT JOIN qc ON qc.root=b.lot_id "+
            // Withdrawing an intact delivery leaves no receipt and no outstanding balance.
            "WHERE b.quantity>0 OR r.got>0";
        return db.queryForList(sql,args.toArray());
    }

    private static String qualityFields(String q) {
        String pending="(COALESCE("+q+".disposition,'') NOT IN ('REWORK','REPAIR','RETURN','SCRAP') "+
            "OR ("+q+".disposition='SCRAP' AND "+q+".status<>'CLOSED'))";
        return "GROUP_CONCAT("+q+".id ORDER BY "+q+".id) checkIds,"+
            reviewFacts(q+".id",q+".rejected",q+".fault IS NULL")+
            "SUM(IF("+q+".round_no=1,"+q+".quantity,0)) inspected,"+
            "SUM(IF("+q+".round_no=1,"+q+".quantity-"+q+".rejected,0)) passed,"+
            "SUM(IF("+q+".round_no>1,"+q+".quantity,0)) rechecked,"+
            "SUM(IF("+q+".round_no>1,"+q+".quantity-"+q+".rejected,0)) recheckPassed,"+
            "SUM(IF("+q+".round_no=1 AND "+q+".disposition IN ('REWORK','REPAIR','RETURN'),"+q+".rejected,0)) reworked,"+
            "SUM(IF("+q+".round_no=1 AND "+pending+","+q+".rejected,0)) undecided,"+
            "SUM(IF("+pending+","+q+".rejected,0)) pendingDisposition,"+
            "SUM("+q+".rejected) rejected,SUM(IF("+q+".fault='SUPPLIER',"+q+".rejected,0)) supplierFault,"+
            "SUM(IF("+q+".fault='INTERNAL',"+q+".rejected,0)) internalFault";
    }

    // GROUP_CONCAT is length-limited. Use the complete identities and quantities for review, not the display list.
    private static String reviewFacts(String id,String qty,String unassigned) {
        return "CAST(JSON_ARRAYAGG(IF(("+qty+")>0 AND "+unassigned+",CONCAT("+id+",':',"+qty+"),NULL)) AS CHAR) reviewFacts,";
    }

    private static String time(String expression,String key) {
        return "DATE_FORMAT("+expression+",'%Y-%m-%d %H:%i:%s') "+key;
    }

    private List<Map<String,Object>> plating() {
        args.clear();
        String sql="WITH lots AS (SELECT 'PLATING' source,l.dispatch_line_id sourceId,l.dispatch_line_id lineId,"+
            "l.workorder_id orderId,l.stage_id stageId,l.stage_attempt_no attempt,d.dispatch_no dispatchNo,d.supplier_name supplier,"+
            "l.sent_quantity sent,"+PlatingService.FIRST_PENDING+" pending,d.sent_at sentTime,d.expected_return_at dueTime "+
            "FROM mes_plating_dispatch d JOIN mes_plating_dispatch_line l ON l.dispatch_id=d.dispatch_id WHERE l.is_remake=0 AND "+
            filter("l.workorder_id","d.sent_at",true)+
            " UNION ALL SELECT 'REPLATE',p.replate_dispatch_id,l.dispatch_line_id,l.workorder_id,l.stage_id,l.stage_attempt_no,"+
            "d.dispatch_no,p.supplier_name,p.quantity,"+PlatingService.REPLATE_PENDING+",p.sent_at,p.expected_return_at "+
            "FROM mes_plating_replate_dispatch p JOIN mes_plating_return_line src ON src.return_line_id=p.source_return_line_id "+
            "JOIN mes_plating_dispatch_line l ON l.dispatch_line_id=src.dispatch_line_id JOIN mes_plating_dispatch d ON d.dispatch_id=l.dispatch_id "+
            "WHERE p.target_type IN ('ORIGINAL_SUPPLIER','OTHER_SUPPLIER') AND "+filter("l.workorder_id","p.sent_at",true)+"), "+
            "arrivals AS (SELECT b.source,b.sourceId,r.return_line_id,r.quantity,pr.received_at FROM lots b "+
            "JOIN mes_plating_dispatch_line x ON (x.dispatch_line_id=b.lineId OR (b.source='PLATING' AND x.remake_parent_line_id=b.lineId)) "+
            "AND x.workorder_id=b.orderId JOIN mes_plating_return_line r ON r.dispatch_line_id=x.dispatch_line_id AND "+
            "((b.source='PLATING' AND r.is_replate=0) OR (b.source='REPLATE' AND r.replate_dispatch_id=b.sourceId)) "+
            "JOIN mes_plating_return pr ON pr.return_id=r.return_id), "+
            "receipts AS (SELECT source,sourceId,SUM(quantity) received,COUNT(*) signs,MIN(received_at) firstAt,MAX(received_at) lastAt,"+
            "GROUP_CONCAT(return_line_id ORDER BY return_line_id) receiptIds FROM arrivals GROUP BY source,sourceId), "+
            "qc AS (SELECT a.source,a.sourceId,GROUP_CONCAT(i.inspection_id ORDER BY i.inspection_id) checkIds,"+
            reviewFacts("i.inspection_id","i.quantity-i.qualified_quantity","TRUE")+
            "SUM(i.quantity) inspected,SUM(i.qualified_quantity) passed,SUM(i.replate_quantity) reworked,"+
            "SUM(i.defect_quantity) undecided,SUM(i.quantity-i.qualified_quantity) rejected "+
            "FROM arrivals a JOIN mes_plating_inspection i ON i.return_line_id=a.return_line_id GROUP BY a.source,a.sourceId) "+
            "SELECT b.source,b.sourceId,b.orderId,b.stageId,b.attempt,b.dispatchNo,b.lineId,b.supplier,'PLATING' kind,"+
            "IF(b.source='PLATING',1,2) AS `round`,b.sent,b.pending,COALESCE(r.received,0) received,COALESCE(r.signs,0) signs,r.receiptIds,"+
            time("b.sentTime","sentAt")+","+time("b.dueTime","dueAt")+","+time("r.firstAt","firstAt")+","+time("r.lastAt","receivedAt")+
            ",q.checkIds,q.reviewFacts,q.rejected,IF(b.source='PLATING',q.inspected,0) inspected,IF(b.source='PLATING',q.passed,0) passed,"+
            "IF(b.source='PLATING',(SELECT CAST(JSON_ARRAYAGG(CONCAT(s.resolution_id,':',s.settled_quantity)) AS CHAR) "+
            "FROM mes_plating_shortage_resolution s WHERE s.dispatch_line_id=b.lineId AND s.resolution_type='CLOSE_SHORT'),NULL) shortageFacts,"+
            "IF(b.source='PLATING',q.reworked,0) reworked,IF(b.source='PLATING',q.undecided,0) undecided,q.undecided pendingDisposition,"+
            "IF(b.source='REPLATE',q.inspected,0) rechecked,IF(b.source='REPLATE',q.passed,0) recheckPassed "+
            "FROM lots b LEFT JOIN receipts r USING(source,sourceId) LEFT JOIN qc q USING(source,sourceId)";
        return db.queryForList(sql,args.toArray());
    }

    private List<Map<String,Object>> printing() {
        args.clear();
        // Legacy printing has one physical outbound per stage attempt. Never use the dispatcher's name.
        String sql="WITH sends AS (SELECT s.workorder_id realOrderId,COALESCE(part.root_order_id,s.workorder_id) orderId,"+
            "s.stage_id sourceId,m.attempt_no attempt,SUM(m.quantity) sent,MIN(m.recorded_at) sentTime,"+
            "(SELECT MIN(t.stage_id) FROM badge_order_stage t WHERE t.flow_id=s.flow_id AND t.seq_no>s.seq_no "+
            "AND t.workshop_code_snapshot='FORGEFLOW-N017' AND t.stage_status<>'SKIPPED') stageId "+
            "FROM mes_print_production_movement m JOIN badge_order_stage s ON s.stage_id=m.stage_id AND s.workorder_id=m.workorder_id "+
            "LEFT JOIN mes_partial_rework_batch part ON part.workorder_id=s.workorder_id "+
            "WHERE s.workshop_code_snapshot='FORGEFLOW-N016' AND "+filter("COALESCE(part.root_order_id,s.workorder_id)","m.recorded_at",false)+
            " GROUP BY s.stage_id,part.root_order_id,m.attempt_no), "+
            "receipts AS (SELECT b.sourceId,b.attempt,SUM(r.quantity) received,COUNT(*) signs,MIN(r.recorded_at) firstAt,MAX(r.recorded_at) lastAt "+
            "FROM sends b JOIN mes_print_production_movement r ON r.stage_id=b.stageId AND r.attempt_no=b.attempt "+
            "AND r.workorder_id=b.realOrderId GROUP BY b.sourceId,b.attempt), "+
            "qc AS (SELECT b.sourceId,b.attempt,"+qualityFields("q").replace("q.fault","NULL")+
            " FROM sends b JOIN mes_quality_check q ON q.stage_id=b.stageId AND q.attempt_no=b.attempt "+
            "AND q.origin NOT IN ('PENDING','REQUEST','CANCELED','LOT') AND q.batch_key LIKE 'RETURN-%' GROUP BY b.sourceId,b.attempt) "+
            "SELECT 'PRINT' source,'PRINT' kind,1 AS `round`,b.orderId,b.sourceId,b.stageId,b.attempt,b.sent,"+
            "IF(b.stageId IS NULL,NULL,b.sent-COALESCE(r.received,0)) pending,COALESCE(r.received,0) received,COALESCE(r.signs,0) signs,"+
            time(local("b.sentTime"),"sentAt")+","+time(local("r.firstAt"),"firstAt")+","+time(local("r.lastAt"),"receivedAt")+
            ",(SELECT IF(COUNT(DISTINCT a.person_id)=1,MIN(p.person_name),NULL) FROM mes_print_assignment a "+
            "JOIN mes_print_person p ON p.person_id=a.person_id JOIN mes_print_task t ON t.assignment_id=a.assignment_id "+
            "WHERE a.workorder_id=b.realOrderId AND t.task_status<>'SKIPPED' AND t.production_type<>'SAMPLE') supplier,"+
            "q.checkIds,q.reviewFacts,q.inspected,q.passed,q.rechecked,q.recheckPassed,q.reworked,q.undecided,q.pendingDisposition,q.rejected "+
            "FROM sends b LEFT JOIN receipts r USING(sourceId,attempt) LEFT JOIN qc q USING(sourceId,attempt)";
        return db.queryForList(sql,args.toArray());
    }

    private List<Map<String,Object>> alloy() {
        // The old form stores cumulative amounts and the LAST edit time, never a reliable dispatch date.
        return db.queryForList("WITH qc AS (SELECT q.stage_id,q.attempt_no,"+qualityFields("q").replace("q.fault","NULL")+
            " FROM mes_quality_check q JOIN badge_order_stage s ON s.stage_id=q.stage_id WHERE s.workorder_id=? "+
            "AND q.batch_key='ALLOY' AND q.origin NOT IN ('PENDING','REQUEST','CANCELED','LOT') GROUP BY q.stage_id,q.attempt_no) "+
            "SELECT 'ALLOY' source,'ALLOY' kind,1 AS `round`,s.workorder_id orderId,s.stage_id stageId,s.stage_id sourceId,"+
            "r.attempt_no attempt,r.sent,r.got received,r.sent-r.got pending,q.checkIds,q.reviewFacts,q.inspected,q.passed,q.rechecked,"+
            "q.recheckPassed,q.reworked,q.undecided,q.pendingDisposition,q.rejected FROM mes_route_receipt r JOIN badge_order_stage s ON s.stage_id=r.stage_id "+
            "LEFT JOIN qc q ON q.stage_id=r.stage_id AND q.attempt_no=r.attempt_no "+
            "WHERE s.workorder_id=? AND s.workshop_code_snapshot='FORGEFLOW-N025' AND r.sent>0",order,order);
    }

    private static String key(Map<String,Object> b) {
        return b.get("orderId")+"/"+b.get("source")+"/"+b.get("sourceId")+"/"+b.get("attempt");
    }

    private void supplements(List<Map<String,Object>> batches) {
        Map<String,Map<String,Object>> byBatch=new HashMap<>();
        Set<Long> orders=new LinkedHashSet<>();
        for(Map<String,Object> b:batches) {
            byBatch.put(key(b),b);
            orders.add(n(b,"orderId"));
        }
        List<Long> ids=new ArrayList<>(orders);
        for(int pos=0;pos<ids.size();pos+=300) {
            Object[] chunk=ids.subList(pos,Math.min(ids.size(),pos+300)).toArray();
            String marks=String.join(",",Collections.nCopies(chunk.length,"?"));
            String keys="workorder_id orderId,origin source,source_id sourceId,attempt_no attempt,";
            for(Map<String,Object> eta:db.queryForList("SELECT "+keys+"id etaId,"+time("expected_at","eta")+
                    ","+time("created_at","createdAt")+" FROM mes_ops_return_plan WHERE workorder_id IN ("+marks+") ORDER BY id",chunk)) {
                Map<String,Object> b=byBatch.get(key(eta));
                if(b==null) continue;
                if(b.get("etaId")==null && b.get("dueAt")==null && (b.get("firstAt")==null ||
                        eta.get("createdAt").toString().compareTo(b.get("firstAt").toString())<0)) b.put("dueAt",eta.get("eta"));
                b.put("etaId",eta.get("etaId"));
                b.put("expectedAt",eta.get("eta"));
            }
            for(Map<String,Object> r:db.queryForList("SELECT "+keys+"id reviewId,supplier_qty reviewedSupplier,"+
                    "transport_qty reviewedTransport,internal_qty reviewedInternal,unresolved_qty reviewedBase,basis_hash storedBasis "+
                    "FROM mes_ops_batch_review WHERE workorder_id IN ("+marks+") ORDER BY id",chunk)) {
                Map<String,Object> b=byBatch.get(key(r));
                if(b!=null) b.putAll(r);
            }
        }
    }

    List<Map<String,Object>> batches(String now) {
        List<Map<String,Object>> batches=new ArrayList<>(route());
        batches.addAll(plating());
        batches.addAll(printing());
        if(order!=null)batches.addAll(alloy());
        supplements(batches);
        for(Map<String,Object> b:batches) calculate(b,now);
        batches.sort(Comparator.comparing((Map<String,Object> b)->Objects.toString(b.get("sentAt"),"")).reversed()
            .thenComparing(OperationsOutsourcing::key));
        return batches;
    }

    static long n(Map<String,Object> b,String key) {
        Object v=b.get(key);
        return v instanceof Number?((Number)v).longValue():Boolean.TRUE.equals(v)?1:0;
    }

    private static List<String> facts(Object raw,long expected) {
        List<String> rows=new ArrayList<>();
        long total=0;
        if(raw!=null) {
            try {
                for(String row:JSON.readValue(raw.toString(),String[].class)) if(row!=null) {
                    total+=Long.parseLong(row.substring(row.indexOf(':')+1));
                    rows.add(row);
                }
            } catch(java.io.IOException | NumberFormatException invalid) {return null;}
        }
        Collections.sort(rows);
        return total==expected?rows:null;
    }

    private static String reviewBasis(Map<String,Object> b,long base,long shortage) {
        Object findings=b.remove("reviewFacts"),loss=b.remove("shortageFacts");
        if(base<=0)return null;
        List<String> inspections=facts(findings,base-shortage),settlements=facts(loss,shortage);
        return inspections==null || settlements==null?null:OrderFields.hash(Arrays.asList(key(b),inspections,settlements));
    }

    static void calculate(Map<String,Object> b,String now) {
        List<String> missing=new ArrayList<>();
        b.put("missing",missing);
        b.putIfAbsent("expectedAt",b.get("dueAt"));
        long sent=n(b,"sent"),got=n(b,"received"),pending=n(b,"pending");
        long shortage=sent-got-pending;
        if(b.get("supplier")==null || b.get("supplier").toString().trim().isEmpty()) missing.add("加工方待核");
        if(b.get("pending")==null || b.get("received")==null || pending<0 || shortage<0 ||
                (shortage>0 && !"PLATING".equals(b.get("source")))) {
            b.put("pending",null);missing.add("外发与签收差额待核");shortage=0;
        }
        b.put("shortage",shortage);
        String sentAt=(String)b.get("sentAt"),last=(String)b.get("receivedAt"),due=(String)b.get("dueAt");
        boolean complete=b.get("pending")!=null && pending==0 && got==sent;
        String first=Objects.toString(b.get("firstAt"),last);
        boolean valid=sentAt!=null && last!=null && sentAt.compareTo(first)<=0 &&
            first.compareTo(last)<=0 && last.compareTo(now)<=0;
        if(sentAt==null)missing.add("未留存外发时间");
        if(got>0 && !valid)missing.add("签收时间待核");
        if(due==null || sentAt==null || due.compareTo(sentAt)<0) missing.add("首次约定回厂时间待核");
        else if(complete && valid) b.put("onTime",last.compareTo(due)<=0);
        else if(b.get("pending")!=null && pending>0 && (got==0 || valid)) {
            if(due.compareTo(now)<0)b.put("onTime",false);
            else b.put("notYetDue",true);
        }
        if(complete && valid)b.put("cycleSeconds",ChronoUnit.SECONDS.between(
            LocalDateTime.parse(sentAt.replace(' ','T')),LocalDateTime.parse(last.replace(' ','T'))));
        if(shortage>0)missing.add("短缺已结案，未视为回厂");
        long inspected=n(b,"inspected"),passed=n(b,"passed"),rework=n(b,"reworked"),undecided=n(b,"undecided");
        boolean initial=n(b,"round")==1;
        if((initial?inspected:n(b,"rechecked"))<got)missing.add(initial?"初检记录不全":"复检记录不全");
        // Reinspection can also leave a defect open. Never subtract that quantity from first-pass volume.
        if(undecided>0 || n(b,"pendingDisposition")>0)missing.add("不良处置待核");
        if(inspected>got || passed>inspected || passed+rework+undecided>inspected) {
            missing.add("实检数量待核");b.put("inspected",null);b.put("passed",null);b.put("reworked",null);
        } else if(initial && inspected>0) b.put("reworkBase",inspected-undecided);
        else {b.put("inspected",null);b.put("passed",null);b.put("reworked",null);}
        long unresolved=shortage+n(b,"rejected")-n(b,"supplierFault")-n(b,"internalFault");
        b.put("reviewBase",unresolved);
        String basis=reviewBasis(b,unresolved,shortage);
        Object stored=b.remove("storedBasis");
        if(basis!=null)b.put("reviewBasis",basis);
        else if(unresolved>0)missing.add("待判责来源与件数不符，请先核对检验和短缺记录");
        if(b.get("reviewId")!=null && (n(b,"reviewedBase")!=unresolved || basis==null || !basis.equals(stored))) {
            b.put("reviewStale",true);
            b.remove("reviewedSupplier");b.remove("reviewedInternal");b.remove("reviewedTransport");
            missing.add(unresolved>0?"原判责依据已变或未留存，请主管重新核对":"原差额已解决，历史判责不再计入");
        } else if(unresolved>0 && b.get("reviewId")!=null) {
            b.put("supplierFault",n(b,"supplierFault")+n(b,"reviewedSupplier"));
            b.put("internalFault",n(b,"internalFault")+n(b,"reviewedInternal"));
            b.put("transportDifference",n(b,"reviewedTransport"));
            unresolved-=n(b,"reviewedSupplier")+n(b,"reviewedInternal")+n(b,"reviewedTransport");
        }
        b.put("unknownFault",unresolved);
        if(unresolved>0)missing.add("责任待核");
        b.remove("root");
    }

    private static BigDecimal ratio(long numerator,long denominator,int scale) {
        return denominator==0?null:BigDecimal.valueOf(numerator).divide(BigDecimal.valueOf(denominator),scale,RoundingMode.HALF_UP);
    }

    static Map<String,Object> summarize(List<Map<String,Object>> rows,String scope,String now) {
        Map<List<Object>,Map<String,Object>> groups=new LinkedHashMap<>();
        Set<String> missing=new LinkedHashSet<>();
        for(Map<String,Object> b:rows) {
            List<Object> key=Arrays.asList(b.get("kind"),b.get("supplier"),b.get("phase"));
            Map<String,Object> g=groups.computeIfAbsent(key,k->map("kind",k.get(0),"supplier",k.get(1),"phase",k.get(2),
                "groupId",groups.size()+1));
            b.put("groupId",g.get("groupId"));
            for(String field:Arrays.asList("sent","received","pending","inspected","passed","rechecked","recheckPassed",
                    "reworked","reworkBase","pendingDisposition","cycleSeconds","supplierFault","internalFault","transportDifference","unknownFault","shortage"))
                g.put(field,n(g,field)+n(b,field));
            g.put("batches",n(g,"batches")+1);
            g.put("pendingUnknown",n(g,"pendingUnknown")+(b.get("pending")==null?1:0));
            g.put("dated",n(g,"dated")+(b.get("onTime")==null?0:1));
            g.put("onTime",n(g,"onTime")+(Boolean.TRUE.equals(b.get("onTime"))?1:0));
            g.put("cycleCount",n(g,"cycleCount")+(b.get("cycleSeconds")==null?0:1));
            List<?> gaps=(List<?>)b.get("missing");
            for(Object gap:gaps) missing.add(gap.toString());
            g.put("incomplete",n(g,"incomplete")+(gaps.isEmpty()?0:1));
        }
        for(Map<String,Object> g:groups.values()) {
            g.put("onTimeRate",ratio(n(g,"onTime")*100,n(g,"dated"),1));
            g.put("firstPassRate",ratio(n(g,"passed")*100,n(g,"inspected"),1));
            g.put("reworkRate",ratio(n(g,"reworked")*100,n(g,"reworkBase"),1));
            g.put("avgHours",ratio(n(g,"cycleSeconds"),n(g,"cycleCount")*3600,2));
            if(n(g,"pendingUnknown")==n(g,"batches"))g.put("pending",null);
            if(n(g,"inspected")==0) {g.put("inspected",null);g.put("passed",null);}
            if(n(g,"reworkBase")==0)g.put("reworked",null);
        }
        if(rows.isEmpty())missing.add("没有可核对的外发批次");
        return map("asOf",now,"scope",scope,"sourceRecords",rows.size(),"summary",new ArrayList<>(groups.values()),
            "batches",rows,"missing",new ArrayList<>(missing));
    }
}
