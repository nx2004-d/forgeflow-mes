package com.forgeflow.mes.staff;

import com.forgeflow.common.constant.UserConstants;
import com.forgeflow.common.core.domain.entity.SysUser;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.mes.badge.service.IBadgeUserDepartmentService;
import com.forgeflow.system.service.ISysUserService;
import com.forgeflow.system.strategy.PhoneUtils;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import java.util.*;
import static com.forgeflow.mes.staff.StaffInput.*;

@Service
public class StaffDirectoryService {
    private final JdbcTemplate db;
    private final ISysUserService users;
    private final IBadgeUserDepartmentService departments;
    private final StaffGrantPolicy policy;
    private final StaffSessionRevoker sessions;

    public StaffDirectoryService(JdbcTemplate db, ISysUserService users,
                                 IBadgeUserDepartmentService departments, StaffSessionRevoker sessions) {
        this.db=db; this.users=users; this.departments=departments;
        this.policy=new StaffGrantPolicy(db); this.sessions=sessions;
    }

    private static void admin() {
        if(!Long.valueOf(1L).equals(SecurityUtils.getUserId()))
            throw new ServiceException("员工与岗位权限配置仅限超级管理员",403);
    }

    private static final String EMPLOYEE_FROM=" FROM sys_user u LEFT JOIN mes_staff_employee e USING(user_id)"
        +" LEFT JOIN mes_staff_template t ON t.id=e.template_id ";
    private static final String EMPLOYEE_WHERE=" WHERE u.user_id<>1 AND u.del_flag='0'";
    private static final String ADVANCED_EMPLOYEE_WHERE=" WHERE u.del_flag='0'";
    private static final String EMPLOYEE_SELECT="SELECT u.user_id,u.user_name,u.nick_name,u.status,e.department_code,"
        +"e.template_id,e.mode,e.version AS classification_version,t.name AS template_name,t.role_ids AS template_roles,"
        +"t.workshop_ids AS template_workshops,t.enabled AS template_enabled,SHA2(u.password,256) AS credential_revision";
    private static final String DEPARTMENT_SELECT="SELECT d.*, (SELECT COUNT(*) FROM mes_staff_employee e"
        +" JOIN sys_user u USING(user_id) WHERE e.department_code=d.code AND u.user_id<>1 AND u.del_flag='0') AS employee_count"
        +" FROM mes_staff_department d";
    private static final String TEMPLATE_SELECT="SELECT t.*, (SELECT COUNT(*) FROM mes_staff_employee e"
        +" JOIN sys_user u USING(user_id) WHERE e.template_id=t.id AND u.user_id<>1 AND u.del_flag='0') AS employee_count"
        +" FROM mes_staff_template t";

    private Map<String,Object> departmentRow(Map<String,Object> r) {
        return map("code",r.get("code"),"name",r.get("name"),"enabled",enabled(r.get("enabled")),
            "sort",r.get("sort_no"),"workshopCodes",jsonCodes(r.get("workshop_codes")),
            "employeeCount",r.get("employee_count"),"version",number(r.get("version")));
    }
    private Map<String,Object> templateRow(Map<String,Object> r) {
        return map("id",number(r.get("id")),"departmentCode",r.get("department_code"),"name",r.get("name"),
            "enabled",enabled(r.get("enabled")),"roleIds",jsonIds(r.get("role_ids")),"workshopIds",jsonIds(r.get("workshop_ids")),
            "employeeCount",r.get("employee_count"),"version",number(r.get("version")));
    }
    private List<Map<String,Object>> catalogRoles() {
        List<Map<String,Object>> roles=policy.roles();
        // Historical assignments may refer to a role row removed by an older system version.
        for(Long id:db.queryForList("SELECT DISTINCT ur.role_id FROM sys_user_role ur"
                +" JOIN sys_user u USING(user_id) LEFT JOIN sys_role r USING(role_id)"
                +" WHERE u.del_flag='0' AND r.role_id IS NULL ORDER BY ur.role_id",Long.class)) {
            roles.add(map("id",id,"key","","name","历史角色 "+id,"enabled",false,"selectable",false,
                "permissions",Collections.emptyList(),"categoryCode","OTHER","categoryName",StaffRoleCategories.NAMES.get("OTHER")));
        }
        return roles;
    }

