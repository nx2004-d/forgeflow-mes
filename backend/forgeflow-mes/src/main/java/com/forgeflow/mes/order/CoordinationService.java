package com.forgeflow.mes.order;

import com.forgeflow.common.exception.ServiceException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import static com.forgeflow.mes.order.CoordinationRoster.*;
import static com.forgeflow.mes.order.OrderFields.*;

@Service
@Transactional(isolation=Isolation.READ_COMMITTED)
public class CoordinationService {
    private final JdbcTemplate db;
    private final CoordinationRoster roster;
    private final CoordinationRead read;
    public CoordinationService(JdbcTemplate db,CoordinationRoster roster,CoordinationRead read){
        this.db=db;this.roster=roster;this.read=read;
    }
    private static ServiceException changed(){return new ServiceException("督办已变化或操作已提交，请刷新查看最新记录",409);}
    private static String request(Map<String,Object> body){
        String key=Objects.toString(body.get("requestId"),"");
        if(!key.matches("[A-Za-z0-9_-]{8,64}"))throw bad("请提供请求编号");
        return key;
    }
    static String note(Map<String,Object> body){
        String value=body.get("note") instanceof String?body.get("note").toString().trim():"";
        if(value.isEmpty()||value.codePoints().allMatch(Character::isSpaceChar)||value.length()>500||value.indexOf(0)>=0)
            throw bad("请填写 1 到 500 字的说明");
        return value;
    }
    static int quantity(Object value){
        String text=Objects.toString(value,"");
        if(!text.matches("[0-9]{1,10}")||Long.parseLong(text)>Integer.MAX_VALUE)throw bad("请填写有效的非负整数件数");
        return Integer.parseInt(text);
    }

    private Map<String,Object> replay(User actor,String key,String fingerprint){
        List<Map<String,Object>> prior=db.queryForList("SELECT case_id AS caseId,request_hash AS fingerprint"
            +" FROM mes_coordination_event WHERE actor_id=? AND request_id=?",actor.id,key);
        if(prior.isEmpty())return null;
        if(!fingerprint.equals(prior.get(0).get("fingerprint")))throw changed();
        return read.detail(num(prior.get(0),"caseId"),actor);
    }
    private Map<String,Object> record(User actor,long id,long round,String action,String note,String key,String fingerprint){
        try{
            db.update("INSERT INTO mes_coordination_event(case_id,round_no,action_code,actor_id,actor_name,note,created_at,request_id,request_hash)"
                +" VALUES(?,?,?,?,?,?,UTC_TIMESTAMP(),?,?)",id,round,action,actor.id,actor.name,note,key,fingerprint);
        }catch(DuplicateKeyException duplicate){throw changed();}
        return read.detail(id,actor);
    }

    public Map<String,Object> create(Map<String,Object> body){
        keys(body,"orderId","stageId","requestId","supervisorId","type","note");
        long order=version(body.get("orderId")),stage=version(body.get("stageId")),lead=version(body.get("supervisorId"));
        String type=Objects.toString(body.get("type"),"");
        if(!"CHECK".equals(type)&&!"FOLLOW".equals(type))throw bad("请选择督办类型");
        String reason=note(body),key=request(body),fingerprint=hash(Arrays.asList("create",hash(body)));
        User actor=roster.actor();
        if(!actor.admin)throw denied();
        db.queryForList("SELECT workorder_id FROM pro_workorder WHERE workorder_id=? FOR UPDATE",order);
        Map<String,Object> existing=replay(actor,key,fingerprint);
        if(existing!=null)return existing;
        Target t=roster.targets(order).stream().filter(x->x.id==stage).findFirst().orElseThrow(CoordinationRoster::denied);
        User supervisor=t.candidates.supervisor(actor.id,lead);
        if(supervisor==null)throw bad("请选择有效的工序主管，不能指定发起人本人");
        if("CHECK".equals(type)&&!t.candidates.canCheck(lead))throw bad("该工序缺少两位不同的收发人员，请更换主管或核实岗位授权");
        try{
            db.update("INSERT INTO mes_coordination_case(workorder_id,stage_id,workshop_id,source_workshop_id,department,"
                +"created_by,supervisor_id,supervisor_workshop_id,case_type,case_status,note,created_at,updated_at)"
                +" VALUES(?,?,?,?,?,?,?,?,?,'NEW',?,UTC_TIMESTAMP(),UTC_TIMESTAMP())",
                order,stage,t.workshop,t.source==0?null:t.source,t.name,actor.id,lead,
                supervisor.manager?null:t.candidates.membership(supervisor,true),type,reason);
        }catch(DuplicateKeyException duplicate){throw new ServiceException("此工序已有同类督办，请查看原记录",409);}
        long id=db.queryForObject("SELECT LAST_INSERT_ID()",Long.class);
        return record(actor,id,0,"create","指派主管 "+supervisor.name+" · "+reason,key,fingerprint);
    }

