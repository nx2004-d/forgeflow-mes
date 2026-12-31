package com.forgeflow.mes.staff;

import com.forgeflow.common.core.domain.TreeSelect;
import com.forgeflow.common.core.domain.entity.SysMenu;
import com.forgeflow.common.core.domain.entity.SysRole;
import com.forgeflow.common.exception.ServiceException;
import com.forgeflow.common.utils.SecurityUtils;
import com.forgeflow.system.service.ISysMenuService;
import com.forgeflow.system.service.ISysRoleService;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.*;
import static com.forgeflow.mes.staff.StaffInput.*;

/** One role editor for existing role/menu records, with an explicit impact preview. */
@Service
public class StaffRoleService {
    private static final String ROLE_SELECT="SELECT role_id,role_name,role_key,role_sort,status,del_flag,"
            +"data_scope,menu_check_strictly,dept_check_strictly,remark FROM sys_role";
    private static final String MEMBERS="SELECT u.user_id,u.user_name,u.nick_name,u.status FROM sys_user_role ur"
            +" JOIN sys_user u ON u.user_id=ur.user_id WHERE ur.role_id=? AND u.user_id<>1 AND u.del_flag='0' ORDER BY u.user_id";
    private static final String TEMPLATE_ROWS="SELECT id,name,department_code,enabled,role_ids,workshop_ids,version FROM mes_staff_template ORDER BY id";

    private final JdbcTemplate db;
    private final ISysMenuService menuService;
    private final ISysRoleService roleService;
    private final StaffSessionRevoker sessions;
    private final StaffGrantPolicy policy;

    public StaffRoleService(JdbcTemplate db,ISysMenuService menuService,ISysRoleService roleService,StaffSessionRevoker sessions) {
        this.db=db; this.menuService=menuService; this.roleService=roleService; this.sessions=sessions;
        this.policy=new StaffGrantPolicy(db);
    }

    private static void admin() {
        if(!Long.valueOf(1L).equals(SecurityUtils.getUserId()))
            throw new ServiceException("共享角色配置仅限超级管理员",403);
    }

    // Shares the existing staff-directory mutation lock, which also serializes template edits.
    private void lockDirectory() {
        db.queryForObject("SELECT user_id FROM sys_user WHERE user_id=1 FOR UPDATE",Long.class);
    }

    private List<Long> idsQuery(String sql,Object... params) { return db.queryForList(sql,Long.class,params); }

    private static final class Menus {
        final List<TreeSelect> tree;
        final Map<Long,Map<String,Object>> items=new LinkedHashMap<>();
        final List<Map<String,Object>> versionData=new ArrayList<>();

        Menus(List<SysMenu> menus,List<TreeSelect> tree) {
            this.tree=tree;
            for(SysMenu menu:menus) {
                String category=StaffRoleCategories.permission(menu.getPerms(),menu.getMenuName());
                Map<String,Object> item=map("id",menu.getMenuId(),"label",menu.getMenuName(),
                    "permission",Objects.toString(menu.getPerms(),""),"categoryCode",category,
                    "categoryName",StaffRoleCategories.NAMES.get(category),"enabled","0".equals(menu.getStatus()),
                    "menuType",menu.getMenuType(),"parentId",menu.getParentId());
                items.put(menu.getMenuId(),item); versionData.add(item);
            }
            versionData.sort(Comparator.comparing(item->number(item.get("id"))));
        }

        Map<String,Object> item(Long id) {
            Map<String,Object> item=items.get(id);
            return item==null?map("id",id,"label","历史权限 "+id,"permission","","categoryCode","OTHER",
                "categoryName","其他角色","enabled",false,"retired",true):item;
        }

        Set<String> permissions(Collection<Long> selected) {
            Set<String> result=new TreeSet<>();
            for(Long id:selected) {
                Map<String,Object> item=items.get(id);
                if(item!=null&&Boolean.TRUE.equals(item.get("enabled"))) {
                    String raw=Objects.toString(item.get("permission"),"");
                    if(!raw.isEmpty()) result.addAll(Arrays.asList(raw.trim().split(",")));
                }
            }
            result.remove("");
            return result;
        }