    @Transactional(readOnly=true)
    public Map<String,Object> catalog() {
        admin();
        List<Map<String,Object>> deps=new ArrayList<>(),templates=new ArrayList<>();
        for(Map<String,Object> r:db.queryForList(DEPARTMENT_SELECT+" ORDER BY sort_no,code")) deps.add(departmentRow(r));
        for(Map<String,Object> r:db.queryForList(TEMPLATE_SELECT+" ORDER BY department_code,id")) templates.add(templateRow(r));
        List<Map<String,Object>> roles=catalogRoles(),categories=new ArrayList<>();
        Set<String> present=new HashSet<>();
        for(Map<String,Object> role:roles) present.add((String)role.get("categoryCode"));
        StaffRoleCategories.NAMES.forEach((code,name)->{
            if(present.contains(code)) categories.add(map("code",code,"name",name));
        });
        return map("departments",deps,"templates",templates,"roles",roles,"roleCategories",categories,"workshops",policy.workshops());
    }

    private Map<String,Object> employeeRow(Map<String,Object> r) {
        Long id=number(r.get("user_id"));
        List<Long> roleIds=new ArrayList<>(),workshopIds=new ArrayList<>();
        List<String> roleNames=new ArrayList<>(),workshopNames=new ArrayList<>(),scopeFlags=new ArrayList<>();
        for(Map<String,Object> a:db.queryForList("SELECT ur.role_id,r.role_name FROM sys_user_role ur "
                +"LEFT JOIN sys_role r USING(role_id) WHERE ur.user_id=? ORDER BY ur.role_id",id)) {
            Long roleId=number(a.get("role_id"));
            roleIds.add(roleId); roleNames.add(Objects.toString(a.get("role_name"),"历史角色 "+roleId));
        }
        for(Map<String,Object> a:db.queryForList("SELECT ud.workshop_id,ud.primary_flag,w.workshop_name FROM badge_user_department ud "
                +"LEFT JOIN md_workshop w USING(workshop_id) WHERE ud.user_id=? ORDER BY ud.primary_flag='Y' DESC,ud.workshop_id",id)) {
            Long workshopId=number(a.get("workshop_id"));
            workshopIds.add(workshopId); workshopNames.add(Objects.toString(a.get("workshop_name"),"历史工序 "+workshopId));
            scopeFlags.add(Objects.toString(a.get("primary_flag"),""));
        }
        String mode=Objects.toString(r.get("mode"),"LEGACY");
        if("DEFAULT".equals(mode)&&(!enabled(r.get("template_enabled"))||
                !same(roleIds,jsonIds(r.get("template_roles")))||!same(workshopIds,jsonIds(r.get("template_workshops")))))
            mode="CUSTOM";
        String version=digest(id,r.get("user_name"),r.get("nick_name"),r.get("status"),r.get("department_code"),
                r.get("template_id"),r.get("mode"),r.get("classification_version"),r.get("credential_revision"),
                roleIds,workshopIds,scopeFlags);
        return map("userId",id,"userName",r.get("user_name"),"nickName",r.get("nick_name"),"status",r.get("status"),
                "departmentCode",r.get("department_code"),"templateId",r.get("template_id"),"templateName",r.get("template_name"),
                "mode",mode,"version",version,"roleIds",roleIds,"roleNames",roleNames,"workshopIds",workshopIds,
                "productionDeptNames",workshopNames,"readOnly",Long.valueOf(1L).equals(id));
    }

    private List<Map<String,Object>> employeeRows(String where,List<Object> args) {
        return employeeRows(where,args,false);
    }

    private List<Map<String,Object>> employeeRows(String where,List<Object> args,boolean advanced) {
        List<Map<String,Object>> result=new ArrayList<>();
        for(Map<String,Object> r:db.queryForList(EMPLOYEE_SELECT+EMPLOYEE_FROM+
                (advanced?ADVANCED_EMPLOYEE_WHERE:EMPLOYEE_WHERE)+where,args.toArray()))
            result.add(employeeRow(r));
        return result;
    }

    public Map<String,Object> employees(String departmentCode,Long templateId,String keyword,String status,int page,int size) {
        return employees(departmentCode,templateId,keyword,status,page,size,false,null,null);
    }

