package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.framework.web.service.SysPermissionService;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Grants bind one active manager to a fixed intersection of tools, order ids and serial numbers. */
@Service
public class McpGrants {
    static final int MAX_ORDERS=20;
    static final int PER_MINUTE=30;
    private static final int PAGE_SIZE=50;
    private static final SecureRandom RANDOM=new SecureRandom();
    private static final String ACTIVE=
        "g.revoked_at IS NULL AND g.expires_at>UTC_TIMESTAMP(3) AND g.issued_by=1 "+
        "AND EXISTS(SELECT 1 FROM sys_user a WHERE a.user_id=g.issued_by AND a.status='0' AND a.del_flag='0' "+
        "AND a.auth_version=g.issuer_version) AND EXISTS(SELECT 1 FROM sys_user u WHERE u.user_id=g.owner_id "+
        "AND u.status='0' AND u.del_flag='0' AND u.auth_version=g.auth_version)";
    private final JdbcTemplate db;
    private final SysPermissionService permissions;
    private final OrderAccess access;

    public McpGrants(JdbcTemplate db,SysPermissionService permissions,OrderAccess access) {
        this.db=db;
        this.permissions=permissions;
        this.access=access;
    }

    static final class Grant {
        final long id;
        final LoginUser user;
        final Set<String> tools;
        Grant(long id,LoginUser user,String scope) {
            this.id=id;
            this.user=user;
            this.tools=new LinkedHashSet<>(Arrays.asList(scope.split(",")));
            this.tools.retainAll(McpTools.TOOLS.keySet());
        }
    }

    static String digest(String bearer) {
        return OrderFields.sha(bearer.getBytes(StandardCharsets.US_ASCII));
    }

    static ServiceException denied() {return new ServiceException("无有效的只读查询授权",403);}
    static ServiceException invalid() {return new ServiceException("请核对授权人、时限、查询类型和流水号",400);}

    // Select only identity and active permissions. No account secrets or contact fields are loaded.
    LoginUser manager(long owner) {
        List<SysUser> users=db.query("SELECT user_id,dept_id,auth_version FROM sys_user "+
            "WHERE user_id=? AND status='0' AND del_flag='0'",(r,i)->{
                SysUser u=new SysUser();
                u.setUserId(r.getLong(1));u.setDeptId(r.getLong(2));u.setAuthVersion(r.getLong(3));
                return u;
            },owner);
        if(users.size()!=1) throw denied();
        SysUser user=users.get(0);
        Set<String> rights=permissions.getMenuPermission(user);
        if(!user.isAdmin()) {
            List<String> roles=db.queryForList("SELECT r.role_key FROM sys_user_role ur JOIN sys_role r USING(role_id) "+
                "WHERE ur.user_id=? AND r.status='0' AND r.del_flag='0'",String.class,owner);
            if(roles.isEmpty() || !Collections.disjoint(roles,OperationsController.SPECIALISTS) || !rights.contains("mes:route:manage")
                || !(rights.contains("mes:pro:workorder:list") || rights.contains("mes:pro:workorder:query"))) throw denied();
        }
        return new LoginUser(owner,user.getDeptId(),user,rights);
    }

    private LoginUser administrator() {
        LoginUser actor=SecurityUtils.getLoginUser();
        if(!SecurityUtils.isAdmin(actor.getUserId())) throw denied();
        LoginUser current=manager(actor.getUserId());
        if(!Objects.equals(current.getUser().getAuthVersion(),actor.getUser().getAuthVersion())) throw denied();
        return current;
    }

