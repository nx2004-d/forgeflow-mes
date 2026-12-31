package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.*;
import static com.forgeflow.mes.order.OrderFields.bad;

/** Roster eligibility for one coordination case only. No grant to the order or workstation. */
@Component
class CoordinationRoster {
    private final JdbcTemplate db;

    CoordinationRoster(JdbcTemplate db) {this.db=db;}

    private static String permission(String perm) {
        return "EXISTS(SELECT 1 FROM sys_user_role ur JOIN sys_role r ON r.role_id=ur.role_id "
            +"JOIN sys_role_menu rm ON rm.role_id=r.role_id JOIN sys_menu m ON m.menu_id=rm.menu_id "
            +"WHERE ur.user_id=u.user_id AND r.status='0' AND r.del_flag='0' AND m.status='0' AND m.perms='"+perm+"')";
    }
    private static final String PROFILE="SELECT u.user_id AS userId,COALESCE(NULLIF(u.nick_name,''),u.user_name) AS name,"
        +"(u.user_id=1 OR "+permission("*:*:*")+") AS isAdmin,"+permission("mes:route:manage")+" AS isManager";
    // Match the active login roles and JwtAuthenticationTokenFilter, including mixed-role accounts.
    private static final String ACTIVE="u.status='0' AND u.del_flag='0' AND (u.user_id=1 OR EXISTS ("
        +"SELECT 1 FROM sys_user_role ur JOIN sys_role r ON r.role_id=ur.role_id"
        +" WHERE ur.user_id=u.user_id AND r.status='0' AND r.del_flag='0' GROUP BY ur.user_id"
        +" HAVING MAX(r.role_key IN ('mould_intake','stamping_operator','stamping_alloy_operator','stamping_other_operator',"
        +"'plating_operator','plating_manager','coloring_operator','printing_operator','packaging_qc_operator','shipping_operator'))=0))";

    static final class User {
        final long id;
        final boolean admin,manager;
        final String name;
        final Map<Long,String> workshops=new LinkedHashMap<>();
        User(Map<String,Object> row) {
            id=num(row,"userId");
            name=row.get("name").toString();
            admin=WorkshopQueue.enabled(row.get("isAdmin"));
            manager=admin||WorkshopQueue.enabled(row.get("isManager"));
        }
        Map<String,Object> view(long workshop) {
            Map<String,Object> out=new LinkedHashMap<>();
            out.put("userId",id);
            out.put("name",name);
            out.put("department",workshops.getOrDefault(workshop,"生产管理"));
            return out;
        }
    }
    static long num(Map<String,Object> row,String key) {
        return ((Number)row.get(key)).longValue();
    }
    static ServiceException denied(){return new ServiceException("当前账号无权操作这项督办，请核对岗位和人员",403);}

    User actor() {
        List<Map<String,Object>> rows=db.queryForList(PROFILE+" FROM sys_user u WHERE "+ACTIVE+" AND u.user_id=?",SecurityUtils.getUserId());
        if(rows.isEmpty())throw denied();
        return new User(rows.get(0));
    }

    private Map<Long,User> people(){
        List<Map<String,Object>> rows=db.queryForList(PROFILE+",d.workshop_id AS workshopId,d.workshop_name AS department"
            +" FROM sys_user u LEFT JOIN badge_user_department b ON b.user_id=u.user_id"
            +" LEFT JOIN md_workshop d ON d.workshop_id=b.workshop_id AND d.enable_flag='Y'"
            +" WHERE "+ACTIVE+" ORDER BY u.user_id,d.workshop_id");
        Map<Long,User> result=new LinkedHashMap<>();
        for(Map<String,Object> row:rows){
            User p=result.computeIfAbsent(num(row,"userId"),k->new User(row));
            if(row.get("workshopId")!=null)p.workshops.put(num(row,"workshopId"),row.get("department").toString());
        }
        return result;
    }

