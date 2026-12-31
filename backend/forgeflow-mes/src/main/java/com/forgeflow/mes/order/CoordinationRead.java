package com.forgeflow.mes.order;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import static com.forgeflow.mes.order.CoordinationRoster.*;
import static com.forgeflow.mes.order.OrderFields.bad;

/** All work queues and operations use the same live, per-case read scope. */
@Service
@Transactional(readOnly=true)
public class CoordinationRead {
    private final JdbcTemplate db;
    private final CoordinationRoster roster;
    public CoordinationRead(JdbcTemplate db,CoordinationRoster roster){this.db=db;this.roster=roster;}

    private static final String ORDER="w.workorder_id AS orderId,CAST(w.serial_no AS CHAR) AS serialNo,"
        +"w.workorder_code AS workorderCode,w.product_name AS productName";
    private static final String LATE="(c.case_status IN ('NEW','ACTIVE') AND c.updated_at<=UTC_TIMESTAMP()-INTERVAL 24 HOUR)";
    private static String date(String col){return "DATE_FORMAT("+col+"+INTERVAL 8 HOUR,'%Y-%m-%d %H:%i:%s')";}
    private static String binding(String key) {
        return "EXISTS(SELECT 1 FROM badge_user_department b JOIN md_workshop d ON d.workshop_id=b.workshop_id"
            +" AND d.enable_flag='Y' WHERE b.user_id=me.uid AND b.workshop_id="+key+")";
    }
    // Each side advances independently, even if the original assignee later returns to the same task.
    private static final String TASK_VERSION="COALESCE((SELECT MAX(e.id)*8+4 FROM mes_coordination_event e"
        +" WHERE e.case_id=c.id AND e.round_no=c.round_no"
        +" AND e.action_code=IF(t.task_side='SEND','reassignSend','reassignReceive')),t.id*8)"
        +"+IF(t.counted_at IS NOT NULL,2,t.accepted_at IS NOT NULL)";
    // Newer rounds supersede former tasks; a former assignee never inherits a new assignee's access.
    private static final String SCOPE="SELECT "+ORDER+",c.id,c.case_type AS type,c.department,c.round_no AS round,"
        +"c.workshop_id AS workId,c.source_workshop_id AS prevId,c.supervisor_id AS leadId,"
        +"COALESCE(NULLIF(u.nick_name,''),u.user_name) AS supervisorName,"
        +"c.case_status AS rawStatus,"+LATE+" AS timedOut,IF("+LATE+",'ESCALATED',c.case_status) AS status,"
        +date("c.created_at")+" AS createdAt,"+date("c.updated_at")+" AS updatedAt,"
        +"CASE WHEN c.supervisor_id=me.uid AND (me.manager=1 OR "+binding("c.supervisor_workshop_id")+") THEN 'SUPERVISOR'"
        +" WHEN me.adm=1 THEN 'ADMIN' WHEN t.id IS NOT NULL AND "+binding("t.workshop_id")+" THEN t.task_side END AS role,"
        +"IF(me.adm OR c.supervisor_id=me.uid,c.note,t.instruction) AS note,"
        +"IF(me.adm OR c.supervisor_id=me.uid,c.revision,"+TASK_VERSION+") AS version,"
        +"t.accepted_at IS NOT NULL AS taken,t.counted_at IS NOT NULL AS counted"
        +" FROM (SELECT ? AS uid,? AS adm,? AS manager) me CROSS JOIN mes_coordination_case c"
        +" JOIN pro_workorder w ON w.workorder_id=c.workorder_id JOIN sys_user u ON u.user_id=c.supervisor_id"
        +" LEFT JOIN mes_coordination_task t ON t.case_id=c.id AND t.round_no=c.round_no AND t.user_id=me.uid"
        +" WHERE (me.adm=1 OR c.supervisor_id=me.uid OR t.id IS NOT NULL)";
    private static final String PENDING="((role='ADMIN' AND status='ESCALATED')"
        +" OR (role='SUPERVISOR' AND rawStatus IN ('NEW','ACTIVE'))"
        +" OR (role IN ('SEND','RECEIVE') AND rawStatus='ACTIVE' AND counted=0))";
    private static Object[] args(User u){return new Object[]{u.id,u.admin?1:0,u.manager?1:0};}

