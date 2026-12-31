package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.utils.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.time.*;
import java.util.*;
import java.util.stream.Collectors;
import static com.forgeflow.mes.order.ExecutionRegistry.*;
import static com.forgeflow.mes.order.RouteLotRules.*;
import static com.forgeflow.mes.order.WorkshopAlertFacts.*;
import static com.forgeflow.mes.order.WorkshopAlertTime.*;

@Service
public class WorkshopAlertService {
    private static final String[] LEVELS={"OPERATOR","DEPARTMENT","CHIEF"};
    private static final int PAGE=30;
    private final JdbcTemplate db;
    public WorkshopAlertService(JdbcTemplate db){this.db=db;}

    public static boolean canView(LoginUser user) {
        return RouteLotRules.canUse(user) || board(user) || user!=null && user.getPermissions()!=null &&
            !Collections.disjoint(user.getPermissions(),Arrays.asList("mes:sales:work","mes:pro:workorder:add",
                "mes:service:judge","mes:shipping:work","mes:order:approve"));
    }
    private static boolean board(LoginUser u) {
        return u!=null && u.getPermissions()!=null && (u.getPermissions().contains("badge:progress:board") || u.getPermissions().contains("*:*:*"));
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> policy(Map<String,Object> input) {
        return new WorkshopAlertChanges(db,null,"POLICY",input).policy();
    }

    @Transactional(isolation=Isolation.READ_COMMITTED)
    public Map<String,Object> alter(long order,String action,Map<String,Object> input) {
        return new WorkshopAlertChanges(db,order,action,input).alter();
    }

    private LocalDateTime now() {
        return parse(db.queryForObject("SELECT DATE_FORMAT("+WorkshopTime.NOW+",'%Y-%m-%d %H:%i:%s')",String.class));
    }

    private Map<String,Set<String>> delivered(Long order,Long serial) {
        String filter=order!=null?" AND n.workorder_id=?":serial==null?"":" AND w.serial_no=?";
        Object[] args=filter.isEmpty()?new Object[0]:new Object[]{order!=null?order:serial};
        Map<String,Set<String>> result=new HashMap<>();
        db.query("SELECT n.source_key,n.level_name FROM mes_workshop_notice n JOIN pro_workorder w ON w.workorder_id=n.workorder_id "+
            "WHERE n.closed_at IS NULL"+filter,rs->{result.computeIfAbsent(rs.getString(1),key->new HashSet<>()).add(rs.getString(2));},args);
        return result;
    }

    // The scheduler runs without an HTTP session. Repeated scans neither update the order nor resend an existing level.
    @Transactional(isolation=Isolation.READ_COMMITTED)
    public void scan(Long order) {
        Map<String,Set<String>> outstanding=delivered(order,null);
        if(outstanding.isEmpty() && !db.queryForObject("SELECT EXISTS(SELECT 1 FROM mes_workshop_policy) OR "+
            "EXISTS(SELECT 1 FROM mes_workshop_deadline)",Boolean.class)) return;
        List<Object> params=new ArrayList<>();
        for(Map<String,Object> r:new WorkshopAlertFacts(db,now()).read(order,null)) {
            String key=(String)r.get("key");
            Set<String> sent=outstanding.get(key);
            String snapshot=null;
            for(int i=0;i<number(r.get("_level"));i++) {
                if(sent!=null && sent.remove(LEVELS[i])) continue;
                if(snapshot==null) snapshot=RouteLotService.json(r);
                Collections.addAll(params,key,LEVELS[i],r.get("workorderId"),r.get("stageId"),r.get("attemptNo"),r.get("lotId"),
                    r.get("issueId"),r.get("code"),r.get("kind"),r.get("_owner"),snapshot);
                if(params.size()>=1100) insert(params);
            }
        }
        insert(params);
        // A pause or later deadline may deactivate only some tiers. Keep their original delivery receipts.
        for(String tier:LEVELS) {
            List<String> stale=new ArrayList<>();
            outstanding.forEach((key,levels)->{if(levels.contains(tier)) stale.add(key);});
            if(stale.isEmpty()) continue;
            String marks=String.join(",",Collections.nCopies(stale.size(),"?"));
            stale.add(tier);
            db.update("UPDATE mes_workshop_notice SET closed_at=NOW() WHERE closed_at IS NULL AND source_key IN ("+
                marks+") AND level_name=?",stale.toArray());
        }
    }

    private void insert(List<Object> params) {
        if(params.isEmpty()) return;
        String values=String.join(",",Collections.nCopies(params.size()/11,"(?,?,?,?,?,?,?,?,?,?,?)"));
        db.update("INSERT INTO mes_workshop_notice(source_key,level_name,workorder_id,stage_id,attempt_no,lot_id,issue_id,code,kind,owner_id,"+
            "detail_json) VALUES "+values+" ON DUPLICATE KEY UPDATE closed_at=NULL",params.toArray());
        params.clear();
    }

    private final class Access {
        final long id;
        final RouteLotRules rules;
        final boolean chief,global,inboxOnly;
        final Set<String> grants;
        final Set<Long> shipping=new HashSet<>();
        final Set<String> departments=new HashSet<>();
        Access() {
            LoginUser u=SecurityUtils.getLoginUser();
            if(!canView(u)) throw denied();
            id=actor();
            rules=RouteLotRules.canUse(u)?new RouteLotRules(db):null;
            chief=rules!=null && rules.chief;
            global=chief || board(u);
            inboxOnly=!global && rules==null;
            grants=u.getPermissions();
            if(grants.contains("mes:shipping:work") || grants.contains("badge:flow:rework:approve"))
                db.query("SELECT m.workshop_id,m.workshop_code FROM badge_user_department d JOIN md_workshop m "+
                    "ON m.workshop_id=d.workshop_id WHERE d.user_id=? AND m.enable_flag='Y'",rs->{
                    if(grants.contains("mes:shipping:work") && SHIP.equals(rs.getString(2))) shipping.add(rs.getLong(1));
                    if(grants.contains("badge:flow:rework:approve")) departments.add(rs.getString(2));
                },id);
        }
        boolean manage(String code) {return rules!=null && rules.manage(code);}
        boolean personal(Map<String,Object> r) {
            Object assigned=r.get("_owner"),handled=r.get("_handled");
            if(Boolean.TRUE.equals(r.get("_retired")) || assigned!=null && number(assigned)!=id ||
                handled!=null && number(handled)!=id) return false;
            switch((String)r.get("_role")) {
                case "SALES": return assigned!=null && grants.contains("mes:sales:work");
                case "OPEN": return assigned!=null && (grants.contains("mes:pro:workorder:add") || grants.contains("*:*:*"));
                case "JUDGE": return r.get("_event")!=null && grants.contains("mes:service:judge");
                case "SHIP": return r.get("_workshop")!=null && shipping.contains(number(r.get("_workshop")));
                case "APPROVE": return r.get("_requester")!=null && number(r.get("_requester"))!=id &&
                    (grants.contains("mes:order:approve") || grants.contains("*:*:*"));
                default: if(rules==null) return false;
            }
            String code=(String)r.get("code");
            Object mould=r.get("_mould");
            Map<String,Object> order=map("material",r.get("_material"),"mouldUserId",mould==null?null:number(mould));
            switch((String)r.get("_role")) {
                case "MANAGER":
                    if("SHORTAGE".equals(r.get("kind"))) return rules.manage(code);
                    return "APPROVAL".equals(r.get("kind")) && rules.manage(code) &&
                        r.get("_issueActor")!=null && number(r.get("_issueActor"))!=id;
                case "ACTOR": return rules.scoped(code,order);
                case "MOULD": return rules.produce(ALLOY,order);
                case "MAKER": return (!COLOR.equals(code) || r.get("_owner")!=null) && rules.produce(code,order);
                case "ASSIGN": return rules.assign;
                case "QC": return rules.inspect(TO_PLATE.equals(code)?PLATE:TO_PRINT.equals(code)?PRINT:code,order);
                default: return false;
            }
        }
        boolean visible(Map<String,Object> r,boolean inbox,boolean history,Set<String> sent) {
            String code=(String)r.get("code");
            boolean manager=manage(code),personal=personal(r);
            if(!global && !manager && !personal) return false;
            // An applicant cannot decide their own lot issue, even after escalation.
            if(inbox && "APPROVAL".equals(r.get("kind")) && !personal) return false;
            // A supervisor may also be the assigned worker. Escalation must not hide the first reminder.
            Set<String> tiers=new HashSet<>();
            if(personal) tiers.add("OPERATOR");
            if(departments.contains(code)) tiers.add("DEPARTMENT");
            if(chief) tiers.add("CHIEF");
            if(history) {
                String level=Objects.toString(r.get("level"),"");
                if((inbox || !global && !level.isEmpty()) && !tiers.contains(level)) return false;
            } else {
                String level="";
                for(int i=0;i<number(r.get("_level"));i++) {
                    String candidate=LEVELS[i];
                    if(sent.contains(candidate) && (global && !inbox || tiers.contains(candidate))) level=candidate;
                }
                if(inbox && level.isEmpty()) return false;
                r.put("level",level);
            }
            boolean edit=!history && Boolean.TRUE.equals(r.get("_editable"));
            r.put("canAdjust",edit && manager);
            r.put("canPause",edit && chief && !Boolean.TRUE.equals(r.get("_held")));
            r.put("canResume",edit && chief && Boolean.TRUE.equals(r.get("_held")));
            return true;
        }

        List<Map<String,Object>> policies() {
            List<Map<String,Object>> data=db.queryForList("SELECT w.workshop_code code,MIN(w.workshop_name) name,"+
                "COALESCE(p.version,0) version,p.operator_minutes operatorMinutes,p.department_minutes departmentMinutes,p.chief_minutes chiefMinutes "+
                "FROM md_workshop w LEFT JOIN mes_workshop_policy p ON p.code=w.workshop_code WHERE w.enable_flag='Y' "+
                "GROUP BY w.workshop_code,p.version,p.operator_minutes,p.department_minutes,p.chief_minutes ORDER BY w.workshop_code");
            data.removeIf(p->!CODES.contains(p.get("code")) || !global && !scope((String)p.get("code")));
            return data;
        }
        boolean scope(String code) {
            if(rules==null) return false;
            if(MOULD.equals(code) && rules.produce(ALLOY,map("mouldUserId",id))) return true;
            return rules.scoped(code,map("material","铁","mouldUserId",id)) ||
                rules.scoped(code,map("material","铜","mouldUserId",id));
        }
    }

    @Transactional(readOnly=true)
    public Map<String,Object> list(Map<String,String> query) {
        Access access=new Access();
        String search=value(query,"search"),scope=value(query,"scope"),code=value(query,"code"),kind=value(query,"kind"),
            owner=value(query,"owner"),risk=value(query,"risk"),notice=value(query,"notice");
        boolean inbox=access.inboxOnly || "true".equals(notice),history="HISTORY".equals(scope);
        if(!search.matches("[0-9]{0,18}") || !Arrays.asList("","OPEN","HISTORY").contains(scope) ||
            !Arrays.asList("","TODAY","OVERDUE").contains(risk) || !Arrays.asList("","true","false").contains(notice) || owner.length()>100)
            throw OrderFields.bad("请核实流水号及筛选条件");
        // Bind BIGINT as an integer so MySQL never rounds adjacent 18-digit serials in a string comparison.
        Long serial=search.isEmpty()?null:Long.valueOf(search);
        int page=integer(query,"page",1),min=integer(query,"minMinutes",0);
        if(page<1) throw OrderFields.bad("页码必须从 1 开始");
        LocalDateTime time=now();
        List<Map<String,Object>> data=history?history(serial,inbox):new WorkshopAlertFacts(db,time).read(null,serial);
        Map<String,Set<String>> levels=history?Collections.emptyMap():delivered(null,serial);
        List<Map<String,Object>> visible=new ArrayList<>();
        for(Map<String,Object> r:data) {
            if(!code.isEmpty() && !code.equals(r.get("code")) || !kind.isEmpty() && !kind.equals(r.get("kind")) ||
                !risk.isEmpty() && !risk.equals(r.get("risk")) ||
                60L*min>Math.max(number(r.get("elapsedSeconds")),number(r.get("waitSeconds")))) continue;
            if(access.visible(r,inbox,history,levels.getOrDefault(r.get("key"),Collections.emptySet()))) visible.add(r);
        }
        names(visible);
        if(!owner.isEmpty()) visible.removeIf(r->!Objects.toString(r.get("owner"),"").contains(owner));
        String sort=history?"_recorded":"startedAt";
        visible.sort(Comparator.comparing((Map<String,Object> r)->Objects.toString(r.get(sort),""),
            history?Comparator.reverseOrder():Comparator.naturalOrder()).thenComparing(r->r.get("key").toString()));
        int from=(int)Math.min(visible.size(),(page-1L)*PAGE);
        List<Map<String,Object>> rows=visible.subList(from,Math.min(from+PAGE,visible.size()));
        for(Map<String,Object> r:rows) r.keySet().removeIf(k->k.startsWith("_"));
        return map("rows",rows,"total",visible.size(),"pageSize",PAGE,"policies",access.inboxOnly?Collections.emptyList():access.policies(),
            "inboxOnly",access.inboxOnly,"global",access.global,
            "canManage",access.chief,"serverTime",time.format(DATE));
    }

    private static String value(Map<String,String> q,String key) {return q.getOrDefault(key,"").trim();}
    private static int integer(Map<String,String> q,String key,int fallback) {
        String raw=value(q,key);
        if(raw.isEmpty()) return fallback;
        long n=OrderFields.version(raw);
        if(n>Integer.MAX_VALUE) throw OrderFields.bad("请核实筛选数值");
        return (int)n;
    }

    private void names(List<Map<String,Object>> rows) {
        Set<Long> users=rows.stream().map(r->r.get("_owner")).filter(Objects::nonNull).map(ExecutionRegistry::number).collect(Collectors.toSet());
        if(users.isEmpty()) return;
        Map<Long,String> names=new HashMap<>();
        db.query("SELECT user_id,nick_name FROM sys_user WHERE user_id IN ("+String.join(",",Collections.nCopies(users.size(),"?"))+")",
            rs->{names.put(rs.getLong(1),rs.getString(2));},users.toArray());
        for(Map<String,Object> r:rows) if(r.get("_owner")!=null) {
            String name=names.get(number(r.get("_owner")));
            if(name!=null && !name.isEmpty()) r.put("owner",name);
        }
    }

    private List<Map<String,Object>> history(Long serial,boolean inbox) {
        String filter=serial==null?"":" AND w.serial_no=?";
        Object[] args=serial==null?new Object[0]:new Object[]{serial};
        List<Map<String,Object>> data=new ArrayList<>();
        db.query("SELECT n.detail_json,n.level_name,"+at("n.created_at")+","+at("n.closed_at")+","+
            "sa.sales_user_id,e.opened_by,COALESCE(sh.closed_by,s.received_by),cs.judged_by,ch.decided_by "+
            "FROM mes_workshop_notice n JOIN pro_workorder w ON w.workorder_id=n.workorder_id "+
            "JOIN badge_order_flow f ON f.workorder_id=n.workorder_id AND f.template_version='explicit-v1' "+
            "JOIN mes_order_execution e ON e.workorder_id=n.workorder_id JOIN badge_order_stage s ON s.stage_id=n.stage_id "+
            "LEFT JOIN mes_order_sales sa ON sa.workorder_id=n.workorder_id "+
            "LEFT JOIN mes_shipping_dispatch sh ON sh.workorder_id=n.workorder_id "+
            "LEFT JOIN mes_after_sales_case cs ON cs.workorder_id=n.workorder_id AND n.kind='AFTER_SALES' "+
            "AND cs.id=NULLIF(JSON_UNQUOTE(JSON_EXTRACT(n.detail_json,'$._event')),'null') "+
            "LEFT JOIN mes_execution_change ch ON ch.workorder_id=n.workorder_id AND n.kind='CHANGE' "+
            "AND ch.change_id=NULLIF(JSON_UNQUOTE(JSON_EXTRACT(n.detail_json,'$._event')),'null') WHERE 1=1"+filter,rs->{
            Map<String,Object> row=OrderFields.object(ExecutionRegistry.parse(rs.getString(1),Map.class));
            if(row.get("serialNo") instanceof Number) row.put("serialNo",row.get("serialNo").toString());
            // A former salesperson cannot see even an old notice after reassignment.
            switch((String)row.get("_role")) {
                case "SALES": row.put("_retired",rs.getObject(5)==null || row.get("_owner")==null || rs.getLong(5)!=number(row.get("_owner")));break;
                case "OPEN": row.put("_handled",rs.getObject(6));break;
                case "SHIP": row.put("_handled",rs.getObject(7));break;
                case "JUDGE": row.put("_handled",rs.getObject(8));break;
                case "APPROVE": row.put("_handled",rs.getObject(9));break;
                default: break;
            }
            row.put("key",row.get("key")+"-"+rs.getString(2));
            row.put("level",rs.getString(2));
            row.put("_recorded",rs.getString(3));
            row.put("endedAt",rs.getString(4));
            if(row.get("endedAt")!=null) row.put("status","RESOLVED");
            data.add(row);
        },args);
        if(inbox) return data;
        List<Map<String,Object>> changes=db.queryForList("SELECT o.operation_id AS entryId,o.workorder_id workorderId,"+
            "CAST(w.serial_no AS CHAR) serialNo,o.stage_id stageId,o.attempt_no attemptNo,o.code,o.action,o.actor,o.reason,"+
            "o.prior_json,o.request_json,o.result_version version,"+at("o.created_at")+" startedAt,s.workshop_name_snapshot name "+
            "FROM mes_workshop_alert_operation o LEFT JOIN pro_workorder w ON w.workorder_id=o.workorder_id "+
            "LEFT JOIN badge_order_stage s ON s.stage_id=o.stage_id LEFT JOIN badge_order_flow f ON f.workorder_id=o.workorder_id "+
            "WHERE (o.workorder_id IS NULL OR f.template_version='explicit-v1')"+filter,args);
        for(Map<String,Object> change:changes) {
            String action=(String)change.remove("action");
            String reason=(String)change.get("reason");
            Map<String,Object> before=OrderFields.object(ExecutionRegistry.parse(change.remove("prior_json"),Map.class));
            Map<String,Object> after=OrderFields.object(ExecutionRegistry.parse(change.remove("request_json"),Map.class));
            if("POLICY".equals(action)) reason="工序时限（分钟）"+thresholds(before)+" → "+thresholds(after)+"，"+reason;
            else if("DEADLINE".equals(action)) {
                reason="预计完成 "+Objects.toString(before.get("dueAt"),"默认")+" → "+Objects.toString(after.get("dueAt"),"默认")+"，"+reason;
                change.put("dueAt",after.get("dueAt"));
            } else reason=("RESUME".equals(action)?"恢复整单，":"整单暂停，")+reason;
            change.put("reason",reason);
            change.put("kind","RESUME".equals(action)?"PAUSE":action);
            change.put("source","POLICY".equals(action)?"SETTINGS":"ORDER");
            historicalAction(change,"MANAGER");
            data.add(change);
        }
        List<Map<String,Object>> moves=db.queryForList("SELECT b.operation_id entryId,b.workorder_id workorderId,CAST(w.serial_no AS CHAR) serialNo,"+
            "b.stage_id stageId,b.attempt_no attemptNo,s.workshop_code_snapshot code,s.workshop_name_snapshot name,b.lot_id lotId,"+
            "b.quantity,b.actor,"+at("b.created_at")+" startedAt,JSON_UNQUOTE(JSON_EXTRACT(b.request_json,'$.reason')) reason,"+
            "b.action,JSON_UNQUOTE(JSON_EXTRACT(e.spec_json,'$.material')) _material,e.mould_user_id _mould "+
            "FROM mes_route_movement b JOIN badge_order_flow f ON f.workorder_id=b.workorder_id AND f.template_version='explicit-v1' "+
            "JOIN badge_order_stage s ON s.stage_id=b.stage_id JOIN mes_order_execution e ON e.workorder_id=b.workorder_id "+
            "JOIN pro_workorder w ON w.workorder_id=b.workorder_id WHERE b.action IN ('PAUSE','RESUME')"+filter,args);
        for(Map<String,Object> m:moves) {
            m.put("reason",("RESUME".equals(m.remove("action"))?"恢复本批，":"本批暂停，")+m.get("reason"));
            m.put("kind","PAUSE");
            m.put("source","LOT");
            m.put("batchNo","B"+m.get("lotId"));
            historicalAction(m,"ACTOR");
            data.add(m);
        }
        return data;
    }

    private static String thresholds(Map<String,Object> r) {
        return r.get("operatorMinutes")==null?"未设置":r.get("operatorMinutes")+" / "+r.get("departmentMinutes")+" / "+r.get("chiefMinutes");
    }

    private static void historicalAction(Map<String,Object> r,String role) {
        r.put("key",r.remove("entryId"));
        r.put("_owner",r.remove("actor"));
        r.put("_role",role);
        r.put("owner","经办人");
        r.put("_recorded",r.get("startedAt"));
        r.put("endedAt",r.get("startedAt"));
        r.put("elapsedSeconds",0);
        r.put("pausedSeconds",0);
        r.put("waitSeconds",0);
        r.put("status","RESOLVED");
        r.put("level","");
        r.put("risk","");
    }
}