    @Transactional(rollbackFor=Exception.class)
    public Map<String,Object> issue(Map<String,Object> body) {
        LoginUser actor=administrator();
        if(!body.keySet().equals(new HashSet<>(Arrays.asList("ownerId","hours","serials","tools")))) throw invalid();
        long owner=McpTools.positiveId(body.get("ownerId"));
        long hours=McpTools.positiveId(body.get("hours"));
        List<String> serials=values(body.get("serials"),MAX_ORDERS);
        List<String> tools=values(body.get("tools"),McpTools.TOOLS.size());
        if(hours>24 || !McpTools.TOOLS.keySet().containsAll(tools)) throw invalid();
        db.queryForObject("SELECT user_id FROM sys_user WHERE user_id=? FOR UPDATE",Long.class,actor.getUserId());
        LoginUser subject=manager(owner);
        if(db.queryForObject("SELECT COUNT(*) FROM mes_mcp_grant g WHERE g.owner_id=? AND "+ACTIVE,
            Integer.class,owner)>=8) throw new ServiceException("请先撤销不再使用的授权，每人最多 8 条有效授权",409);
        Map<Long,Long> selected=new LinkedHashMap<>();
        for(String serial:serials) {
            long value=McpTools.positiveId(serial);
            List<Long> ids=db.queryForList("SELECT workorder_id FROM pro_workorder WHERE serial_no=? FOR UPDATE",Long.class,value);
            if(ids.size()!=1) throw invalid();
            access.readBusiness(ids.get(0));
            selected.put(ids.get(0),value);
        }
        byte[] bytes=new byte[32];RANDOM.nextBytes(bytes);
        String key="hmcp_"+Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        String lookup=digest(key);
        db.update("INSERT INTO mes_mcp_grant(token_digest,owner_id,auth_version,issued_by,issuer_version,tools,"+
            "created_at,expires_at) VALUES(?,?,?,?,?,?,UTC_TIMESTAMP(3),TIMESTAMPADD(HOUR,?,UTC_TIMESTAMP(3)))",
            lookup,owner,subject.getUser().getAuthVersion(),actor.getUserId(),actor.getUser().getAuthVersion(),
            String.join(",",tools),hours);
        long grant=db.queryForObject("SELECT grant_id FROM mes_mcp_grant WHERE token_digest=?",Long.class,lookup);
        selected.forEach((order,serial)->db.update("INSERT INTO mes_mcp_order(grant_id,workorder_id,serial_no) VALUES(?,?,?)",
            grant,order,serial));
        audit(grant,actor.getUserId(),"issue","ISSUED",null,null);
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("grantId",grant);result.put("token",key);
        return result;
    }

    static List<String> values(Object input,int max) {
        if(!(input instanceof List)) throw invalid();
        List<?> items=(List<?>)input;
        if(items.isEmpty() || items.size()>max || new HashSet<>(items).size()!=items.size()) throw invalid();
        List<String> values=new ArrayList<>();
        for(Object item:items) {
            if(!(item instanceof String) || ((String)item).length()>32) throw invalid();
            values.add((String)item);
        }
        return values;
    }

    @Transactional(rollbackFor=Exception.class)
    public void revoke(long grant) {
        long actor=administrator().getUserId();
        int changed=db.update("UPDATE mes_mcp_grant SET revoked_at=UTC_TIMESTAMP(3),revoked_by=? "+
            "WHERE grant_id=? AND revoked_at IS NULL",actor,grant);
        if(changed==1) audit(grant,actor,"revoke","REVOKED",null,null);
    }