    @Transactional(readOnly=true)
    public Map<String,Object> employees(String departmentCode,Long templateId,String keyword,String status,int page,int size,
                                        boolean advanced,String roleCategory,Long roleId) {
        admin();
        if(page<1||size<1||size>100) throw bad("分页参数错误");
        StringBuilder where=new StringBuilder();
        List<Object> args=new ArrayList<>();
        if("UNCLASSIFIED".equals(departmentCode)) where.append(" AND e.department_code IS NULL");
        else if(departmentCode!=null&&!departmentCode.trim().isEmpty()) {
            where.append(" AND e.department_code=?"); args.add(code(departmentCode,true));
        }
        if(templateId!=null) { where.append(" AND e.template_id=?"); args.add(templateId); }
        String q=text(keyword,"查询关键字",64,false);
        if(q!=null) {
            q="%"+q.replace("!","!!").replace("%","!%").replace("_","!_")+"%";
            where.append(" AND (u.user_name LIKE ? ESCAPE '!' OR u.nick_name LIKE ? ESCAPE '!')");
            args.add(q); args.add(q);
        }
        if(status!=null&&!status.isEmpty()) {
            checkStatus(status);
            where.append(" AND u.status=?"); args.add(status);
        }
        appendRoleFilter(where,args,roleCategory,roleId);
        Long total=db.queryForObject("SELECT COUNT(*)"+EMPLOYEE_FROM+
            (advanced?ADVANCED_EMPLOYEE_WHERE:EMPLOYEE_WHERE)+where,Long.class,args.toArray());
        args.add(size); args.add((long)(page-1)*size);
        return map("rows",employeeRows(where+" ORDER BY u.status,u.user_id LIMIT ? OFFSET ?",args,advanced),"total",total);
    }

    private void appendRoleFilter(StringBuilder where,List<Object> args,String requestedCategory,Long roleId) {
        String category=text(requestedCategory,"角色类别",20,false);
        if(roleId!=null&&roleId<=0) throw bad("角色编号格式错误");
        if("NONE".equals(category)) {
            where.append(roleId==null?" AND NOT EXISTS (SELECT 1 FROM sys_user_role ur WHERE ur.user_id=u.user_id)":" AND 1=0");
            return;
        }
        List<Long> matchingIds=new ArrayList<>();
        if(category!=null) {
            if(!StaffRoleCategories.NAMES.containsKey(category)) throw bad("角色类别不存在");
            for(Map<String,Object> role:catalogRoles()) {
                if(category.equals(role.get("categoryCode"))) matchingIds.add(number(role.get("id")));
            }
            if(matchingIds.isEmpty()||roleId!=null&&!matchingIds.contains(roleId)) {
                where.append(" AND 1=0");
                return;
            }
        }
        if(roleId!=null) {
            where.append(" AND EXISTS (SELECT 1 FROM sys_user_role ur WHERE ur.user_id=u.user_id AND ur.role_id=?)");
            args.add(roleId);
        } else if(category!=null) {
            where.append(" AND EXISTS (SELECT 1 FROM sys_user_role ur WHERE ur.user_id=u.user_id AND ur.role_id IN (")
                .append(String.join(",",Collections.nCopies(matchingIds.size(),"?"))).append("))");
            args.addAll(matchingIds);
        }
    }

    private Map<String,Object> employee(Long id) {
        List<Map<String,Object>> rows=employeeRows(" AND u.user_id=?",Collections.singletonList(id));
        if(rows.isEmpty()) throw missing("员工不存在或不可操作");
        return rows.get(0);
    }
    public Map<String,Object> employeeDetail(Long id) { admin(); return employee(id); }

    private static void checkStatus(String status) {
        if(!"0".equals(status)&&!"1".equals(status)) throw bad("账号状态错误");
    }

    // The legacy and template-based entry points share this lock. Take it before
    // the first uniqueness read and hold it through the department inserts.
    @Transactional(propagation=Propagation.MANDATORY)
    public void writeLock() {
        db.queryForObject("SELECT user_id FROM sys_user WHERE user_id=1 FOR UPDATE",Long.class);
    }
    private Map<String,Object> lockEmployee(Long target,Object version) {
        if(Long.valueOf(1L).equals(target)) throw bad("超级管理员不可编辑");
        if(target==null||db.queryForList("SELECT user_id FROM sys_user WHERE user_id=? AND del_flag='0' FOR UPDATE",target).isEmpty())
            throw missing("员工不存在");
        Map<String,Object> old=employee(target);
        if(!Objects.equals(old.get("version"),version))
            throw conflict("员工资料或授权已变化，请刷新后重试");
        return old;
    }

