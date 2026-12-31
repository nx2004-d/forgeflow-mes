package com.forgeflow.mes.order;

import com.forgeflow.common.core.domain.model.LoginUser;
import com.forgeflow.common.utils.SecurityUtils;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static com.forgeflow.mes.order.ExecutionRegistry.*;
import static com.forgeflow.mes.order.OrderFields.bad;

public final class RouteLotRules {
    static final String STAMP="FORGEFLOW-N005", ALLOY="FORGEFLOW-N025", PLATE="FORGEFLOW-N009",
        PRINT="FORGEFLOW-N017", COLOR="FORGEFLOW-N011", COLOR_QC="FORGEFLOW-N026", PACK="FORGEFLOW-N020";
    static final Set<String> EXTERNAL=new HashSet<>(Arrays.asList(ALLOY,PLATE,PRINT));
    static final Set<String> INSPECT=new HashSet<>(Arrays.asList(STAMP,ALLOY,PLATE,PRINT,COLOR_QC,PACK));
    final boolean chief,assign;
    List<Map<String,Object>> colorUsers;
    private final Set<String> departments=new HashSet<>(),roles=new HashSet<>();
    private final Set<String> permissions;
    private final long user;

    public static boolean canUse(LoginUser u) {
        if(u==null || u.getPermissions()==null) return false;
        return !Collections.disjoint(u.getPermissions(),Arrays.asList("mes:route:manage","badge:flow:rework:approve",
            "mes:stamping:work","mes:stamping:produce:iron","mes:stamping:produce:other","mes:route:inspect",
            "mes:mould:intake","mes:coloring:work","mes:coloring:assign","mes:packaging-qc:work"));
    }

    RouteLotRules(JdbcTemplate db) {
        LoginUser u=SecurityUtils.getLoginUser();
        if(!canUse(u)) throw denied();
        user=actor();
        permissions=u.getPermissions();
        if(u.getUser().getRoles()!=null) u.getUser().getRoles().forEach(r->roles.add(r.getRoleKey()));
        departments.addAll(db.queryForList("SELECT workshop_code FROM badge_user_department a JOIN md_workshop w "+
            "ON w.workshop_id=a.workshop_id AND w.enable_flag='Y' WHERE a.user_id=?",String.class,user));
        chief=permissions.contains("mes:route:manage");
        assign=has(COLOR,"mes:coloring:assign");
    }

    private boolean has(String code,String key) {return departments.contains(code) && permissions.contains(key);}
    boolean manage(String code) {return chief || has(code,"badge:flow:rework:approve");}
    boolean produce(String code,Map<String,Object> order) {
        if(STAMP.equals(code)) return has(code,"mes:stamping:produce:"+("铁".equals(order.get("material"))?"iron":"other"));
        if(ALLOY.equals(code)) return has("FORGEFLOW-N002","mes:mould:intake") && Objects.equals(order.get("mouldUserId"),user);
        return COLOR.equals(code) && has(COLOR,"mes:coloring:work");
    }
    boolean inspect(String code,Map<String,Object> order) {
        if(!INSPECT.contains(code)) return false;
        if(has(code,"mes:route:inspect")) return true;
        if(PACK.equals(code)) return has(code,"mes:packaging-qc:work");
        if(!has(code,"mes:stamping:work")) return false;
        if(ALLOY.equals(code)) return roles.contains("stamping_alloy_operator");
        return STAMP.equals(code) && roles.contains("铁".equals(order.get("material"))?"stamping_operator":"stamping_other_operator");
    }
    boolean scoped(String code,Map<String,Object> order) {
        return manage(code) || inspect(code,order) || produce(code,order) || COLOR.equals(code) && assign;
    }
    Set<String> routeDepartments() {
        // Narrow only the candidate list. Material, mould assignment and operator checks still use the real order.
        Set<String> codes=new LinkedHashSet<>();
        if(permissions.contains("badge:flow:rework:approve")) codes.addAll(departments);
        if(permissions.contains("mes:route:inspect")) codes.addAll(INSPECT);
        if(permissions.contains("mes:packaging-qc:work")) codes.add(PACK);
        if(permissions.contains("mes:stamping:work")) Collections.addAll(codes,STAMP,ALLOY);
        if(permissions.contains("mes:stamping:produce:iron") || permissions.contains("mes:stamping:produce:other")) codes.add(STAMP);
        if(assign || permissions.contains("mes:coloring:work")) codes.add(COLOR);
        codes.retainAll(departments);
        if(has("FORGEFLOW-N002","mes:mould:intake")) codes.add(ALLOY);
        return codes;
    }
    String routeFilter(Set<String> codes) {
        if(chief) return "";
        return "AND EXISTS(SELECT 1 FROM badge_order_stage s WHERE s.workorder_id=e.workorder_id AND s.seq_no>0 "+
            "AND s.workshop_code_snapshot IN ("+String.join(",",Collections.nCopies(codes.size(),"?"))+")) ";
    }
    static int receivedSets(Object n) {
        if(!(n instanceof Integer || n instanceof Long) || ((Number)n).longValue()<1 || ((Number)n).longValue()>Integer.MAX_VALUE)
            throw bad("实收模具套数必须为正整数");
        return ((Number)n).intValue();
    }
    static int pieces(Object n) {
        long value=OrderFields.version(n);
        if(value<1 || value>Integer.MAX_VALUE) throw bad("请输入有效的正整数件数");
        return (int)value;
    }
    static void balance(int q,int passed,int rejected) {
        if(q<=0 || passed<0 || rejected<0 || q-passed!=rejected) throw bad("实检数必须等于合格数加不良数");
    }
    static boolean photo(String code,boolean sample,int defects) {
        return sample || Arrays.asList(STAMP,ALLOY,PRINT).contains(code) || defects>0 && !PACK.equals(code);
    }
    static void disposition(String code,String mode,long qualified,long required) {
        if(PLATE.equals(code) && !"RETURN".equals(mode)) throw conflict("电镀不良须全部退回原厂返镀并复检");
        if("LOSS".equals(mode)) {
            if(ALLOY.equals(code)) throw conflict("合金不良须厂内修复或退原厂");
            if(qualified<required) throw conflict("合格件不足，请返工复检或联系主管补产");
        } else if("RETURN".equals(mode)) {
            if(!EXTERNAL.contains(code)) throw bad("本工序没有外发加工方");
        } else if(!"REPAIR".equals(mode) || PRINT.equals(code)) throw bad("请核对本工序允许的不良处置方式");
    }
    static com.forgeflow.common.exception.ServiceException denied() {
        return new com.forgeflow.common.exception.ServiceException("请由本单对应岗位的经办人办理",403);
    }
}
