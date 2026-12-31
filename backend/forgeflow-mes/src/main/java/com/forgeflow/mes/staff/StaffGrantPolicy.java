package com.forgeflow.mes.staff;

import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static com.forgeflow.mes.staff.StaffInput.*;

/** Preserve existing role identities and keep role grant sets atomic. */
final class StaffGrantPolicy {
    private static final Set<String> MATERIAL_ROLES=set("stamping_operator","stamping_alloy_operator","stamping_other_operator");
    private static final Map<String,String> FAMILIES=new HashMap<>();
    static {
        for(String key:MATERIAL_ROLES) FAMILIES.put(key,"stamping");
        FAMILIES.put("mould_intake","mould");
        FAMILIES.put("plating_operator","plating"); FAMILIES.put("plating_manager","plating");
        FAMILIES.put("coloring_operator","coloring"); FAMILIES.put("printing_operator","printing");
        FAMILIES.put("packaging_qc_operator","packaging"); FAMILIES.put("shipping_operator","shipping");
    }
    private final JdbcTemplate db;
    StaffGrantPolicy(JdbcTemplate db) { this.db=db; }
    private static Set<String> set(String... values){return new HashSet<>(Arrays.asList(values));}

    List<Map<String,Object>> roles() {
        List<Map<String,Object>> result=new ArrayList<>();
        Map<Long,Set<String>> perms=new HashMap<>();
        for(Map<String,Object> row:db.queryForList("SELECT rm.role_id,m.perms FROM sys_role_menu rm JOIN sys_menu m USING(menu_id) "
                +"WHERE m.status='0' AND m.perms IS NOT NULL AND m.perms<>'' ORDER BY m.perms")){
            Set<String> items=perms.computeIfAbsent(number(row.get("role_id")),key->new LinkedHashSet<>());
            for(String p:row.get("perms").toString().split(",")) if(!p.trim().isEmpty()) items.add(p.trim());
        }
        for(Map<String,Object> row:db.queryForList("SELECT role_id,role_key,role_name,status,del_flag FROM sys_role ORDER BY role_sort,role_id")){
            Long id=number(row.get("role_id"));
            String key=(String)row.get("role_key");
            boolean active="0".equals(row.get("status"))&&"0".equals(row.get("del_flag"));
            Set<String> permissions=perms.getOrDefault(id,Collections.emptySet());
            String category="0".equals(row.get("del_flag"))
                ?StaffRoleCategories.role(Objects.toString(key,""),permissions):"OTHER";
            result.add(map("id",id,"key",key,"name",row.get("role_name"),"enabled",active,
                "selectable",active&&safeRole(id,key,permissions),"permissions",new ArrayList<>(permissions),
                "categoryCode",category,"categoryName",StaffRoleCategories.NAMES.get(category)));
        }
        return result;
    }

    static boolean safeRole(Long id,String key,Collection<String> permissions) {
        // The framework splits comma-separated role keys, so do not allow
        // combined or whitespace-disguised administrator identities here.
        if (id==null||id==1L||key==null||key.contains(",")||key.contains("*")
                ||!key.equals(key.trim())||"admin".equalsIgnoreCase(key)) return false;
        if (permissions.isEmpty()) return "route_department_review".equals(key);
        for(String p:permissions) {
            if (!(p.startsWith("mes:")||p.startsWith("badge:"))||p.contains("*")
                ||p.startsWith("mes:md:")||p.startsWith("mes:staff:")||p.equals("badge:progress:report:any")
                ||p.equals("badge:flow:override")||p.equals("badge:flow:close")||p.equals("mes:order:history:import"))
                return false;
        }
        return true;
    }

    List<Map<String,Object>> workshops() {
        List<Map<String,Object>> result=new ArrayList<>();
        for(Map<String,Object> row:db.queryForList("SELECT workshop_id,workshop_code,workshop_name,enable_flag "
                +"FROM md_workshop ORDER BY workshop_code,workshop_id")) {
            result.add(map("id",number(row.get("workshop_id")),"code",row.get("workshop_code"),
                "name",row.get("workshop_name"),"enabled","Y".equals(row.get("enable_flag"))));
        }
        return result;
    }

    void validate(List<Long> roleIds,List<Long> workshopIds) {
        validate(roleIds,workshopIds,roles(),workshops());
    }