        Set<Long> visibleMenus(Collection<Long> selected) {
            Set<Long> result=new TreeSet<>();
            for(Long id:selected) {
                Map<String,Object> item=items.get(id);
                if(item!=null&&Boolean.TRUE.equals(item.get("enabled"))&&Arrays.asList("M","C").contains(item.get("menuType"))) result.add(id);
            }
            return result;
        }
    }

    private Menus menus() {
        // Exactly the same menu tree builder used by the original role permissions dialog.
        List<SysMenu> rows=menuService.selectMenuList(1L);
        return new Menus(rows,menuService.buildMenuTreeSelect(rows));
    }

    private List<Long> selected(Long id) {
        // The old linked tree query excludes half-selected parent nodes; keep the actual stored grants.
        return idsQuery("SELECT menu_id FROM sys_role_menu WHERE role_id=? ORDER BY menu_id",id);
    }

    private List<Long> scope(Long id) {
        return idsQuery("SELECT dept_id FROM sys_role_dept WHERE role_id=? ORDER BY dept_id",id);
    }

    private static final class RoleRecord {
        final Long id;
        final Map<String,Object> row;
        final List<Long> selected;
        final List<Long> departments;
        final String version;
        RoleRecord(Map<String,Object> row,List<Long> selected,List<Long> departments,Menus menus) {
            this.row=row; this.id=number(row.get("role_id")); this.selected=selected; this.departments=departments;
            this.version=digest(row,selected,departments,menus.versionData);
        }
        String key() {return Objects.toString(row.get("role_key"),"");}
        String name() {return Objects.toString(row.get("role_name"),"");}
        String status() {return Objects.toString(row.get("status"),"");}
        boolean linked() {return enabled(row.get("menu_check_strictly"));}
        Map<String,Object> form() {
            return map("roleId",id,"roleName",name(),"roleKey",key(),"roleSort",row.get("role_sort"),
                "status",status(),"menuCheckStrictly",linked(),"deptCheckStrictly",enabled(row.get("dept_check_strictly")),
                "dataScope",row.get("data_scope"),"remark",row.get("remark"),"menuIds",selected,"deptIds",departments);
        }
    }

    private RoleRecord record(Long id,Menus menus) {
        List<Map<String,Object>> rows=db.queryForList(ROLE_SELECT+" WHERE role_id=? AND del_flag='0'",id);
        if(rows.isEmpty()) throw missing("角色不存在或已删除");
        return new RoleRecord(rows.get(0),selected(id),scope(id),menus);
    }

    private List<Map<String,Object>> members(Long id) { return db.queryForList(MEMBERS,id); }

    private List<Map<String,Object>> templates(Long id,List<Map<String,Object>> all) {
        List<Map<String,Object>> result=new ArrayList<>();
        for(Map<String,Object> template:all) if(jsonIds(template.get("role_ids")).contains(id)) result.add(template);
        return result;
    }

    private List<Map<String,Object>> allTemplates() {return db.queryForList(TEMPLATE_ROWS);}

    private List<Map<String,Object>> templateSummary(List<Map<String,Object>> templates) {
        List<Map<String,Object>> result=new ArrayList<>();
        for(Map<String,Object> r:templates) result.add(map("id",number(r.get("id")),"name",r.get("name"),
                "departmentCode",r.get("department_code"),"enabled",enabled(r.get("enabled"))));
        return result;
    }