    @Transactional
    public Map<String,Object> renameEmployee(Long target,Map<String,Object> request) {
        admin(); keys(request,"userName","version");
        String name=accountName(request.get("userName"));
        writeLock();
        Map<String,Object> old=lockEmployee(target,request.get("version"));
        String oldName=(String)old.get("userName");
        if(name.equals(oldName)) return old;
        if("admin".equalsIgnoreCase(name)) throw bad("登录账号为系统保留账号");
        // Login resolves historical user names as well as active ones, and tries
        // mobile numbers first. A renamed account must resolve unambiguously.
        if(db.queryForObject("SELECT COUNT(*) FROM sys_user WHERE user_name=? AND user_id<>?",
                Integer.class,name,target)>0) throw conflict("登录账号已存在");
        if(PhoneUtils.isMobile(name)&&db.queryForObject("SELECT COUNT(*) FROM sys_user WHERE phonenumber=? AND user_id<>?",
                Integer.class,name,target)>0) throw conflict("登录账号与其他员工手机号冲突");
        if(db.update("UPDATE sys_user SET user_name=?,update_by=?,update_time=NOW() WHERE user_id=? AND del_flag='0'",
                name,SecurityUtils.getUsername(),target)!=1) throw conflict("登录账号修改失败");
        sessions.invalidate(Collections.singleton(target));
        return employee(target);
    }

    @Transactional
    public Map<String,Object> resetEmployeePassword(Long target,Map<String,Object> request) {
        admin(); keys(request,"password","version");
        String password=password(request.get("password"));
        writeLock();
        lockEmployee(target,request.get("version"));
        if(db.update("UPDATE sys_user SET password=?,update_by=?,update_time=NOW() WHERE user_id=? AND del_flag='0'",
                SecurityUtils.encryptPassword(password),SecurityUtils.getUsername(),target)!=1)
            throw conflict("密码重置失败");
        sessions.invalidate(Collections.singleton(target));
        return employee(target);
    }
    private Map<String,Object> lookupDepartment(String code,boolean lock) {
        List<Map<String,Object>> rows=db.queryForList("SELECT * FROM mes_staff_department WHERE code=?"
                +(lock?" FOR UPDATE":""),code);
        if(rows.isEmpty()) throw missing("管理部门不存在");
        return rows.get(0);
    }
    private Map<String,Object> lookupTemplate(Long id,boolean lock) {
        List<Map<String,Object>> rows=db.queryForList("SELECT * FROM mes_staff_template WHERE id=?"
                +(lock?" FOR UPDATE":""),id);
        if(rows.isEmpty()) throw missing("岗位模板不存在");
        return rows.get(0);
    }
    private void assertVersion(Map<String,Object> existing,Object requested) {
        if(!Objects.equals(number(existing.get("version")),id(requested,"版本",true)))
            throw conflict("配置已被修改，请刷新后重试");
    }

    @Transactional
    public Map<String,Object> saveDepartment(String path,Map<String,Object> request) {
        admin(); keys(request,"code","name","enabled","sort","workshopCodes","version");
        String code=code(request.get("code"),true);
        if(path!=null&&!path.equals(code)) throw bad("部门编码不可修改");
        String name=text(request.get("name"),"部门名称",50,true);
        boolean active=bool(request.get("enabled"),"启用状态");
        int sort=sort(request.get("sort"));
        List<String> codes=codes(request.get("workshopCodes"));
        writeLock();
        Map<String,Object> old=path==null?null:lookupDepartment(path,true);
        if(old!=null) assertVersion(old,request.get("version"));
        Set<String> live=new HashSet<>();
        for(Map<String,Object> w:policy.workshops()) if(Boolean.TRUE.equals(w.get("enabled"))) live.add((String)w.get("code"));
        if(!live.containsAll(codes)&&(old==null||!new HashSet<>(codes).equals(new HashSet<>(jsonCodes(old.get("workshop_codes"))))))
            throw bad("关联工序不存在或已停用");
        if(db.queryForObject("SELECT COUNT(*) FROM mes_staff_department WHERE name=? AND code<>?",Integer.class,name,code)>0)
            throw bad("部门名称已存在");
        try {
            if(old==null) db.update("INSERT INTO mes_staff_department(code,name,enabled,sort_no,workshop_codes)"
                +" VALUES(?,?,?,?,?)",code,name,active,sort,json(codes));
            else db.update("UPDATE mes_staff_department SET name=?,enabled=?,sort_no=?,workshop_codes=?,version=version+1 WHERE code=?",
                name,active,sort,json(codes),code);
        } catch(DuplicateKeyException e) {throw conflict("部门编码或名称已存在");}
        return departmentRow(db.queryForMap(DEPARTMENT_SELECT+" WHERE code=?",code));
    }