    @SuppressWarnings("unchecked")
    static void validate(List<Long> roleIds,List<Long> workshopIds,List<Map<String,Object>> roles,List<Map<String,Object>> workshops) {
        if(roleIds.isEmpty()) throw bad("请选择至少一个可用角色");
        Set<String> roleKeys=new HashSet<>(),permissions=new HashSet<>(),workshopCodes=new HashSet<>();
        for(Long id:roleIds) {
            Map<String,Object> role=find(roles,id);
            if(role==null||!Boolean.TRUE.equals(role.get("selectable"))) throw bad("角色已停用、不可用或含高级权限，请核对");
            String key=(String)role.get("key");
            if(!roleKeys.add(key)) throw bad("存在重复的角色标识，请先核对角色配置");
            permissions.addAll((Collection<String>)role.get("permissions"));
        }
        for(Long id:workshopIds) {
            Map<String,Object> workshop=find(workshops,id);
            if(workshop==null||!Boolean.TRUE.equals(workshop.get("enabled"))) throw bad("生产工序已停用或不存在");
            if(!workshopCodes.add((String)workshop.get("code"))) throw bad("生产工序编码重复，请核对");
        }
        if(roleKeys.stream().filter(MATERIAL_ROLES::contains).count()>1)
            throw bad("冲压员工只能选择一个材料组角色");
        Set<String> families=new HashSet<>();
        for(String key:roleKeys) if(FAMILIES.containsKey(key)) families.add(FAMILIES.get(key));
        if(families.size()>1) throw bad("专用工作台岗位不可跨类合并，请保留各自的岗位账号");
        if(!families.isEmpty()) validateLane(families.iterator().next(),roleKeys,permissions,workshopCodes);
        boolean needsScope=permissions.contains("badge:flow:receive")||permissions.contains("badge:flow:complete")
            ||permissions.contains("mes:stamping:produce:iron")||permissions.contains("mes:stamping:produce:other")
            ||permissions.contains("mes:route:inspect")||roleKeys.contains("route_department_review");
        if(needsScope&&workshopCodes.isEmpty()) throw bad("该角色需要至少一个启用的生产工序");
        if((permissions.contains("mes:stamping:produce:iron")||permissions.contains("mes:stamping:produce:other"))
            && !workshopCodes.contains("FORGEFLOW-N005")) throw bad("冲压生产岗位必须分配冲压品检工序");
        if(permissions.contains("mes:stamping:work")&&Collections.disjoint(roleKeys,MATERIAL_ROLES))
            throw bad("冲压品检权限必须配合对应材料组角色");
        if(permissions.contains("mes:coloring:work")&&!roleKeys.contains("coloring_operator"))
            throw bad("上色作业必须分配上色作业员角色");
    }

    private static void validateLane(String family,Set<String> keys,Set<String> permissions,Set<String> codes) {
        // Role identities determine restricted navigation and request whitelists.
        Set<String> allowed=set("badge:flow:receive","badge:flow:rework:request","mes:order:artwork:read");
        Set<String> required;
        switch(family) {
            case "stamping":
                required=set("FORGEFLOW-N005");
                if(keys.contains("stamping_alloy_operator")) required.add("FORGEFLOW-N025");
                allowed.add("mes:stamping:work"); break;
            case "mould": required=set("FORGEFLOW-N002"); allowed.add("mes:mould:intake"); break;
            case "plating": required=set("FORGEFLOW-N008","FORGEFLOW-N009"); allowed.addAll(set("mes:plating:work","mes:plating:manage","mes:coating:review","mes:coating:reconcile","mes:route:inspect")); break;
            case "coloring": required=set("FORGEFLOW-N011","FORGEFLOW-N013","FORGEFLOW-N014"); allowed.addAll(set("mes:coloring:work","mes:coloring:assign")); break;
            case "printing": required=set("FORGEFLOW-N015","FORGEFLOW-N016","FORGEFLOW-N017"); allowed.addAll(set("mes:printing:work","mes:printing:manage","mes:route:inspect")); break;
            case "packaging": required=set("FORGEFLOW-N020"); allowed.add("mes:packaging-qc:work"); break;
            case "shipping": required=set("FORGEFLOW-N021"); allowed.addAll(set("mes:shipping:work","mes:shipping:manage")); break;
            default: throw bad("无法确认专用岗位");
        }
        if (Collections.disjoint(codes,required)||!required.containsAll(codes)
                || ("stamping".equals(family)&&!codes.contains("FORGEFLOW-N005"))
                || ("coloring".equals(family)&&!codes.contains("FORGEFLOW-N011")))
            throw bad("所选专用工作台角色与生产工序不匹配");
        if (!allowed.containsAll(permissions)) throw bad("专用工作台角色不能同时授予不兼容的功能权限");
        if (keys.contains("route_department_review")&&!("plating".equals(family)||"coloring".equals(family)))
            throw bad("该专用工作台不支持部门返工审批角色");
    }

    static Map<String,Object> find(List<Map<String,Object>> options,Long id) {
        for(Map<String,Object> item:options) if(Objects.equals(item.get("id"),id)) return item;
        return null;
    }
}