    @Transactional(readOnly=true)
    public Map<String,Object> list() {
        admin();
        Menus menus=menus();
        List<Map<String,Object>> allTemplates=allTemplates();
        Map<Long,List<Long>> roleMenus=new HashMap<>();
        for(Map<String,Object> grant:db.queryForList("SELECT role_id,menu_id FROM sys_role_menu ORDER BY role_id,menu_id")) {
            roleMenus.computeIfAbsent(number(grant.get("role_id")),key->new ArrayList<>()).add(number(grant.get("menu_id")));
        }
        Map<Long,Long> counts=new HashMap<>();
        for(Map<String,Object> count:db.queryForList("SELECT ur.role_id,COUNT(*) AS num FROM sys_user_role ur JOIN sys_user u ON u.user_id=ur.user_id"
                +" WHERE u.user_id<>1 AND u.del_flag='0' GROUP BY ur.role_id")) counts.put(number(count.get("role_id")),number(count.get("num")));
        Map<String,Integer> categoryCounts=new LinkedHashMap<>();
        List<Map<String,Object>> result=new ArrayList<>();
        for(Map<String,Object> row:db.queryForList(ROLE_SELECT+" WHERE del_flag='0' ORDER BY role_sort,role_id")) {
            Long id=number(row.get("role_id"));
            String key=Objects.toString(row.get("role_key"),"");
            Set<String> permissions=menus.permissions(roleMenus.getOrDefault(id,Collections.emptyList()));
            String category=StaffRoleCategories.role(key,permissions);
            categoryCounts.merge(category,1,Integer::sum);
            result.add(map("id",id,"key",key,"name",row.get("role_name"),"status",row.get("status"),
                "categoryCode",category,"categoryName",StaffRoleCategories.NAMES.get(category),"roleSort",row.get("role_sort"),
                "employeeCount",counts.getOrDefault(id,0L),"templateCount",templates(id,allTemplates).size(),
                "editable",id!=1L,"protectedKey",true,"permissions",permissions));
        }
        List<Map<String,Object>> categories=new ArrayList<>();
        StaffRoleCategories.NAMES.forEach((code,name)->categories.add(map("code",code,"name",name,"count",categoryCounts.getOrDefault(code,0))));
        return map("roles",result,"categories",categories);
    }

    private Map<String,Object> context(RoleRecord record,Menus menus) {
        List<Long> checked=record==null?Collections.emptyList():record.selected;
        // Never drop an obsolete stored grant from the editing payload.
        List<Map<String,Object>> permissions=new ArrayList<>(menus.items.values());
        for(Long id:checked) if(!menus.items.containsKey(id)) permissions.add(menus.item(id));
        Map<String,Object> form=record==null?map("roleId",null,"roleName","","roleKey","","roleSort",1,"status","0",
            "menuCheckStrictly",true,"deptCheckStrictly",true,"dataScope","5","menuIds",checked):record.form();
        return map("role",form,"version",record==null?null:record.version,"menus",menus.tree,"checkedKeys",checked,
            "permissionItems",permissions,"protectedKey",record!=null,"editable",record==null||record.id!=1L,
            "employeeCount",record==null?0:members(record.id).size(),
            "templateCount",record==null?0:templates(record.id,allTemplates()).size());
    }

    @Transactional(readOnly=true)
    public Map<String,Object> createContext() {admin(); return context(null,menus());}

    @Transactional(readOnly=true)
    public Map<String,Object> detail(Long id) {
        admin(); Menus menus=menus(); return context(record(id,menus),menus);
    }

    private static final class Proposal {
        final String name,key,status;
        final int sort;
        final boolean linked;
        final List<Long> selected;
        Proposal(Map<String,Object> input,RoleRecord existing,Menus menus) {
            name=existing!=null&&Objects.equals(input.get("roleName"),existing.name())?existing.name():text(input.get("roleName"),"角色名称",30,true);
            if(existing==null) {
                key=text(input.get("roleKey"),"角色标识",100,true);
                if(!key.matches("[A-Za-z][A-Za-z0-9_-]{0,99}")||StaffRoleCategories.reserved(key))
                    throw bad("角色标识格式错误或属于系统保留角色");
            } else {
                // Never rewrite the identities used by legacy workbench restrictions.
                if(!Objects.equals(input.get("roleKey"),existing.key())) throw bad("现有角色标识不可修改");
                key=existing.key();
            }
            status=text(input.get("status"),"角色状态",1,true);
            if(!"0".equals(status)&&!"1".equals(status)) throw bad("角色状态错误");
            Object sortValue=input.get("roleSort");
            if(!(sortValue instanceof Number)&&!(sortValue instanceof String)) throw bad("排序格式错误");
            if(!sortValue.toString().matches("[0-9]{1,10}")) throw bad("排序格式错误");
            try{sort=Integer.parseInt(sortValue.toString());}catch(NumberFormatException e){throw bad("排序超出范围");}
            linked=bool(input.get("menuCheckStrictly"),"父子联动");
            Object grants=input.get("menuIds");
            Set<Long> known=new HashSet<>(menus.items.keySet());
            if(existing!=null) known.addAll(existing.selected);
            if(!(grants instanceof List)||((List<?>)grants).size()>known.size()) throw bad("权限列表格式错误或数量过多");
            Set<Long> menuIds=new TreeSet<>();
            for(Object value:(List<?>)grants) {
                Long id=id(value,"权限节点",true);
                if(!known.contains(id)||!menuIds.add(id)) throw bad("权限节点不存在或重复");
            }
            selected=new ArrayList<>(menuIds);
        }
        List<Object> fields(){return Arrays.asList(name,key,status,sort,linked,selected);}
    }