    public Map<String,Object> summary(){return summary(roster.actor());}
    private Map<String,Object> summary(User u){
        Map<String,Object> m=db.queryForMap("SELECT COUNT(IF("+PENDING+",1,NULL)) AS pending,"
            +"COUNT(IF(role='ADMIN' AND status='ESCALATED',1,NULL)) AS escalated,"
            +"COUNT(IF(role='SUPERVISOR',1,NULL)) AS supervisor FROM ("+SCOPE+") scoped WHERE role IS NOT NULL",args(u));
        m.put("admin",u.admin);
        m.put("supervisor",num(m,"supervisor")>0);
        return m;
    }

    public Map<String,Object> order(long orderId){
        User u=roster.actor();
        if(!u.admin)throw denied();
        List<Map<String,Object>> targets=new ArrayList<>();
        for(Target t:roster.targets(orderId)){
            Map<String,Object> row=new LinkedHashMap<>();
            row.put("stageId",t.id);row.put("workshopId",t.workshop);row.put("department",t.name);
            row.put("supervisors",t.candidates.supervisors(u.id));
            targets.add(row);
        }
        Map<String,Object> out=db.queryForMap("SELECT "+ORDER+" FROM pro_workorder w WHERE w.workorder_id=?",orderId);
        out.put("targets",targets);
        return out;
    }

    public Map<String,Object> list(String status,String search,int page){
        User u=roster.actor();
        if(page<1||page>100000||search.length()>80)throw bad("请核对页码与搜索内容");
        String filter;
        switch(status){
            case "ALL":filter="1=1";break;
            case "PENDING":filter=PENDING;break;
            case "DONE":filter="status='DONE'";break;
            case "ESCALATED":filter="status='ESCALATED'";break;
            default:throw bad("请核对督办状态");
        }
        String sql=" FROM ("+SCOPE+") scoped WHERE role IS NOT NULL AND "+filter;
        List<Object> params=new ArrayList<>(Arrays.asList(args(u)));
        if(!search.trim().isEmpty()){
            sql+=" AND (LOCATE(?,serialNo)>0 OR LOCATE(?,workorderCode)>0 OR LOCATE(?,productName)>0)";
            for(int i=0;i<3;i++)params.add(search.trim());
        }
        Map<String,Object> result=summary(u);
        result.put("total",db.queryForObject("SELECT COUNT(*)"+sql,Integer.class,params.toArray()));
        params.add((page-1)*20);
        List<Map<String,Object>> rows=db.queryForList("SELECT *"+sql+" ORDER BY "+PENDING+" DESC,updatedAt DESC,id DESC LIMIT 20 OFFSET ?",params.toArray());
        for(Map<String,Object> row:rows)project(row,u,false);
        result.put("rows",rows);
        return result;
    }

    public Map<String,Object> detail(long id){return detail(id,roster.actor());}
    Map<String,Object> detail(long id,User u){
        List<Map<String,Object>> rows=db.queryForList("SELECT * FROM ("+SCOPE+" AND c.id=?) scoped WHERE role IS NOT NULL",
            u.id,u.admin?1:0,u.manager?1:0,id);
        if(rows.isEmpty())throw denied();
        Map<String,Object> row=rows.get(0);
        project(row,u,true);
        return row;
    }

