package com.forgeflow.mes.order.quality;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.forgeflow.common.exception.ServiceException;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;

import static com.forgeflow.mes.order.OrderFields.*;

final class QualityPolicy {
    private static final Map<String,String> NAMES = new LinkedHashMap<>();
    private static final Set<String> REQUIRED = new HashSet<>(Arrays.asList(
        "FORGEFLOW-N005","FORGEFLOW-N009","FORGEFLOW-N020","FORGEFLOW-N025","FORGEFLOW-N026"));
    private static final Set<String> HANDOFF = new HashSet<>(Arrays.asList(
        "FORGEFLOW-N008","FORGEFLOW-N016","FORGEFLOW-N017","FORGEFLOW-N021"));
    static {
        String[] names={"001黑白稿","002刻模","005冲压品检","025合金胚子品检","008电镀前","009电镀后",
            "011上色过程","013上色打样过程","014上色打样样品","026上色样品品检","015印刷样品",
            "016去印刷","017印刷回","020包装品检","021出货"};
        for(String item:names) NAMES.put("FORGEFLOW-N"+item.substring(0,3), item.substring(3));
        NAMES.put("FORGEFLOW-EXTRA","其他工序");
    }
    static final String COLUMNS="SELECT id,enabled,strict_photos AS strictPhotos,CAST(modes AS CHAR CHARACTER SET utf8mb4) modes FROM mes_quality_policy ";
    static Map<String,Object> map(Object... values) {
        Map<String,Object> row=new LinkedHashMap<>();
        for(int i=0;i<values.length;i+=2) row.put((String)values[i],values[i+1]);
        return row;
    }
    static long num(Map<String,Object> row,String key) {return ((Number)row.get(key)).longValue();}
    static boolean yes(Object o) {return Boolean.TRUE.equals(o)||"1".equals(String.valueOf(o));}
    static ServiceException conflict(String msg) {return new ServiceException(msg,409);}
    static ServiceException denied() {return new ServiceException("请由本工序授权人员或质量主管操作",403);}
    static Map<String,Object> policy(JdbcTemplate db,Long id) {
        List<Map<String,Object>> rows=id==null ?
            db.queryForList(COLUMNS+"WHERE workorder_id IS NULL ORDER BY id DESC LIMIT 1") :
            db.queryForList(COLUMNS+"WHERE workorder_id=? OR (workorder_id IS NULL AND start_after<?) "+
                "ORDER BY workorder_id IS NOT NULL DESC,id DESC LIMIT 1",id,id);
        return rows.isEmpty()?map("id",0L,"enabled",false,"strictPhotos",false,"modes","{}"):rows.get(0);
    }
    static Map<String,Object> modes(Map<String,Object> policy) {
        try {return object(new ObjectMapper().readValue(policy.get("modes").toString(),Map.class));}
        catch(Exception ex){throw conflict("工序质检配置不完整，请联系质量主管");}
    }
    static String mode(String code,Map<String,Object> modes) {
        if(REQUIRED.contains(code)) return "SPECIAL";
        return modes.getOrDefault(code,HANDOFF.contains(code)?"PEER":"SELF").toString();
    }
    static List<Map<String,Object>> describe(Map<String,Object> rule) {
        Map<String,Object> modes=modes(rule);
        List<Map<String,Object>> entries=new ArrayList<>();
        NAMES.forEach((code,name)->entries.add(map("code",code,"name",name,"mode",mode(code,modes),"mandatory",REQUIRED.contains(code))));
        return entries;
    }
    static Map<String,Object> validate(Object raw) {
        if(!(raw instanceof List))throw bad("请提供工序质检设置");
        Map<String,Object> result=new LinkedHashMap<>();
        for(Object item:(List<?>)raw) {
            Map<String,Object> p=object(item);
            String code=Objects.toString(p.get("code"),""),mode=Objects.toString(p.get("mode"),"");
            if(!NAMES.containsKey(code)||!Arrays.asList("PEER","SELF","SPECIAL").contains(mode)||
                    result.put(code,mode)!=null)throw bad("请核对工序和质检方式");
            if(REQUIRED.contains(code)&&!"SPECIAL".equals(mode))throw bad("关键工序须保留专检");
        }
        if(!NAMES.keySet().equals(result.keySet()))throw bad("工序列表有变化，请刷新后再保存");
        return result;
    }
}