    @Transactional
    public Map<String,Object> saveTemplate(Long id,Map<String,Object> request) {
        admin(); keys(request,"departmentCode","name","enabled","roleIds","workshopIds","version");
        String code=code(request.get("departmentCode"),true);
        String name=text(request.get("name"),"岗位名称",50,true);
        boolean active=bool(request.get("enabled"),"启用状态");
        List<Long> roles=ids(request.get("roleIds"),"角色"),workshops=ids(request.get("workshopIds"),"生产工序");
        writeLock();
        Map<String,Object> dep=lookupDepartment(code,true);
        Map<String,Object> old=id==null?null:lookupTemplate(id,true);
        if(old!=null) {
            assertVersion(old,request.get("version"));
            if(!Objects.equals(old.get("department_code"),code)
                    &&db.queryForObject("SELECT COUNT(*) FROM mes_staff_employee e JOIN sys_user u USING(user_id)"
                        +" WHERE e.template_id=? AND u.del_flag='0'",Integer.class,id)>0)
                throw bad("已有员工使用的模板不可移动到其他部门");
        }
        if(active&&!enabled(dep.get("enabled"))) throw bad("所属部门已停用");
        // Retire a broken historical template without requiring new grants.
        if(active||old==null||!same(roles,jsonIds(old.get("role_ids")))||!same(workshops,jsonIds(old.get("workshop_ids"))))
            policy.validate(roles,workshops);
        try {
            if(old==null) {
                db.update("INSERT INTO mes_staff_template(department_code,name,enabled,role_ids,workshop_ids)"
                    +" VALUES(?,?,?,?,?)",code,name,active,json(roles),json(workshops));
                id=db.queryForObject("SELECT id FROM mes_staff_template WHERE department_code=? AND name=?",Long.class,code,name);
            }
            else db.update("UPDATE mes_staff_template SET department_code=?,name=?,enabled=?,role_ids=?,workshop_ids=?,version=version+1 WHERE id=?",
                code,name,active,json(roles),json(workshops),id);
        } catch(DuplicateKeyException e) {throw conflict("同部门岗位名称已存在");}
        return templateRow(db.queryForMap(TEMPLATE_SELECT+" WHERE id=?",id));
    }

    @SuppressWarnings("unchecked")
    public Map<String,Object> preview(Long templateId,Map<String,Object> request) {
        admin(); keys(request,"roleIds","workshopIds","version");
        Map<String,Object> template=lookupTemplate(templateId,false);
        if(request.get("version")!=null) assertVersion(template,request.get("version"));
        List<Long> roles=ids(request.get("roleIds"),"角色"),workshops=ids(request.get("workshopIds"),"生产工序");
        policy.validate(roles,workshops);
        List<Map<String,Object>> rows=new ArrayList<>();
        for(Map<String,Object> current:employeeRows(" AND e.template_id=? ORDER BY u.user_id",Collections.singletonList(templateId))){
            List<Long> actualRoles=(List<Long>)current.get("roleIds"),actualWorkshops=(List<Long>)current.get("workshopIds");
            rows.add(map("userId",current.get("userId"),"nickName",current.get("nickName"),"mode",current.get("mode"),
                "roleIds",actualRoles,"workshopIds",actualWorkshops,"changed",!same(actualRoles,roles)||!same(actualWorkshops,workshops)));
        }
        return map("rows",rows);
    }