    private void project(Map<String,Object> row,User u,boolean detail){
        long id=num(row,"id"),round=num(row,"round");
        boolean worker="SEND".equals(row.get("role"))||"RECEIVE".equals(row.get("role"));
        List<Map<String,Object>> tasks=new ArrayList<>();
        if(round>0){
            String sql="SELECT t.task_side AS side,COALESCE(NULLIF(p.nick_name,''),p.user_name,CONCAT('原人员 #',t.user_id)) AS name,"
                +(detail&&"SUPERVISOR".equals(row.get("role"))?"t.id AS taskId,t.user_id AS userId,t.workshop_id AS workshopId,":"")
                +"CASE WHEN t.counted_at IS NOT NULL THEN 'SUBMITTED' WHEN t.accepted_at IS NOT NULL THEN 'ACCEPTED' ELSE 'NEW' END AS status,"
                +"t.qty,t.note,t.instruction,"+date("t.counted_at")+" AS countedAt,"+date("t.accepted_at")+" AS acceptedAt"
                +" FROM mes_coordination_task t LEFT JOIN sys_user p ON p.user_id=t.user_id WHERE t.case_id=? AND t.round_no=?";
            tasks=worker?db.queryForList(sql+" AND t.user_id=?",id,round,u.id):db.queryForList(sql+" ORDER BY t.id",id,round);
        }
        row.put("tasks",tasks);
        row.put("timedOut",WorkshopQueue.enabled(row.get("timedOut")));
        List<String> actions=actions(row,tasks);
        row.put("actions",actions);
        if(detail){
            String sql="SELECT "+date("created_at")+" AS at,action_code AS action,actor_name AS name,note,round_no AS round"
                +" FROM mes_coordination_event WHERE case_id=?";
            row.put("events",worker?db.queryForList(sql+" AND actor_id=? AND action_code IN ('accept','count') ORDER BY id DESC",id,u.id)
                :db.queryForList(sql+" ORDER BY id DESC",id));
            if(actions.contains("assign")){
                Candidates pool=candidates(row);
                row.put("senders",pool.workers(u.id,true));
                row.put("receivers",pool.workers(u.id,false));
            }else if(actions.contains("reassign")){
                Candidates pool=candidates(row);
                for(Map<String,Object> task:tasks){
                    if("SUBMITTED".equals(task.get("status")))continue;
                    User current=pool.worker(u.id,num(task,"userId"),"SEND".equals(task.get("side")));
                    task.put("unavailable",current==null||!current.workshops.containsKey(num(task,"workshopId")));
                }
                row.put("senders",pool.replacements(u.id,true,tasks));
                row.put("receivers",pool.replacements(u.id,false,tasks));
            }
        }
        for(String key:Arrays.asList("workId","prevId","leadId","rawStatus","taken","counted"))row.remove(key);
    }
    Candidates candidates(Map<String,Object> row){
        return roster.candidates(num(row,"orderId"),num(row,"workId"),row.get("prevId")==null?0:num(row,"prevId"));
    }
    static List<String> actions(Map<String,Object> row,List<Map<String,Object>> tasks){
        List<String> result=new ArrayList<>();
        String role=(String)row.get("role"),state=(String)row.get("rawStatus");
        if("ADMIN".equals(role)){
            if("ESCALATED".equals(row.get("status")))result.add("intervene");
        }else if("SUPERVISOR".equals(role)){
            if("NEW".equals(state))result.add("take");
            if("ACTIVE".equals(state)){
                boolean check="CHECK".equals(row.get("type"));
                boolean complete=tasks.size()==2&&tasks.stream().allMatch(t->t.get("qty")!=null);
                if(check&&(tasks.isEmpty()||complete))result.add("assign");
                if(check&&tasks.size()==2&&!complete)result.add("reassign");
                result.add("progress");
                if(!check || (complete&&tasks.get(0).get("qty").equals(tasks.get(1).get("qty"))))result.add("done");
                result.add("escalate");
            }
        }else if(("SEND".equals(role)||"RECEIVE".equals(role))&&"ACTIVE".equals(state)&&!WorkshopQueue.enabled(row.get("counted"))){
            result.add(WorkshopQueue.enabled(row.get("taken"))?"count":"accept");
        }
        return result;
    }
}