    @Transactional(readOnly=true)
    public Map<String,Object> overview(Long before,boolean activeOnly) {
        LoginUser current=administrator();
        if(before!=null && before<=0) throw invalid();
        Map<String,Object> result=new LinkedHashMap<>();
        result.put("currentOwner",current.getUserId().toString());
        result.put("tools",McpTools.TOOLS);
        result.put("perMinute",PER_MINUTE);
        List<Map<String,Object>> grants=db.queryForList("SELECT g.grant_id grantId,CAST(g.owner_id AS CHAR) ownerId,"+
            "u.nick_name ownerName,g.tools,DATE_FORMAT(DATE_ADD(g.expires_at,INTERVAL 8 HOUR),'%Y-%m-%d %H:%i:%s') expiresAt,"+
            "CASE WHEN g.revoked_at IS NOT NULL THEN '已撤销' WHEN g.expires_at<=UTC_TIMESTAMP(3) THEN '已到期' "+
            "WHEN "+ACTIVE+" THEN '生效中' ELSE '已失效' END AS state,"+
            "(SELECT GROUP_CONCAT(s.serial_no ORDER BY s.serial_no) FROM mes_mcp_order s WHERE s.grant_id=g.grant_id) serials "+
            "FROM mes_mcp_grant g LEFT JOIN sys_user u ON u.user_id=g.owner_id "+
            "WHERE (? IS NULL OR g.grant_id<?) "+(activeOnly?"AND "+ACTIVE+" ":"")+
            "ORDER BY g.grant_id DESC LIMIT ?",before,before,PAGE_SIZE+1);
        if(grants.size()>PAGE_SIZE) {
            result.put("before",grants.get(PAGE_SIZE-1).get("grantId").toString());
            grants=grants.subList(0,PAGE_SIZE);
        }
        result.put("grants",grants);
        result.put("audit",db.queryForList("SELECT audit_id auditId,grant_id grantId,actor_id actorId,operation,outcome,"+
            "workorder_id orderId,DATE_FORMAT(report_day,'%Y-%m-%d') reportDay,"+
            "DATE_FORMAT(DATE_ADD(created_at,INTERVAL 8 HOUR),'%Y-%m-%d %H:%i:%s') atTime "+
            "FROM mes_mcp_audit ORDER BY audit_id DESC LIMIT 50"));
        return result;
    }

    Grant authenticate(String bearer) {
        List<Map<String,Object>> grants=db.queryForList("SELECT grant_id,owner_id,auth_version,tools "+
            "FROM mes_mcp_grant g WHERE g.token_digest=? AND "+ACTIVE,digest(bearer));
        if(grants.size()!=1) throw denied();
        Map<String,Object> row=grants.get(0);
        long id=((Number)row.get("grant_id")).longValue();
        LoginUser user=manager(((Number)row.get("owner_id")).longValue());
        if(user.getUser().getAuthVersion().longValue()!=((Number)row.get("auth_version")).longValue()) throw denied();
        return new Grant(id,user,String.valueOf(row.get("tools")));
    }

    // UPDATE tests and increments the same row under MySQL's write lock, even across JVMs.
    boolean consume(Grant grant) {
        String slot="FLOOR(UNIX_TIMESTAMP()/60)";
        return db.update("UPDATE mes_mcp_grant g SET calls=IF(minute_slot="+slot+",calls+1,1),minute_slot="+slot+
            " WHERE grant_id=? AND (minute_slot<>"+slot+" OR calls<?) AND "+ACTIVE,grant.id,PER_MINUTE)==1;
    }

    Map<String,Long> scope(Grant grant) {
        Map<String,Long> orders=new LinkedHashMap<>();
        db.query("SELECT s.serial_no,s.workorder_id FROM mes_mcp_grant g JOIN mes_mcp_order s USING(grant_id) "+
            "JOIN pro_workorder w ON w.workorder_id=s.workorder_id AND w.serial_no=s.serial_no "+
            "WHERE g.grant_id=? AND g.owner_id=? AND "+ACTIVE+" ORDER BY s.serial_no",
            (org.springframework.jdbc.core.RowCallbackHandler)rs->orders.put(rs.getString(1),rs.getLong(2)),
            grant.id,grant.user.getUserId());
        if(orders.isEmpty() || orders.size()>MAX_ORDERS) throw denied();
        for(Long id:orders.values()) access.readBusiness(id);
        return orders;
    }

    void audit(Long grant,Long user,String operation,String outcome,Long order,String day) {
        db.update("INSERT INTO mes_mcp_audit(grant_id,actor_id,operation,outcome,workorder_id,report_day,created_at) "+
            "VALUES(?,?,?,?,?,?,UTC_TIMESTAMP(3))",grant,user,operation,outcome,order,day);
    }
}