    private void unique(Proposal next,RoleRecord existing) {
        if(existing==null||!existing.name().equals(next.name)) {
            Long n=db.queryForObject("SELECT COUNT(*) FROM sys_role WHERE role_name=? AND del_flag='0' AND role_id<>?",
                Long.class,next.name,existing==null?-1L:existing.id);
            if(n!=null&&n>0) throw conflict("角色名称已存在");
        }
        if(existing==null) {
            // Also reserve historical identities. Do not create an unrelated role with an old role key.
            if(db.queryForObject("SELECT COUNT(*) FROM sys_role WHERE role_key=?",Long.class,next.key)>0)
                throw conflict("角色标识已存在或已停用");
        }
    }

    private void allowed(RoleRecord role) {
        if(role.id==1L) throw bad("超级管理员角色不可修改");
    }

    private void version(Map<String,Object> request,RoleRecord record) {
        if(!record.version.equals(request.get("version"))) throw conflict("角色配置已变化，请重新加载");
    }

    @Transactional
    public Map<String,Object> create(Map<String,Object> request) {
        admin(); keys(request,"roleName","roleKey","roleSort","status","menuCheckStrictly","menuIds");
        lockDirectory();
        Menus menus=menus();
        Proposal next=new Proposal(request,null,menus);
        unique(next,null);
        SysRole role=new SysRole();
        role.setRoleName(next.name); role.setRoleKey(next.key); role.setRoleSort(String.valueOf(next.sort));
        role.setStatus(next.status); role.setDataScope("5"); role.setDeptCheckStrictly(true);
        role.setMenuCheckStrictly(next.linked); role.setMenuIds(next.selected.toArray(new Long[0]));
        role.setCreateBy(SecurityUtils.getUsername());
        if(roleService.insertRole(role)<=0||role.getRoleId()==null) throw conflict("角色新增失败");
        return context(record(role.getRoleId(),menus),menus);
    }

    private List<Map<String,Object>> diff(Menus menus,List<Long> from,List<Long> to) {
        Set<Long> ids=new HashSet<>(from);
        List<Map<String,Object>> result=new ArrayList<>();
        for(Long id:to) if(!ids.contains(id)) result.add(menus.item(id));
        return result;
    }

    private static final class Impact {
        final Map<String,Object> response;
        final List<Long> revoke;
        Impact(Map<String,Object> response,List<Long> revoke){this.response=response; this.revoke=revoke;}
    }

    private List<Long> assignedRoles(Long userId) {
        return idsQuery("SELECT role_id FROM sys_user_role WHERE user_id=? ORDER BY role_id",userId);
    }

    private List<Long> assignedWorkshops(Long userId) {
        return idsQuery("SELECT workshop_id FROM badge_user_department WHERE user_id=? ORDER BY workshop_id",userId);
    }

    private List<Long> otherActiveMenuIds(Long userId,Long roleId) {
        return idsQuery("SELECT DISTINCT rm.menu_id FROM sys_user_role ur JOIN sys_role r ON r.role_id=ur.role_id"
            +" JOIN sys_role_menu rm ON rm.role_id=r.role_id WHERE ur.user_id=? AND ur.role_id<>?"
            +" AND r.status='0' AND r.del_flag='0' ORDER BY rm.menu_id",userId,roleId);
    }

    // Historical bindings remain in the preview fingerprint but confer no current access.
    private boolean validEmployeeScope(List<Long> assigned,List<Long> workshops,List<Map<String,Object>> roles,List<Map<String,Object>> allWorkshops) {
        List<Long> active=new ArrayList<>();
        for(Long id:assigned) {
            Map<String,Object> role=StaffGrantPolicy.find(roles,id);
            if(role!=null&&Boolean.TRUE.equals(role.get("enabled"))) active.add(id);
        }
        return validScope(active,workshops,roles,allWorkshops);
    }

