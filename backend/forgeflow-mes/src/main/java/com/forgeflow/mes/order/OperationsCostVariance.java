package com.forgeflow.mes.order;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.*;

import static com.forgeflow.mes.order.ExecutionRegistry.map;
import static com.forgeflow.mes.order.OrderFields.bad;

/** All amounts are CNY. A null subtotal means that no amount, even zero, has been recorded. */
final class OperationsCostVariance {
    static final List<String> KINDS=Collections.unmodifiableList(Arrays.asList(
        "MATERIAL","LABOR","MACHINE","OUTSOURCE","SCRAP","REWORK","OTHER"));
    private static final String SCOPE="只核本工单直接登记的费用，样品、大货及分批按原单累计。续单另算，内部返工请在原单登记一次。";

    private OperationsCostVariance() {}

    static Map<String,BigDecimal> amounts(Object value) {
        Map<String,Object> submitted=OrderFields.object(value);
        if(submitted.size()!=KINDS.size() || !submitted.keySet().containsAll(KINDS))
            throw bad("请同时提交七项预估，待核项目留空，确认无费用的填写 0");
        Map<String,BigDecimal> result=new LinkedHashMap<>();
        for(String kind:KINDS) {
            Object raw=submitted.get(kind);
            String text=Objects.toString(raw,"").trim();
            if(raw instanceof Double || raw instanceof Float || !text.isEmpty() && !text.matches("[0-9]{1,16}([.][0-9]{1,2})?"))
                throw bad("预估请用非负金额字符串，最多 16 位整数、2 位小数，待核可留空");
            result.put(kind,text.isEmpty()?null:new BigDecimal(text).setScale(2));
        }
        return result;
    }

    static String money(BigDecimal amount) {
        return amount==null?null:amount.setScale(2,RoundingMode.HALF_UP).toPlainString();
    }

    private static BigDecimal read(Object amount) {
        return amount==null?null:new BigDecimal(amount.toString());
    }

    private static BigDecimal plus(BigDecimal total,BigDecimal value) {
        return total==null?value:value==null?total:total.add(value);
    }

    private static String difference(BigDecimal actual,BigDecimal budget) {
        return actual==null || budget==null?null:money(actual.subtract(budget));
    }

    private static long count(Map<String,Object> order,String key) {
        Object value=order.get(key);
        return value==null?0:((Number)value).longValue();
    }

    static List<String> materialIssues(Map<String,Object> order) {
        List<String> reasons=new ArrayList<>();
        if(count(order,"items")==0) reasons.add("请在材料齐套登记本单物料和实付金额");
        if(count(order,"missingBom")>0) reasons.add("仍有物料清单行未登记，请先补录齐套需求");
        if(count(order,"pending")>0) reasons.add("有替代申请待审批，请核实生效物料");
        if(count(order,"unknowns")>0 || count(order,"shortages")>0)
            reasons.add("物料未核实或数量不足，请核对齐套实收");
        if(count(order,"items")>0 && order.get("materialCost")==null) reasons.add("部分物料未填实付金额，请逐项核实");
        return reasons;
    }

    static Map<String,Object> summarize(Map<String,Object> order,String scopeVersion,
            List<Map<String,Object>> costs,List<Map<String,Object>> history) {
        Map<String,Object> latest=history.isEmpty()?Collections.emptyMap():history.get(0);
        boolean oldBudget=Boolean.TRUE.equals(latest.get("stale"));
        Map<String,Object> budget=oldBudget?Collections.emptyMap():OrderFields.object(latest.get("amounts"));
        List<String> warnings=new ArrayList<>();
        if(oldBudget) warnings.add("最新预估对应旧版工单，请按本单当前数量及版本重新核对七项预估");
        Set<String> stale=new HashSet<>();
        Map<String,BigDecimal> actuals=new HashMap<>();
        boolean unclassified=false;
        for(Map<String,Object> cost:costs) {
            if(cost.get("voidAt")!=null) continue;
            String kind=(String)cost.get("kind");
            if("MATERIAL".equals(kind) || !KINDS.contains(kind)) {
                unclassified=true;
                continue;
            }
            BigDecimal amount=read(cost.get("amount")).setScale(2,RoundingMode.HALF_UP);
            actuals.merge(kind,amount,BigDecimal::add);
            if(Boolean.TRUE.equals(cost.get("stale"))) stale.add(kind);
        }
        if(unclassified) warnings.add("旧台账有未能归类的费用，暂不纳入小计，请核实来源并更正");
        if(!stale.isEmpty()) warnings.add("旧版或缺少版本的实际费用保留在已知小计，请逐条核实后更正或冲销");
        BigDecimal knownBudget=null,knownActual=null;
        boolean allBudget=true,allActual=!unclassified;
        List<Map<String,Object>> rows=new ArrayList<>();
        for(String kind:KINDS) {
            boolean material="MATERIAL".equals(kind);
            List<String> missing=material?materialIssues(order):new ArrayList<>();
            BigDecimal estimate=read(budget.get(kind));
            BigDecimal known=material?read(order.get("knownMaterial")):actuals.get(kind);
            if(!material && known==null) missing.add("请登记实际用量和单价，确认无费用时单价填 0");
            if(stale.contains(kind)) missing.add("有旧版费用待复核，请核实后更正或冲销");
            BigDecimal actual=missing.isEmpty()?known:null;
            if(estimate==null) missing.add(oldBudget?"请按当前版本复核预估":"预估待核，请填写金额或明确 0 元");
            allBudget&=estimate!=null;
            allActual&=actual!=null;
            knownBudget=plus(knownBudget,estimate);
            knownActual=plus(knownActual,known);
            rows.add(map("kind",kind,"budget",money(estimate),"actual",money(actual),"knownActual",money(known),
                "variance",difference(actual,estimate),"missing",missing));
        }
        BigDecimal totalBudget=allBudget?knownBudget:null,totalActual=allActual?knownActual:null;
        Map<String,Object> totals=map("budget",money(totalBudget),"actual",money(totalActual),
            "knownBudget",money(knownBudget),"knownActual",money(knownActual),"variance",difference(totalActual,totalBudget));
        return map("scope",SCOPE,"scopeVersion",scopeVersion,"budgetVersion",count(latest,"version"),
            "rows",rows,"totals",totals,"warnings",warnings,"history",history);
    }
}