    static final class Candidates {
        final Map<Long,User> all;
        final long target,source;
        final Set<Long> receivers=new LinkedHashSet<>();
        Candidates(Map<Long,User> all,long target,long source,Collection<Long> print) {
            this.all=all;this.target=target;this.source=source;
            receivers.add(target);
            if(print.contains(target))receivers.addAll(print);
        }
        long membership(User u,boolean sender){
            if(sender && u.workshops.containsKey(source))return source;
            for(long w:receivers)if(u.workshops.containsKey(w))return w;
            return 0;
        }
        User worker(long supervisorId,long uid,boolean sender) {
            User u=all.get(uid);
            return u!=null && !u.admin && u.id!=supervisorId && membership(u,sender)!=0?u:null;
        }
        List<Map<String,Object>> workers(long supervisorId,boolean sender) {
            List<Map<String,Object>> choices=new ArrayList<>();
            for(User u:all.values()){
                if(worker(supervisorId,u.id,sender)!=null)choices.add(u.view(membership(u,sender)));
            }
            return choices;
        }
        private List<Map<String,Object>> unassigned(long supervisorId,boolean sender,List<Map<String,Object>> tasks) {
            List<Map<String,Object>> choices=workers(supervisorId,sender);
            choices.removeIf(p->tasks.stream().anyMatch(t->num(t,"userId")==num(p,"userId")));
            return choices;
        }
        List<Map<String,Object>> replacements(long supervisorId,boolean sender,List<Map<String,Object>> tasks) {
            String side=sender?"SEND":"RECEIVE";
            if(tasks.stream().noneMatch(t->side.equals(t.get("side")) && t.get("qty")==null && !"SUBMITTED".equals(t.get("status"))))
                return Collections.emptyList();
            List<Map<String,Object>> choices=unassigned(supervisorId,sender,tasks);
            // Keep a replacement for a blocked counterpart. The outgoing worker becomes free.
            for(Map<String,Object> t:tasks){
                if(side.equals(t.get("side")) || !Boolean.TRUE.equals(t.get("unavailable"))
                    || t.get("qty")!=null || "SUBMITTED".equals(t.get("status")))continue;
                List<Map<String,Object>> other=unassigned(supervisorId,!sender,Collections.singletonList(t));
                if(other.isEmpty())return Collections.emptyList();
                if(other.size()==1)choices.removeIf(p->num(p,"userId")==num(other.get(0),"userId"));
            }
            for(Map<String,Object> p:choices)p.put("workshopId",membership(all.get(num(p,"userId")),sender));
            return choices;
        }
        boolean canCheck(long supervisorId) {
            // Every receiver can send within the same department.
            return workers(supervisorId,true).size()>=2 && !workers(supervisorId,false).isEmpty();
        }
        User supervisor(long creator,long uid){
            User u=all.get(uid);
            return u!=null && u.id!=creator && (u.manager || membership(u,true)!=0)?u:null;
        }
        List<Map<String,Object>> supervisors(long creator) {
            List<Map<String,Object>> list=new ArrayList<>();
            for(User u:all.values()){
                if(supervisor(creator,u.id)==null)continue;
                Map<String,Object> row=u.view(u.manager?0:membership(u,true));
                row.put("canCheck",canCheck(u.id));
                list.add(row);
            }
            return list;
        }
    }

    static class Target {
        final long id,workshop,source;
        final String name;
        final Candidates candidates;
        Target(Map<String,Object> s,long previous,Map<Long,User> all,Collection<Long> print) {
            id=num(s,"stageId");workshop=num(s,"workshopId");source=previous;
            name=s.get("department").toString();
            candidates=new Candidates(all,workshop,source,print);
        }
    }
    private List<Long> printing(long orderId){
        return db.queryForList("SELECT DISTINCT s.workshop_id FROM badge_order_stage s JOIN badge_order_flow f ON f.flow_id=s.flow_id"
            +" AND f.workorder_id=s.workorder_id WHERE s.workorder_id=? AND s.seq_no>0 AND s.stage_status NOT IN ('SKIPPED','CANCELED')"
            +" AND s.workshop_code_snapshot IN ('FORGEFLOW-N015','FORGEFLOW-N016','FORGEFLOW-N017')",Long.class,orderId);
    }
    Candidates candidates(long orderId,long workshop,long source){
        return new Candidates(people(),workshop,source,printing(orderId));
    }
    List<Target> targets(long orderId) {
        List<Map<String,Object>> rows=db.queryForList("SELECT s.stage_id AS stageId,s.workshop_id AS workshopId,"
            +"s.workshop_name_snapshot AS department,d.enable_flag AS enabled"
            +" FROM badge_order_flow f JOIN pro_workorder w ON w.workorder_id=f.workorder_id"
            +" JOIN badge_order_stage cur ON cur.stage_id=f.current_stage_id AND cur.flow_id=f.flow_id"
            +" JOIN badge_order_stage s ON s.flow_id=f.flow_id AND s.workorder_id=w.workorder_id"
            +" JOIN md_workshop d ON d.workshop_id=s.workshop_id"
            +" WHERE w.workorder_id=? AND "+WorkshopQueue.OPEN_ORDERS
            +" AND s.seq_no>0 AND s.seq_no<=cur.seq_no AND s.stage_status NOT IN ('SKIPPED','CANCELED')"
            +" ORDER BY s.seq_no",orderId);
        if(rows.isEmpty())throw bad("仅可对有在途工序的工单发起督办");
        Map<Long,User> all=people();
        List<Long> print=printing(orderId);
        List<Target> list=new ArrayList<>();
        long previous=0;
        for(Map<String,Object> row:rows){
            if("Y".equals(row.get("enabled")))list.add(new Target(row,previous,all,print));
            previous=num(row,"workshopId");
        }
        Collections.reverse(list);
        return list;
    }
}
