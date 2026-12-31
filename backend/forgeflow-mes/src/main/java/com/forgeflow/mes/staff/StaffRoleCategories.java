package com.forgeflow.mes.staff;

import java.util.*;

/** Groups existing role and menu IDs for display, without replacing role keys or menu data. */
final class StaffRoleCategories {
    static final Map<String,String> NAMES=new LinkedHashMap<>();
    private static final Map<String,String> ROLE_KEYS=new HashMap<>();
    static {
        NAMES.put("ORDER","订单与业务"); NAMES.put("ARTWORK","图稿"); NAMES.put("MOULD","刻模");
        NAMES.put("STAMPING","冲压生产"); NAMES.put("PLATING","电镀生产"); NAMES.put("COLORING","上色生产");
        NAMES.put("PRINTING","印刷生产"); NAMES.put("QUALITY","品质管理"); NAMES.put("PACKAGING","包装");
        NAMES.put("SHIPPING","出货"); NAMES.put("PRODUCTION","生产管理"); NAMES.put("COMMON","通用交接与审批");
        NAMES.put("SYSTEM","系统及高级"); NAMES.put("OTHER","其他角色");
        role("SYSTEM","admin");
        role("ORDER","staff_v1_order","staff_v1_sales","staff_v1_order_review","staff_v1_finance_read","staff_v1_service_judge");
        role("ARTWORK","staff_v1_artwork"); role("MOULD","mould_intake");
        role("STAMPING","stamping_operator","stamping_alloy_operator","stamping_other_operator","staff_v1_stamp_iron","staff_v1_stamp_other");
        role("PLATING","plating_operator","plating_manager","staff_v1_plating_qc","staff_v1_coating_review","staff_v1_coating_reconcile");
        role("COLORING","coloring_operator","staff_v1_color_assign");
        role("PRINTING","printing_operator","staff_v1_print_manage");
        role("QUALITY","route_inspector");
        role("PACKAGING","packaging_qc_operator"); role("SHIPPING","shipping_operator");
        role("PRODUCTION","route_supervisor","staff_v1_board");
        role("COMMON","route_department_review","staff_v1_receive","staff_v1_rework_request");
    }
    private StaffRoleCategories() { }
    private static void role(String category,String...keys) { for(String key:keys) ROLE_KEYS.put(key,category); }
    static boolean reserved(String key) {
        String normalized=key.toLowerCase(Locale.ROOT);
        return ROLE_KEYS.containsKey(normalized)||normalized.startsWith("staff_v1_");
    }

    static String permission(String permission,String label) {
        String p=Objects.toString(permission,"");
        String n=Objects.toString(label,"");
        if(p.startsWith("system:")||p.startsWith("monitor:")||p.startsWith("tool:")
                ||p.equals("badge:progress:report:any")||p.equals("badge:flow:override")
                ||p.equals("badge:flow:close")||p.equals("mes:order:history:import")
                ||p.startsWith("mes:md:")||p.startsWith("mes:order:finance:")||p.contains("*")) return "SYSTEM";
        if(p.startsWith("mes:plating:")||p.startsWith("mes:coating:")||n.contains("电镀")||n.contains("补报审批")) return "PLATING";
        if(p.startsWith("mes:coloring:")||n.contains("上色")) return "COLORING";
        if(p.startsWith("mes:printing:")||n.contains("印刷")) return "PRINTING";
        if(p.startsWith("mes:stamping:")||n.contains("冲压")) return "STAMPING";
        if(p.startsWith("mes:mould:")||n.contains("刻模")||n.contains("模具")) return "MOULD";
        if(p.startsWith("mes:shipping:")||p.startsWith("mes:ship:")||n.contains("出货")||n.contains("发货")) return "SHIPPING";
        if(p.startsWith("mes:packaging")||n.contains("包装")) return "PACKAGING";
        if(p.startsWith("mes:order:artwork:")||n.contains("图稿")) return "ARTWORK";
        if(p.startsWith("mes:quality:")||p.equals("mes:route:inspect")||n.contains("品检")||n.contains("质检")||n.contains("质量")) return "QUALITY";
        if(p.startsWith("mes:order:")||p.startsWith("mes:pro:workorder:")||p.startsWith("mes:sales:")||p.startsWith("mes:service:")||
                n.contains("订单")||n.contains("开单")||n.contains("售后")||n.contains("客户")) return "ORDER";
        if(p.startsWith("badge:flow:")) return "COMMON";
        if(p.startsWith("mes:route:")||p.startsWith("badge:progress:")||p.startsWith("mes:production:")||n.contains("生产")||n.contains("进度")||n.contains("路线")) return "PRODUCTION";
        if(n.contains("权限")||n.contains("账号")||n.contains("基础设置")) return "SYSTEM";
        return "OTHER";
    }

    static String role(String key,Collection<String> permissions) {
        if(ROLE_KEYS.containsKey(key)) return ROLE_KEYS.get(key);
        Set<String> categories=new LinkedHashSet<>();
        for(String p:permissions) categories.add(permission(p,""));
        categories.remove("OTHER");
        if(categories.contains("SYSTEM")) return "SYSTEM";
        // The artwork and order read grants accompany many specialist roles.
        if(categories.size()>1) {categories.remove("COMMON"); categories.remove("ARTWORK"); categories.remove("ORDER");}
        return categories.size()==1?categories.iterator().next():"OTHER";
    }
}