    public Map<String,Object> act(long id,String action,Map<String,Object> body){
        String key=request(body),fingerprint=hash(Arrays.asList(id,action,hash(body)));
        // The case is the serialization point. The two separate task versions allow simultaneous counts.
        List<Map<String,Object>> locks=db.queryForList("SELECT case_status AS rawStatus,workorder_id AS orderId,workshop_id AS workId,"
            +"source_workshop_id AS prevId FROM mes_coordination_case WHERE id=? FOR UPDATE",id);
        if(locks.isEmpty())throw denied();
        User actor=roster.actor();
        Map<String,Object> existing=replay(actor,key,fingerprint);
        if(existing!=null)return existing;
        Map<String,Object> item=read.detail(id,actor);
        if(num(item,"version")!=version(body.get("version")))throw changed();
        if(!((List<?>)item.get("actions")).contains(action))throw denied();
        long round=num(item,"round");
        String status=locks.get(0).get("rawStatus").toString();
        String message;
        switch(action){
            case "take":
                keys(body,"version","requestId");
                status="ACTIVE";message="主管已接手";break;
            case "assign":
                keys(body,"version","requestId","senderId","receiverId","note");
                long sender=version(body.get("senderId")),receiver=version(body.get("receiverId"));
                Candidates pool=read.candidates(locks.get(0));
                if(sender==receiver||sender==actor.id||receiver==actor.id)throw bad("收发双方与主管须为不同人员");
                String instruction=note(body);
                round++;
                String from=assign(id,round,pool,actor.id,sender,true,instruction);
                String to=assign(id,round,pool,actor.id,receiver,false,instruction);
                message="发货人 "+from+" · 收货人 "+to+" · "+instruction;
                break;
            case "reassign":
                keys(body,"version","requestId","side","userId","note");
                boolean sending="SEND".equals(body.get("side"));
                if(!sending&&!"RECEIVE".equals(body.get("side")))throw bad("请选择要改派的发货方或收货方");
                message=reassign(id,round,item,sending,version(body.get("userId")),note(body));
                action=sending?"reassignSend":"reassignReceive";
                break;
            case "accept":
                keys(body,"version","requestId");
                if(db.update("UPDATE mes_coordination_task SET accepted_at=UTC_TIMESTAMP() WHERE case_id=? AND round_no=?"
                    +" AND user_id=? AND accepted_at IS NULL",id,round,actor.id)!=1)throw changed();
                message=side(item)+"已接收核对任务";break;
            case "count":
                keys(body,"version","requestId","qty","note");
                String text=note(body);
                int qty=quantity(body.get("qty"));
                if(db.update("UPDATE mes_coordination_task SET qty=?,note=?,counted_at=UTC_TIMESTAMP() WHERE case_id=?"
                    +" AND round_no=? AND user_id=? AND accepted_at IS NOT NULL AND counted_at IS NULL",qty,text,id,round,actor.id)!=1)
                    throw changed();
                message=side(item)+"实点 "+qty+" 件 · "+text;break;
            case "progress":case "done":case "escalate":case "intervene":
                keys(body,"version","requestId","note");
                message=note(body);
                if("done".equals(action))status="DONE";
                if("escalate".equals(action))status="ESCALATED";
                if("intervene".equals(action))status="NEW";
                break;
            default:throw bad("未知操作");
        }
        db.update("UPDATE mes_coordination_case SET case_status=?,round_no=?,revision=revision+1,updated_at=UTC_TIMESTAMP() WHERE id=?",
            status,round,id);
        return record(actor,id,round,action,message,key,fingerprint);
    }

    private static String side(Map<String,Object> item){return "SEND".equals(item.get("role"))?"发货方":"收货方";}
    private String assign(long id,long round,Candidates pool,long supervisor,long uid,boolean sender,String note){
        User worker=pool.worker(supervisor,uid,sender);
        if(worker==null)throw denied();
        db.update("INSERT INTO mes_coordination_task(case_id,round_no,task_side,user_id,workshop_id,instruction)"
            +" VALUES(?,?,?,?,?,?)",id,round,sender?"SEND":"RECEIVE",uid,pool.membership(worker,sender),note);
        return worker.name;
    }

    @SuppressWarnings("unchecked")
    private String reassign(long id,long round,Map<String,Object> item,boolean sender,long uid,String reason){
        // These choices were rebuilt from live roles and department bindings under the case lock.
        List<Map<String,Object>> choices=(List<Map<String,Object>>)item.get(sender?"senders":"receivers");
        Map<String,Object> next=choices.stream().filter(p->num(p,"userId")==uid).findFirst().orElseThrow(CoordinationRoster::denied);
        List<Map<String,Object>> tasks=(List<Map<String,Object>>)item.get("tasks");
        String side=sender?"SEND":"RECEIVE";
        Map<String,Object> old=tasks.stream().filter(t->side.equals(t.get("side"))).findFirst().orElseThrow(CoordinationRoster::denied);
        if(db.update("UPDATE mes_coordination_task SET user_id=?,workshop_id=?,accepted_at=NULL"
            +" WHERE case_id=? AND round_no=? AND task_side=? AND user_id=? AND counted_at IS NULL AND qty IS NULL",
            uid,num(next,"workshopId"),id,round,side,num(old,"userId"))!=1)throw changed();
        return (sender?"发货方":"收货方")+"任务 #"+old.get("taskId")+" · "+old.get("name")+" (#"+old.get("userId")
            +"，岗位 #"+old.get("workshopId")+"，"+(old.get("acceptedAt")==null?"未接收":"接收于 "+old.get("acceptedAt"))
            +") 改派给 "+next.get("name")+" (#"+uid+"，岗位 #"+next.get("workshopId")+") · "+reason;
    }
}
