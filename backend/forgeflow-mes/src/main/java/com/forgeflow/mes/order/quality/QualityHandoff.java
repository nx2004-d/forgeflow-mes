package com.forgeflow.mes.order.quality;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.utils.SecurityUtils;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;

import static com.forgeflow.mes.order.OrderFields.*;
import static com.forgeflow.mes.order.quality.QualityPolicy.*;

/** Evidence for one inspection. An assignment never grants a workshop permission. */
public final class QualityHandoff {
    private QualityHandoff() {}

    // The same stamping/packaging record can later need reinspection. Submitting the form ends that grant.
    private static final String GRANT_EVENTS=" AND a.action_name IN ('HANDOFF','RESUME','CANCEL')";
    static final String JOINS=
        "LEFT JOIN mes_quality_recovery hand ON hand.assignee_id IS NOT NULL AND hand.id=(SELECT MAX(h.id) FROM mes_quality_action a "+
        "JOIN mes_quality_recovery h ON h.operation_id=a.operation_id WHERE a.check_id=c.id"+GRANT_EVENTS+") "+
        "LEFT JOIN sys_user receiver ON receiver.user_id=hand.assignee_id ";

    // A lock on the outer inspection query does not make its MAX(id) subquery a locking read.
    static void lockGrant(JdbcTemplate db,Map<String,Object> row) {
        List<Map<String,Object>> latest=db.queryForList("SELECT h.id,h.assignee_id AS assigneeId FROM mes_quality_action a "+
            "JOIN mes_quality_recovery h ON h.operation_id=a.operation_id WHERE a.check_id=?"+GRANT_EVENTS+
            " ORDER BY h.id DESC LIMIT 1 FOR UPDATE",row.get("id"));
        Map<String,Object> event=latest.isEmpty()?Collections.emptyMap():latest.get(0);
        row.put("assigneeId",event.get("assigneeId"));
        row.put("handoffId",event.get("assigneeId")==null?null:event.get("id"));
    }

    static void log(JdbcTemplate db,String op,String fingerprint,long id,String action,Object target,String remark,
                    Object original,Object assignee,Object external,Object approver,Object quantity,Object source) {
        db.update("INSERT INTO mes_quality_action(operation_id,request_hash,check_id,actor,action_name,target_stage_id,remark) "+
            "VALUES(?,?,?,?,?,?,?)",op,fingerprint,id,SecurityUtils.getUserId(),action,target,remark);
        db.update("INSERT INTO mes_quality_recovery(operation_id,original_disposition,assignee_id,external_no,approved_by,quantity,source_json) "+
            "VALUES(?,?,?,?,?,?,?)",op,original,assignee,external,approver,quantity,source==null?null:json(source));
    }

    static Map<String,Object> source(JdbcTemplate db,long id) {
        return source(db,id,false);
    }
    private static Map<String,Object> source(JdbcTemplate db,long id,boolean lock) {
        List<String> rows=db.queryForList("SELECT h.source_json FROM mes_quality_action a "+
            "JOIN mes_quality_recovery h ON h.operation_id=a.operation_id WHERE a.check_id=? AND a.action_name='PREPARE'"+(lock?" FOR UPDATE":""),
            String.class,id);
        if(rows.isEmpty())return Collections.emptyMap();
        try {return sourceFields(new ObjectMapper().readValue(rows.get(0),Map.class));}
        catch(Exception ex){throw conflict("原表明细无法读取，请主管核实后撤销重办");}
    }

    static Map<String,Object> sourceFields(Object raw) {
        Map<String,Object> fields=object(raw);
        keys(fields,"expected","quantityPass","reason","replateQuantity","defectQuantity","remark","reworkQty");
        for(Map.Entry<String,Object> item:fields.entrySet()) {
            Object value=item.getValue();
            switch(item.getKey()) {
                case "reason": case "remark":
                    item.setValue(QualityService.field(value,"reason".equals(item.getKey())?1000:500,false));
                    break;
                case "quantityPass":
                    if(!(value instanceof Boolean))throw bad("请核对原表数量判定");
                    break;
                default:
                    if(!(value instanceof Number)||version(value)>Integer.MAX_VALUE)throw bad("请核对原表数量明细");
            }
        }
        return fields;
    }

    static void verifySource(Map<String,Object> saved,Map<String,Object> submitted) {
        // Notes may be corrected. Physical counts and the original quantity decision must match.
        for(String key:Arrays.asList("replateQuantity","defectQuantity","expected","quantityPass","reworkQty"))
            if(saved.containsKey(key)&&!Objects.toString(saved.get(key),"").equals(Objects.toString(submitted.get(key),"")))
                throw conflict("原表的数量明细或判定已变化，请按原记录续交，或由主管核实后撤销重办");
    }

    static long generation(JdbcTemplate db,long stage,Object attempt,String batch) {
        return db.queryForObject("SELECT COALESCE(MAX(id),0) FROM mes_quality_check "+
            "WHERE stage_id=? AND attempt_no=? AND origin='CANCELED' AND batch_key=BINARY ?",Long.class,stage,attempt,batch);
    }