    @SuppressWarnings("unchecked")
    @Transactional
    public Map<String,Object> saveEmployee(Long target,Map<String,Object> request) {
        admin();
        keys(request,"userId","userName","nickName","password","status","departmentCode","templateId",
            "mode","roleIds","workshopIds","version","templateVersion");
        if(target!=null&&target==1L) throw bad("超级管理员不可编辑");
        if(request.get("userId")!=null&&!Objects.equals(target,id(request.get("userId"),"员工编号",true)))
            throw bad("员工编号与请求不一致");
        String nick=text(request.get("nickName"),"姓名",30,true);
        String state=text(request.get("status"),"账号状态",1,true); checkStatus(state);
        String mode=text(request.get("mode"),"授权方式",8,true);
        if(!Arrays.asList("DEFAULT","CUSTOM","KEEP").contains(mode)) throw bad("授权方式错误");
        boolean keep="KEEP".equals(mode);
        if(target==null&&keep) throw bad("新员工必须选择默认或自定义授权");
        String departmentCode=code(request.get("departmentCode"),!keep);
        Long templateId=id(request.get("templateId"),"岗位模板",!keep);
        writeLock();
        Map<String,Object> old=null;
        if(target!=null) {
            old=lockEmployee(target,request.get("version"));
        }
        Map<String,Object> dep=departmentCode==null?null:lookupDepartment(departmentCode,true);
        Map<String,Object> template=templateId==null?null:lookupTemplate(templateId,true);
        if(template!=null&&!Objects.equals(departmentCode,template.get("department_code")))
            throw bad("所选岗位不属于当前部门");
        List<Long> roles=null,workshops=null;
        if(!keep) {
            if(!enabled(dep.get("enabled"))||!enabled(template.get("enabled"))) throw bad("部门或岗位模板已停用");
            assertVersion(template,request.get("templateVersion"));
            if("DEFAULT".equals(mode)) {
                roles=jsonIds(template.get("role_ids")); workshops=jsonIds(template.get("workshop_ids"));
            } else {
                roles=ids(request.get("roleIds"),"角色"); workshops=ids(request.get("workshopIds"),"生产工序");
            }
            policy.validate(roles,workshops);
        } else if(request.containsKey("roleIds")||request.containsKey("workshopIds")) {
            throw bad("保留原授权时不可提交授权变更");
        }
        String name=text(request.get("userName"),"登录账号",30,target==null);
        SysUser user=new SysUser(target);
        user.setNickName(nick); user.setStatus(state);
        String operator=SecurityUtils.getUsername();
        if(target==null) {
            accountName(name);
            if(UserConstants.NOT_UNIQUE.equals(users.checkUserNameUnique(name))) throw conflict("登录账号已存在");
            user.setUserName(name); user.setCreateBy(operator);
            user.setPassword(SecurityUtils.encryptPassword(password(request.get("password"))));
            user.setRoleIds(roles.toArray(new Long[0]));
        } else {
            if(name!=null&&!name.equals(old.get("userName"))) throw bad("登录账号不可修改");
            if(request.get("password")!=null&&!"".equals(request.get("password"))) throw bad("请使用原密码重置入口");
        }
        if((old==null||!nick.equals(old.get("nickName")))&&UserConstants.NOT_UNIQUE.equals(users.checkNickNameUnique(user)))
            throw conflict("员工姓名已存在");
        if(target==null) {
            if(users.insertUser(user)<=0||user.getUserId()==null) throw conflict("员工新增失败");
            target=user.getUserId();
            departments.replaceAssignments(target,workshops.toArray(new Long[0]),operator);
        } else {
            boolean rolesChanged=!keep&&!same(roles,(List<Long>)old.get("roleIds"));
            boolean workshopsChanged=!keep&&!same(workshops,(List<Long>)old.get("workshopIds"));
            boolean statusChanged=!state.equals(old.get("status"));
            // Personal-profile updates deliberately omit account status. Keep the staff write scoped
            // to this locked employee and advance the authorization version once per change below.
            if(db.update("UPDATE sys_user SET nick_name=?,status=?,update_by=?,update_time=NOW() WHERE user_id=? AND del_flag='0'",
                    nick,state,operator,target)!=1) throw conflict("员工资料保存失败");
            // Use original user service role update without touching legacy post or org relations.
            if(rolesChanged) users.insertUserAuth(target,roles.toArray(new Long[0]));
            if(workshopsChanged)
                departments.replaceAssignments(target,workshops.toArray(new Long[0]),operator);
            if(rolesChanged) sessions.revokeAfterCommit(Collections.singleton(target)); // insertUserAuth already advanced the version.
            else if(workshopsChanged||statusChanged) sessions.invalidate(Collections.singleton(target));
        }
        String recordedMode=mode;
        if(keep) {
            // An unchanged classification keeps its historical authorization mode.
            List<String> prior=db.queryForList("SELECT mode FROM mes_staff_employee WHERE user_id=?",String.class,target);
            recordedMode=!prior.isEmpty()&&Objects.equals(old.get("departmentCode"),departmentCode)
                &&Objects.equals(old.get("templateId"),templateId)?prior.get(0):"LEGACY";
        }
        db.update("INSERT INTO mes_staff_employee(user_id,department_code,template_id,mode,updated_by)"
            +" VALUES(?,?,?,?,?) ON DUPLICATE KEY UPDATE department_code=VALUES(department_code),"
            +"template_id=VALUES(template_id),mode=VALUES(mode),version=version+1,updated_by=VALUES(updated_by),updated_at=NOW()",
            target,departmentCode,templateId,recordedMode,operator);
        return employee(target);
    }
}