    private boolean validScope(List<Long> roleIds,List<Long> workshops,List<Map<String,Object>> roles,List<Map<String,Object>> allWorkshops) {
        try {StaffGrantPolicy.validate(roleIds,workshops,roles,allWorkshops);return true;}
        catch(ServiceException ex) {return false;}
    }

    private Impact impact(RoleRecord existing,Proposal next,Menus menus) {
        boolean selectedChanged=!existing.selected.equals(next.selected);
        boolean statusChanged=!existing.status().equals(next.status);
        boolean metadataChanged=!existing.name().equals(next.name)||!Objects.equals(next.sort,((Number)existing.row.get("role_sort")).intValue())
            ||existing.linked()!=next.linked||statusChanged;
        boolean changed=selectedChanged||metadataChanged;
        List<Map<String,Object>> holderRows=members(existing.id);
        List<Map<String,Object>> linkedTemplates=templates(existing.id,allTemplates());
        List<Map<String,Object>> employees=new ArrayList<>(),fingerprints=new ArrayList<>();
        List<Long> revoke=new ArrayList<>();
        Set<String> beforePerms="0".equals(existing.status())?menus.permissions(existing.selected):Collections.emptySet();
        Set<String> afterPerms="0".equals(next.status)?menus.permissions(next.selected):Collections.emptySet();
        boolean grantsChanged=selectedChanged||statusChanged;
        Set<String> addedPermissions=new TreeSet<>(afterPerms);
        addedPermissions.removeAll(beforePerms);

        List<Map<String,Object>> beforeRoles=grantsChanged?policy.roles():Collections.emptyList();
        List<Map<String,Object>> workshops=grantsChanged?policy.workshops():Collections.emptyList();
        List<Map<String,Object>> afterRoles=new ArrayList<>();
        if(grantsChanged) for(Map<String,Object> current:beforeRoles) {
            Map<String,Object> role=new LinkedHashMap<>(current);
            if(existing.id.equals(role.get("id"))) {
                Set<String> allPermissions=menus.permissions(next.selected);
                role.put("permissions",new ArrayList<>(allPermissions));
                role.put("enabled","0".equals(next.status));
                role.put("selectable","0".equals(next.status)&&StaffGrantPolicy.safeRole(existing.id,next.key,allPermissions));
            }
            afterRoles.add(role);
        }
        List<String> warnings=new ArrayList<>(),blocking=new ArrayList<>();
        if(grantsChanged) for(Map<String,Object> template:linkedTemplates) {
            if(!enabled(template.get("enabled"))) continue;
            List<Long> roleIds=jsonIds(template.get("role_ids")),ws=jsonIds(template.get("workshop_ids"));
            boolean wasValid=validScope(roleIds,ws,beforeRoles,workshops);
            if(wasValid&&!validScope(roleIds,ws,afterRoles,workshops))
                blocking.add("岗位「"+template.get("name")+"」会因本次修改失去有效授权，请先调整岗位模板");
            else if(!wasValid) warnings.add("岗位「"+template.get("name")+"」存在历史授权异常，请核对");
        }

        for(Map<String,Object> employee:holderRows) {
            Long uid=number(employee.get("user_id"));
            List<Long> otherMenus=otherActiveMenuIds(uid,existing.id),roleIds=assignedRoles(uid),ws=assignedWorkshops(uid);
            Set<Long> before=new TreeSet<>(otherMenus),after=new TreeSet<>(otherMenus);
            if("0".equals(existing.status())) before.addAll(existing.selected);
            if("0".equals(next.status)) after.addAll(next.selected);
            Set<String> beforeEffective=menus.permissions(before),afterEffective=menus.permissions(after);
            boolean affected=statusChanged||!beforeEffective.equals(afterEffective)||!menus.visibleMenus(before).equals(menus.visibleMenus(after));
            Set<String> added=new TreeSet<>(afterEffective),removed=new TreeSet<>(beforeEffective);
            added.removeAll(beforeEffective); removed.removeAll(afterEffective);
            if(affected) revoke.add(uid);
            employees.add(map("userId",uid,"userName",employee.get("user_name"),"nickName",employee.get("nick_name"),
                "status",employee.get("status"),"changed",affected,"addedPermissions",added,"removedPermissions",removed));
            fingerprints.add(map("userId",uid,"otherMenus",otherMenus,"roleIds",roleIds,"workshops",ws,"status",employee.get("status")));
            // Do not turn a previously compatible existing assignment into an incompatible dedicated workbench.
            // Disabling an untemplated role remains an explicit administrator operation.
            if(!addedPermissions.isEmpty()&&validEmployeeScope(roleIds,ws,beforeRoles,workshops)
                    &&!validEmployeeScope(roleIds,ws,afterRoles,workshops))
                blocking.add("员工「"+employee.get("nick_name")+"」的工序或专用工作台授权会不兼容，请先调整该员工授权");
        }
        String impactVersion=digest(existing.version,next.fields(),employees,fingerprints,linkedTemplates,blocking,warnings);
        return new Impact(map("impactVersion",impactVersion,"changed",changed,"added",diff(menus,existing.selected,next.selected),
            "removed",diff(menus,next.selected,existing.selected),"employees",employees,"templates",templateSummary(linkedTemplates),
            "metadataChanged",metadataChanged,"statusChanged",statusChanged,"blocked",!blocking.isEmpty(),"blocking",blocking,"warnings",warnings),revoke);
    }