    static void verifyResume(JdbcTemplate db,Map<String,Object> root,Map<String,Object> submitted) {
        long actor=SecurityUtils.getUserId(),id=num(root,"id");
        if(num(root,"actor")!=actor) {
            lockGrant(db,root);
            if(root.get("assigneeId")==null||num(root,"assigneeId")!=actor)
                throw conflict("请由原质检人员继续提交此批次，换班请主管在质量中心核实并指定同岗人员");
            Map<String,Object> row=db.queryForMap(QualityService.FIELDS+QualityService.FROM+"WHERE c.id=? FOR UPDATE",id);
            if(candidates(db,row,actor).isEmpty())throw denied();
        }
        verifySource(source(db,id,true),submitted);
    }

    /** The caller supplies a server-read source stage and the current inspector, never a request map. */
    public static List<Map<String,Object>> candidates(JdbcTemplate db,Map<String,Object> row,Long only) {
        String code=Objects.toString(row.get("sourceCode"),"");
        Object department=row.get("sourceDept");
        String jobs;
        switch(code) {
            case "FORGEFLOW-N008": case "FORGEFLOW-N009":
                if(row.get("dispatchDept")!=null)department=row.get("dispatchDept");
                jobs="PENDING".equals(row.get("origin"))?"m.perms='mes:plating:manage'":
                    "(m.perms='mes:plating:manage' OR (d.user_id IS NOT NULL AND m.perms='mes:plating:work'))";
                break;
            case "FORGEFLOW-N011": case "FORGEFLOW-N013": case "FORGEFLOW-N014":
                jobs="m.perms='mes:coloring:work' AND u.user_name<>'admin' AND "+activeRole("'coloring_operator'");
                break;
            case "FORGEFLOW-N005": {
                String group=Objects.toString(row.get("materialGroup"),"");
                String role="IRON".equals(group)?"stamping_operator":"ALLOY".equals(group)?"stamping_alloy_operator":
                    "OTHER".equals(group)?"stamping_other_operator":null;
                if(role==null)return Collections.emptyList();
                jobs="d.user_id IS NOT NULL AND m.perms='mes:stamping:work' AND "+activeRole("'"+role+"'")+
                    " AND NOT "+activeRole("'stamping_operator','stamping_alloy_operator','stamping_other_operator'",role);
                break;
            }
            case "FORGEFLOW-N015":
                jobs="d.user_id IS NOT NULL AND m.perms IN ('mes:printing:work','mes:printing:manage')"; break;
            case "FORGEFLOW-N016": case "FORGEFLOW-N017":
                jobs="d.user_id IS NOT NULL AND m.perms IN ('mes:printing:work','mes:printing:manage','badge:flow:complete')"; break;
            case "FORGEFLOW-N020": jobs="d.user_id IS NOT NULL AND m.perms='mes:packaging-qc:work'"; break;
            case "FORGEFLOW-N021": jobs="d.user_id IS NOT NULL AND m.perms='mes:shipping:work'"; break;
            case "FORGEFLOW-N025": case "FORGEFLOW-N026": case "FORGEFLOW-EXTRA":
                // The N025/N026 task list only delivers duties to route inspectors.
                jobs=yes(row.get("requireDepartment"))&&!"FORGEFLOW-EXTRA".equals(code)
                    ?"d.user_id IS NOT NULL AND m.perms='mes:route:inspect'"
                    :"d.user_id IS NOT NULL AND m.perms IN ('mes:route:inspect','badge:flow:complete')";
                break;
            case "FORGEFLOW-N001": case "FORGEFLOW-N002":
                jobs="d.user_id IS NOT NULL AND m.perms IN ('mes:mould:intake','badge:flow:complete')"; break;
            default: return Collections.emptyList();
        }
        List<Object> args=new ArrayList<>(Arrays.asList(department,row.get("inspector")));
        if(only!=null)args.add(only);
        return db.queryForList("SELECT DISTINCT u.user_id AS userId,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS name "+
            "FROM sys_user u JOIN sys_user_role ur ON ur.user_id=u.user_id JOIN sys_role r ON r.role_id=ur.role_id "+
            "JOIN sys_role_menu rm ON rm.role_id=r.role_id JOIN sys_menu m ON m.menu_id=rm.menu_id "+
            "JOIN md_workshop w ON w.workshop_id=? AND w.enable_flag='Y' "+
            "LEFT JOIN badge_user_department d ON d.user_id=u.user_id AND d.workshop_id=w.workshop_id "+
            "WHERE u.user_id<>? AND u.user_id<>1 AND u.status='0' AND u.del_flag='0' AND r.status='0' "+
            "AND r.del_flag='0' AND m.status='0' AND "+jobs+(yes(row.get("requireDepartment"))?" AND d.user_id IS NOT NULL":"")+
            (only==null?"":" AND u.user_id=?")+" ORDER BY name,userId",args.toArray());
    }

    private static String activeRole(String keys,String... except) {
        return "EXISTS(SELECT 1 FROM sys_user_role ur2 JOIN sys_role r2 ON r2.role_id=ur2.role_id "+
            "WHERE ur2.user_id=u.user_id AND r2.status='0' AND r2.del_flag='0' AND r2.role_key IN ("+keys+")"+
            (except.length==0?"":" AND r2.role_key<>'"+except[0]+"'")+")";
    }
}