    @Transactional(readOnly=true)
    public Map<String,Object> preview(Long id,Map<String,Object> request) {
        admin(); keys(request,"version","roleName","roleKey","roleSort","status","menuCheckStrictly","menuIds");
        Menus menus=menus(); RoleRecord role=record(id,menus); allowed(role); version(request,role);
        Proposal next=new Proposal(request,role,menus); unique(next,role);
        return impact(role,next,menus).response;
    }

    // Legacy assignment editors do not take the directory lock. Keep membership ranges
    // and overlapping grants stable from the impact recheck through version invalidation.
    @Transactional(isolation=Isolation.SERIALIZABLE)
    public Map<String,Object> update(Long id,Map<String,Object> request) {
        admin(); keys(request,"version","impactVersion","roleName","roleKey","roleSort","status","menuCheckStrictly","menuIds");
        lockDirectory();
        // Lock the role as well as the staff mutation guard, so an original role editor racing this update
        // cannot change it between the version check and the write.
        if(db.queryForList("SELECT role_id FROM sys_role WHERE role_id=? AND del_flag='0' FOR UPDATE",id).isEmpty()) throw missing("角色不存在或已删除");
        db.queryForList("SELECT menu_id FROM sys_role_menu WHERE role_id=? FOR UPDATE",id);
        Menus menus=menus(); RoleRecord role=record(id,menus); allowed(role); version(request,role);
        Proposal next=new Proposal(request,role,menus); unique(next,role);
        Impact impact=impact(role,next,menus);
        if(!Objects.equals(impact.response.get("impactVersion"),request.get("impactVersion")))
            throw conflict("角色影响范围已变化，请重新预览");
        if(Boolean.TRUE.equals(impact.response.get("blocked"))) throw bad(((List<?>)impact.response.get("blocking")).get(0).toString());
        if(Boolean.TRUE.equals(impact.response.get("changed"))) {
            // Update only fields available in this editor. Retain role key, data range, department assignments,
            // user-role bindings, comments and all untouched role-menu records.
            db.update("UPDATE sys_role SET role_name=?,role_sort=?,status=?,menu_check_strictly=?,update_by=?,update_time=NOW() WHERE role_id=?",
                next.name,next.sort,next.status,next.linked,SecurityUtils.getUsername(),id);
            for(Long oldId:role.selected) if(!next.selected.contains(oldId))
                db.update("DELETE FROM sys_role_menu WHERE role_id=? AND menu_id=?",id,oldId);
            for(Long newId:next.selected) if(!role.selected.contains(newId))
                db.update("INSERT INTO sys_role_menu(role_id,menu_id) VALUES(?,?)",id,newId);
            sessions.invalidate(impact.revoke);
        }
        return context(record(id,menus),menus);
    }
}
